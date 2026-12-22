package pl.gravity.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.MotionEvent
import org.json.JSONObject
import java.io.File
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import android.provider.MediaStore
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : Activity(), HomePage.Host, DockView.Host, Workspace.Listener, DrawerLayer.Host {

    private lateinit var prefs: Prefs
    private lateinit var model: HomeModel
    private lateinit var sensors: SensorHub
    private lateinit var homeSim: Simulation
    private lateinit var drawerSim: Simulation

    private lateinit var root: FrameLayout
    private lateinit var homeContainer: LinearLayout
    private lateinit var workspace: Workspace
    private lateinit var indicator: PageIndicator
    private lateinit var dock: DockView
    private lateinit var gravityBtn: ImageButton
    private lateinit var drawer: DrawerLayer
    private lateinit var dragLayer: FrameLayout

    private lateinit var awm: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private val widgetViews = HashMap<Int, AppWidgetHostView>()

    private var resumedNow = false
    private var focused = false
    private var drawerProgress = 0f
    private var drawerAnim: ValueAnimator? = null
    private var highModeId = 0
    private var appliedIconPx = 0
    private var appliedLabels = true
    private val repoListener: () -> Unit = { onAppsChanged() }
    private var blurSupported = false
    private var lastBlur = -1
    private var lastDownX = 0f

    override val cols get() = prefs.gridCols
    override var rows = 6
        private set

    private val iconPx get() = (prefs.iconSizeDp * resources.displayMetrics.density).roundToInt()

    // ================================================================== cykl życia

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        model = HomeModel(prefs).apply { load() }
        if (prefs.gridRows > 0) rows = prefs.gridRows
        sensors = SensorHub(this)
        homeSim = Simulation(this, sensors, "pulpit")
        drawerSim = Simulation(this, sensors, "szuflada")
        homeSim.onActiveChanged = { on -> updateRefreshRate(); if (on) wakeWidgets() else restWidgetsSoon() }
        drawerSim.onActiveChanged = { updateRefreshRate() }
        homeSim.onCalmChanged = { updateRefreshRate() }
        drawerSim.onCalmChanged = { updateRefreshRate() }
        awm = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(applicationContext, WIDGET_HOST_ID)

        // tło okna potrzebne do rozmycia tapety pod szufladą
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        blurSupported = if (Build.VERSION.SDK_INT >= 31) runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false) else false

        buildUi()
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { onBack() }
        }
        highModeId = findHighRefreshMode()
        applySettings()
        repo.addListener(repoListener)
        loadOffsets()
        if (repo.loaded) onAppsChanged()
        // przy zablokowaniu ekranu ikony wracają na siatkę (grawitacja zostaje włączona)
        val lockFilter = android.content.IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(lockReceiver, lockFilter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(lockReceiver, lockFilter)
        // pierwsze uruchomienie (np. „Otwórz” po instalacji): szybka instrukcja (potem dostępna na dole ustawień)
        if (!prefs.setupShown) {
            prefs.setupShown = true
            startActivity(Intent(this, GuideActivity::class.java))
        }
    }

    private val lockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (!prefs.autoGravity || !prefs.gravityMode) return
            resetPositions()
        }
    }

    // ---- ułożenie ikon w trybie grawitacji (przetrwa zmianę pulpitu, przeładowanie i restart procesu)
    private val offsets = HashMap<String, FloatArray>()

    private fun itemKey(page: Int, it: HomeItem) = "$page|${it.type}|${it.appKey}|${it.widgetId}|${it.x}|${it.y}"

    private fun loadOffsets() {
        offsets.clear()
        runCatching {
            val o = org.json.JSONObject(prefs.gravityOffsets.ifEmpty { "{}" })
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                offsets[k] = floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat())
            }
        }
    }

    private fun saveOffsets() {
        val o = org.json.JSONObject()
        for ((k, v) in offsets) o.put(k, org.json.JSONArray().apply { v.forEach { put(it.toDouble()) } })
        prefs.gravityOffsets = o.toString()
    }

    /** zapamiętaj, gdzie leżą elementy na wszystkich stronach */
    private fun captureOffsets() {
        if (!prefs.gravityMode) return
        for ((pi, page) in workspace.pages.withIndex()) {
            for ((i, item) in page.items.withIndex()) {
                val k = itemKey(pi, item)
                val o = page.offsetOf(i)
                if (o != null) offsets[k] = o else offsets.remove(k)
            }
        }
    }

    /** wszystkie strony na siatkę, ułożenie zapomniane; bieżąca strona od nowa w grawitacji (spadnie po odblokowaniu) */
    private fun resetPositions() {
        homeSim.setLive(false)
        for (p in workspace.pages) p.exitGravity(false)
        offsets.clear()
        saveOffsets()
        reenterGravity()
    }

    private fun applyOffsets() {
        if (!prefs.gravityMode) return
        for ((pi, page) in workspace.pages.withIndex()) {
            for ((i, item) in page.items.withIndex()) offsets[itemKey(pi, item)]?.let { page.applyOffset(i, it) }
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { widgetHost.startListening() }
    }

    override fun onStop() {
        super.onStop()
        runCatching { widgetHost.stopListening() }
        captureOffsets()
        saveOffsets()
        // jak w POCO: po uruchomieniu aplikacji szuflada jest już zamknięta – przy powrocie nie mignie
        if (drawerProgress > 0f) {
            drawerAnim?.cancel()
            drawer.closeSearch(false)
            setDrawerProgress(0f)
        }
    }

    private var enterAnimPending = false

    override fun onRestart() {
        super.onRestart()
        enterAnimPending = true
    }

    /** powrót na pulpit jak w HyperOS: ikony „wjeżdżają” lekko z przybliżenia */
    private fun playEnterAnim() {
        if (drawerProgress > 0f) return
        homeContainer.animate().cancel()
        homeContainer.scaleX = 1.06f
        homeContainer.scaleY = 1.06f
        homeContainer.alpha = 0f
        homeContainer.animate().scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(260).setInterpolator(PathInterpolator(0.2f, 0.8f, 0.2f, 1f)).start()
    }

    override fun onResume() {
        super.onResume()
        homeVisible = true
        // wyjście z ostatnich otwartych z aplikacji: usługa gestów odsyła do tej aplikacji
        // powrót z ekranu ostatnich (np. usunięto ostatnią kartę): bez animacji wejścia – przy natychmiastowych
        // ostatnich nic jej nie zakrywa, więc start od przezroczystych ikon migał samą (ciemną) tapetą
        val fromRecents = GestureService.instance?.inRecents() == true
        val redirected = GestureService.instance?.onHomeShown() == true
        if (GestureService.instance == null) {
            GestureService.safetyCheck(this)
            GestureService.rebindIfDead(this)
        }
        if (enterAnimPending) {
            enterAnimPending = false
            if (!redirected && !fromRecents) playEnterAnim()
        }
        resumedNow = true
        GestureService.instance?.refresh()
        applySettings()
        updateLive()
        wakeWidgets()
        if (!homeSim.running) restWidgetsSoon()
    }

    override fun onPause() {
        homeVisible = false
        resumedNow = false
        updateLive()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
        updateLive()
    }

    override fun onDestroy() {
        repo.removeListener(repoListener)
        runCatching { unregisterReceiver(lockReceiver) }
        homeSim.setLive(false)
        drawerSim.setLive(false)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // "home" gdy pulpit już był na wierzchu: zamknij szufladę albo wróć na pierwszą stronę.
        // Powrót z aplikacji / ostatnich aplikacji zostawia ostatnio oglądany pulpit (jak w POCO).
        val wasOnTop = resumedNow && focused
        if (drawerProgress > 0f) {
            drawer.closeSearch(false)
            animateDrawer(0f)
        } else if (wasOnTop) {
            workspace.snapToPage(0)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) lastDownX = ev.rawX
        return super.dispatchTouchEvent(ev)
    }

    /** Android 12 i starsze: wstecz bez OnBackInvokedDispatcher (pulpit nigdy się nie zamyka) */
    @Deprecated("Android < 13")
    @Suppress("DEPRECATION", "MissingSuperCall")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        onBack()
    }

    private fun onBack() {
        when {
            drawer.searchActive -> drawer.closeSearch()
            drawerProgress > 0f -> animateDrawer(0f)
        }
    }

    /** Co ma prawo liczyć fizykę i słuchać czujników w tej chwili. */
    private fun updateLive() {
        val active = resumedNow && focused
        homeSim.setLive(active && prefs.gravityMode && drawerProgress == 0f && drag == null)
        drawerSim.setLive(active && drawerProgress >= 1f)
    }

    // ================================================================== UI

    private fun buildUi() {
        root = FrameLayout(this)
        homeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        workspace = Workspace(this, this)
        indicator = PageIndicator(this)
        dock = DockView(this, this)
        homeContainer.addView(workspace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        homeContainer.addView(indicator, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18)))
        homeContainer.addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(100)))
        root.addView(homeContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        gravityBtn = ImageButton(this).apply {
            setBackgroundResource(R.drawable.btn_bg)
            setImageResource(R.drawable.ic_gravity)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(9), dp(9), dp(9), dp(9))
            contentDescription = tr("Gravity", "Grawitacja")
            setOnClickListener { setGravityMode(!prefs.gravityMode) }
        }
        root.addView(gravityBtn, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(14)
        })

        drawer = DrawerLayer(this, drawerSim, this)
        drawer.visibility = View.GONE
        root.addView(drawer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        dragLayer = FrameLayout(this)
        root.addView(dragLayer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)

        root.setOnApplyWindowInsetsListener { _, insets ->
            val b = Compat.bars(insets)
            val barTop = b[1]
            // dok nieco wyżej nad krawędzią, jak w HyperOS
            homeContainer.setPadding(0, barTop + dp(10), 0, b[3] + dp(20))
            val lp = gravityBtn.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != barTop + dp(6)) {
                lp.topMargin = barTop + dp(6)
                gravityBtn.layoutParams = lp
            }
            insets
        }
        workspace.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) onWorkspaceSized(r - l, b - t)
        }
    }

    private fun onWorkspaceSized(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (prefs.gridRows <= 0) {
            val cellW = w.toFloat() / cols
            prefs.gridRows = (h / (cellW * 1.15f)).roundToInt().coerceIn(4, 8)
        }
        if (rows != prefs.gridRows) {
            rows = prefs.gridRows
            model.fitToGrid(cols, rows)
            model.save()
            root.post { bindHome(workspace.currentPage) }
        } else if (prefs.gravityMode) {
            root.post { reenterGravity() }
        }
    }

    // ================================================================== dane

    private fun appMap(): Map<String, AppEntry> = repo.apps.associateBy { it.key }

    private fun onAppsChanged() {
        if (!repo.loaded) return
        val apps = appMap()
        val imported = importFileIfAny(apps)
        if (model.isNew) setupDefaults(apps)
        handleNewApps(apps)
        // usuń z pulpitu aplikacje odinstalowane (tylko z profilu głównego – profil pracy może być wstrzymany)
        // „zniknęło” = pakiet naprawdę odinstalowany (albo aplikacja zmieniła aktywność startową), a nie chwilowa
        // luka w liście (karta SD odmontowana, błąd LauncherApps) – inaczej taka luka kasowała układ na zawsze
        val um = getSystemService(UserManager::class.java)
        val mySerial = um.getSerialNumberForUser(Process.myUserHandle())
        val mainLoaded = apps.keys.any { it.endsWith("#$mySerial") }
        fun pkgOf(key: String) = key.substringBefore('/')
        fun serialOf(key: String) = key.substringAfterLast('#', "").toLongOrNull()
        fun installed(pkg: String) = runCatching { packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
        fun gone(key: String): Boolean {
            if (key in apps) return false
            val serial = serialOf(key) ?: return false
            // profil (np. pracy) usunięty na stałe
            if (serial != mySerial) return um.getUserForSerialNumber(serial) == null
            if (!mainLoaded) return false
            val pkg = pkgOf(key)
            return !installed(pkg) || apps.keys.any { pkgOf(it) == pkg && it.endsWith("#$serial") }
        }
        var changed = false
        // widżet znika z pulpitu tylko, gdy jego aplikacja jest naprawdę odinstalowana (albo profil usunięty).
        // Chwilowy brak informacji (aktualizacja dostawcy, wstrzymany profil pracy, karta SD) go nie kasuje –
        // wcześniej sam brak getAppWidgetInfo usuwał widżet na zawsze, np. przy aktualizacji aplikacji.
        fun widgetGone(item: HomeItem): Boolean {
            if (item.type != HomeItem.WIDGET) return false
            val info = awm.getAppWidgetInfo(item.widgetId)
            if (info != null) {
                // starszy zapis bez dostawcy: uzupełnij, póki system go zna
                if (item.provider.isEmpty()) { item.provider = providerKey(info); changed = true }
                return false
            }
            if (item.provider.isEmpty()) return false          // nie wiemy, czyj – nie zgadujemy, zostaje
            val serial = item.provider.substringAfterLast('#', "").toLongOrNull() ?: return false
            if (serial != mySerial) return um.getUserForSerialNumber(serial) == null
            val pkg = ComponentName.unflattenFromString(item.provider.substringBeforeLast('#'))?.packageName ?: return false
            return !installed(pkg)
        }
        for (p in model.pages) if (p.removeAll { item ->
                if (widgetGone(item)) {
                    // zwolnij identyfikator u systemu (jak przy ręcznym usunięciu widżetu)
                    widgetViews.remove(item.widgetId)
                    runCatching { widgetHost.deleteAppWidgetId(item.widgetId) }
                    true
                } else !item.isWidget && gone(item.appKey)
            }) changed = true
        if (model.dock.removeAll { gone(it) }) changed = true
        if (changed) model.save()
        bindHome(if (imported) 0 else workspace.currentPage)
        drawer.basket.setApps(repo.apps)
        if (imported) root.post { processWidgetQueue() }
    }

    // ================================================================== import układu (np. z POCO)

    private class Place(val provider: ComponentName, val page: Int, val x: Int, val y: Int, val w: Int, val h: Int)

    private val widgetQueue = ArrayDeque<Place>()
    private var pendingPlace: Place? = null

    /** plik files/layout_import.json (wgrywany przez adb run-as) zastępuje układ pulpitu */
    private fun importFileIfAny(apps: Map<String, AppEntry>): Boolean {
        val f = File(filesDir, IMPORT_FILE)
        if (!f.exists()) return false
        val text = runCatching { f.readText() }.getOrNull()
        f.delete()
        if (text.isNullOrBlank()) return false
        return try {
            importLayout(JSONObject(text), apps)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "import układu nieudany", t)
            false
        }
    }

    private fun importLayout(o: JSONObject, apps: Map<String, AppEntry>) {
        val c = o.optInt("cols", prefs.gridCols).coerceIn(3, 7)
        val r = o.optInt("rows", rows).coerceIn(4, 12)
        prefs.gridCols = c
        prefs.gridRows = r
        rows = r
        if (o.has("iconDp")) prefs.iconSizeDp = o.getDouble("iconDp").toFloat()
        // "add": true = tylko dołóż elementy do istniejącego układu (bez kasowania)
        val addOnly = o.optBoolean("add")
        val oldPages = ArrayList(model.pages)
        if (!addOnly) {
            for (p in model.pages) for (it in p) if (it.type == HomeItem.WIDGET) runCatching { widgetHost.deleteAppWidgetId(it.widgetId) }
            widgetViews.clear()
            widgetQueue.clear()
            model.dock.clear()
            oldPages.clear()
        }
        model.pages.clear()

        val me = Process.myUserHandle()
        val byLabel = HashMap<String, MutableList<AppEntry>>()
        for (a in apps.values) byLabel.getOrPut(normText(a.label)) { ArrayList() } += a
        fun find(e: JSONObject): AppEntry? {
            val pkg = e.optString("pkg")
            val cands = if (pkg.isNotEmpty()) apps.values.filter { it.packageName == pkg }
            else byLabel[normText(e.optString("label"))].orEmpty()
            if (cands.isEmpty()) return null
            val main = cands.filter { it.user == me }
            val other = cands.filter { it.user != me }
            return if (e.optBoolean("clone")) other.firstOrNull() ?: main.firstOrNull()
            else main.firstOrNull() ?: cands.first()
        }

        val missing = ArrayList<String>()
        val pa = o.getJSONArray("pages")
        for (pi in 0 until max(pa.length(), oldPages.size)) {
            val list = oldPages.getOrNull(pi) ?: ArrayList()
            if (pi >= pa.length()) {
                model.pages.add(list)
                continue
            }
            val arr = pa.getJSONArray(pi)
            for (k in 0 until arr.length()) {
                val e = arr.getJSONObject(k)
                val x = e.optInt("x")
                val y = e.optInt("y")
                val w = e.optInt("w", 1)
                val h = e.optInt("h", 1)
                when (e.optString("t", "app")) {
                    "clock" -> list += HomeItem(HomeItem.CLOCK, appKey = e.optString("zone"), x = x, y = y, spanX = w, spanY = h)
                    "widget" -> ComponentName.unflattenFromString(e.optString("provider"))?.let { widgetQueue += Place(it, pi, x, y, w, h) }
                    else -> {
                        val a = find(e)
                        if (a == null) missing += e.optString("label")
                        else if (list.none { it.appKey == a.key || (x in it.x until it.x + it.spanX && y in it.y until it.y + it.spanY) })
                            list += HomeItem(HomeItem.APP, appKey = a.key, x = x, y = y)
                    }
                }
            }
            model.pages.add(list)
        }
        if (model.pages.isEmpty()) model.pages.add(ArrayList())
        val da = o.optJSONArray("dock")
        if (da != null) for (k in 0 until da.length()) {
            val e = da.getJSONObject(k)
            val a = find(e)
            if (a == null) missing += e.optString("label") else if (a.key !in model.dock) model.dock += a.key
        }
        model.save()
        Log.i(TAG, "import: ${model.pages.size} stron, dok=${model.dock.size}, widżety w kolejce=${widgetQueue.size}, nie znaleziono=$missing")
        Toast.makeText(
            this,
            if (missing.isEmpty()) tr("Home layout imported", "Zaimportowano układ pulpitu") else tr("Layout imported (missing: ${missing.joinToString()})", "Zaimportowano układ (brak: ${missing.joinToString()})"),
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun findProvider(cn: ComponentName): AppWidgetProviderInfo? {
        val um = getSystemService(UserManager::class.java)
        return um.userProfiles.asSequence()
            .flatMap { runCatching { awm.getInstalledProvidersForProfile(it) }.getOrDefault(emptyList()).asSequence() }
            .firstOrNull { it.provider == cn }
    }

    /** kolejne widżety z importu – każdy może wymagać systemowej zgody */
    private fun processWidgetQueue() {
        if (pendingWidgetId != -1) return
        while (widgetQueue.isNotEmpty()) {
            val pl = widgetQueue.removeFirst()
            val info = findProvider(pl.provider)
            if (info == null) {
                Log.w(TAG, "brak dostawcy widżetu ${pl.provider.flattenToShortString()}")
                continue
            }
            pendingPlace = pl
            startAddWidget(info)
            return
        }
    }

    private fun widgetFlowDone() {
        pendingWidgetId = -1
        pendingWidgetInfo = null
        pendingPlace = null
        if (widgetQueue.isNotEmpty()) root.post { processWidgetQueue() }
    }

    /** nowo zainstalowane aplikacje -> na pulpit (jeśli włączone w ustawieniach) */
    private fun handleNewApps(apps: Map<String, AppEntry>) {
        val known = prefs.knownApps
        val keys = apps.keys
        if (known.isNotEmpty() && prefs.newAppsToHome) {
            val onHome = HashSet<String>(model.dock)
            for (p in model.pages) for (it in p) if (!it.isWidget) onHome += it.appKey
            var added = false
            for (k in keys) {
                if (k in known || k in onHome) continue
                val a = apps[k] ?: continue
                if (a.isWork) continue
                model.addToFirstFree(HomeItem(HomeItem.APP, appKey = k), cols, rows, 0)
                added = true
            }
            if (added) model.save()
        }
        if (known != keys) prefs.knownApps = keys
    }

    private fun setupDefaults(apps: Map<String, AppEntry>) {
        val pm = packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        )
        val all = apps.values.filter { !it.isWork }
        for (i in intents) {
            val pkg = runCatching { pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
            if (pkg == null || pkg == "android") continue
            val app = all.firstOrNull { it.packageName == pkg } ?: continue
            if (app.key !in model.dock) model.dock += app.key
        }
        model.save()
        Log.d(TAG, "domyślny dok: ${model.dock}")
    }

    // Animowane widżety (np. płomień Duolingo) kręcą się bez końca i trzymają ekran w 120 Hz, choć nic innego się
    // nie rusza: ~18% procesora na leżącym pulpicie. Animacja gra, gdy pulpit żyje, i chwilę dłużej.
    private val pausedAnims = ArrayList<android.graphics.drawable.Animatable>()
    private val restWidgets = Runnable {
        for (v in widgetViews.values) if (v.isAttachedToWindow) pauseAnims(v)
        if (pausedAnims.isNotEmpty()) Log.d(TAG, "widżety: zatrzymane animacje: ${pausedAnims.size}")
    }

    private fun restWidgetsSoon() {
        root.removeCallbacks(restWidgets)
        root.postDelayed(restWidgets, WIDGET_REST_MS)
    }

    private fun wakeWidgets() {
        root.removeCallbacks(restWidgets)
        for (a in pausedAnims) runCatching { a.start() }
        pausedAnims.clear()
    }

    private fun pauseAnims(v: View) {
        fun pause(d: android.graphics.drawable.Drawable?) {
            when (d) {
                is android.graphics.drawable.LayerDrawable -> for (i in 0 until d.numberOfLayers) pause(d.getDrawable(i))
                is android.graphics.drawable.DrawableWrapper -> pause(d.drawable)
                is android.graphics.drawable.DrawableContainer -> if (d !is android.graphics.drawable.Animatable) pause(d.current)
                else -> {}
            }
            if (d is android.graphics.drawable.Animatable && d.isRunning) { d.stop(); pausedAnims += d }
        }
        pause(v.background)
        if (v is android.widget.ProgressBar && v.isIndeterminate) pause(v.indeterminateDrawable)
        if (v is android.widget.ImageView) pause(v.drawable)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) pauseAnims(v.getChildAt(i))
    }

    private fun widgetView(id: Int): AppWidgetHostView? {
        widgetViews[id]?.let { return it }
        val info = awm.getAppWidgetInfo(id) ?: return null
        return try {
            widgetHost.createView(this, id, info).also { widgetViews[id] = it }
        } catch (t: Throwable) {
            Log.w(TAG, "createView($id)", t)
            null
        }
    }

    private fun bindHome(current: Int) {
        if (::workspace.isInitialized) {
            captureOffsets()
            // stare strony odpinamy od fizyki: inaczej dalej były jej słuchaczem – niewidoczne krople leżały na dole,
            // a wspólny widok widżetu (ten sam w nowej stronie) spadał przez widoczne ikony i stawał na tych kroplach
            for (p in workspace.pages) if (p.inGravity) p.detachGravity()
        }
        val apps = appMap()
        val px = iconPx
        val labels = prefs.labels
        appliedIconPx = px
        appliedLabels = labels
        val pages = model.pages.mapIndexed { i, list ->
            HomePage(this, this).apply {
                showHint = i == 0 && model.pages.size == 1
                bind(list.mapNotNull { item ->
                    val v: View? = if (item.type == HomeItem.CLOCK) DualClockView(this@MainActivity, item.appKey)
                    else if (item.isWidget) widgetView(item.widgetId) else apps[item.appKey]?.let { a ->
                        IconView(this@MainActivity).apply { bind(a, px, labels) }
                    }
                    v?.let { item to it }
                })
            }
        }
        workspace.setPages(pages, current)
        workspace.pagingEnabled = true   // także w trybie grawitacji (przesunięcie po pustym miejscu)
        // dok pokazuje tylko rozwiązane wpisy (np. bez wstrzymanego profilu pracy) – indeksy widoku
        // tłumaczymy na indeksy modelu przez boundDock, żeby menu/przeciąganie trafiało we właściwą ikonę
        boundDock = model.dock.filter { it in apps }
        dock.bind(boundDock.mapNotNull { apps[it] }, px)
        indicator.set(pages.size, workspace.currentPage.toFloat())
        applyOffsets()
        if (prefs.gravityMode) root.post { reenterGravity() }
    }

    private fun currentPage(): HomePage? = workspace.pages.getOrNull(workspace.currentPage)

    // ================================================================== ustawienia

    private fun applySettings() {
        // pulpit: suwak (także ujemny i 0); szuflada zawsze z normalną grawitacją, żeby ikony leżały w koszu
        homeSim.gravityStrength = prefs.gravity
        drawerSim.gravityStrength = DRAWER_GRAVITY
        homeSim.motionStrength = prefs.motion
        drawerSim.motionStrength = prefs.motion
        for (s in listOf(homeSim, drawerSim)) {
            s.world.restitution = prefs.bounce
            s.world.bodyRestitution = prefs.bodyBounce
            s.world.friction = prefs.friction
            s.world.surfaceFriction = prefs.friction * 0.6f
            s.world.rotation = prefs.rotation
            // twarde granice wszędzie: ikony i widżety nigdy nie wchodzą na siebie
            s.world.hardContacts = true
        }
        // szuflada: gęsta sterta ikon – lekkie odbicia (10%); twarde granice pilnują, żeby ikony na siebie nie wchodziły
        drawerSim.world.restitution = DRAWER_BOUNCE
        drawerSim.world.bodyRestitution = DRAWER_BOUNCE
        // w gęstej stercie obrót od tarcia kręci ikonami bez końca – w szufladzie tylko się zsuwają
        drawerSim.world.rotation = false
        drawerSim.world.settleSpeed = 30f
        drawerSim.world.sleepEnabled = true
        homeSim.squish.amount = prefs.squish
        homeSim.squish.boxAmount = prefs.widgetSquish
        drawerSim.squish.amount = prefs.squish
        // ultra-żel tylko na pulpicie (szuflada ma gęstą stertę z twardymi granicami)
        homeSim.slime.amount = prefs.squish
        drawerSim.slime.amount = prefs.squish
        homeSim.slime.water = prefs.ultraGel
        if (!prefs.ultraGel) for (p in workspace.pages) p.clearWater()
        homeSim.slime.wateriness = prefs.wateriness
        homeSim.world.cohesion = prefs.cohesion
        homeSim.soft.fluidity = prefs.wateriness
        homeSim.soft.consistency = prefs.blobConsistency
        homeSim.soft.enabled = prefs.ultraGel && prefs.softWater
        if (prefs.ultraGel) {
            // woda: krople się nie odbijają, prawie bez tarcia spływają po sobie i rozlewają warstwami, nie obracają się
            homeSim.world.restitution = 0f
            homeSim.world.bodyRestitution = 0f
            val wq = prefs.wateriness * 2f   // skala sprzed ostatniej zmiany (50% = dawne 100%)
            // tarcie między kroplami 4% (przy zerowym zachowywały się dziwnie – ślizgały się bez końca)
            homeSim.world.friction = 0.04f
            homeSim.world.surfaceFriction = (0.07f - 0.1f * wq).coerceAtLeast(0.005f)
            homeSim.world.terminalSpeed = 2200f * resources.displayMetrics.density
        } else homeSim.world.terminalSpeed = 0f
        homeSim.wake()
        drawer.basket.setLook(prefs.iconSizeDp, prefs.labels, prefs.drawerScale)
        gravityBtn.visibility = if (prefs.showGravityButton) View.VISIBLE else View.GONE
        gravityBtn.isActivated = prefs.gravityMode
        if (repo.loaded && (iconPx != appliedIconPx || prefs.labels != appliedLabels)) bindHome(workspace.currentPage)
    }

    // ================================================================== tryb grawitacji

    private fun setGravityMode(on: Boolean, quiet: Boolean = false) {
        prefs.gravityMode = on
        gravityBtn.isActivated = on
        val page = currentPage()
        if (on) {
            workspace.snapToPage(workspace.currentPage, false)
            page?.enterGravity(homeSim)
        } else {
            homeSim.setLive(false)
            // wszystkie strony wracają na siatkę; ułożenie zapominamy
            for (p in workspace.pages) p.exitGravity(animate = p === page && !quiet)
            offsets.clear()
            saveOffsets()
        }
        updateLive()
        if (!quiet) Toast.makeText(this, if (on) tr("Gravity on – tilt your phone", "Grawitacja włączona – przechyl telefon") else tr("Icons are going back", "Ikony wracają na miejsca"), Toast.LENGTH_SHORT).show()
    }

    private fun reenterGravity() {
        if (!prefs.gravityMode) return
        val page = currentPage() ?: return
        if (page.width == 0) {
            // świeżo zbudowana strona (np. po aktualizacji aplikacji) nie ma jeszcze rozmiaru – wejdź po ułożeniu,
            // zamiast po cichu zostawić ją na siatce
            page.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or_: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    if (v.width > 0) root.post { if (currentPage() === v) reenterGravity() }
                }
            })
            return
        }
        page.enterGravity(homeSim)
        updateLive()
    }

    // ================================================================== odświeżanie ekranu

    private fun findHighRefreshMode(): Int {
        @Suppress("DEPRECATION")
        val d = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return 0
        val cur = d.mode
        return d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .maxByOrNull { it.refreshRate }?.modeId ?: 0
    }

    /** wysokie odświeżanie tylko gdy coś się animuje */
    private fun updateRefreshRate() {
        // szybki ruch, przeciąganie, szuflada: 120 Hz; same powoli dojeżdżające krople: zwykłe 60 Hz (bateria)
        val fast = (homeSim.running && !homeSim.calm) || (drawerSim.running && !drawerSim.calm) ||
            drawerAnim?.isRunning == true || drag != null
        val active = fast || homeSim.running || drawerSim.running
        if (Build.VERSION.SDK_INT >= 35) {
            // lekka prośba dla widoku – bez zmiany atrybutów okna (ta przebudowuje okno i przycina klatkę)
            root.requestedFrameRate = when {
                fast -> View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                active -> View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL
                else -> Float.NaN
            }
            return
        }
        val lp = window.attributes
        val want = if (fast) highModeId else 0
        if (lp.preferredDisplayModeId != want) {
            lp.preferredDisplayModeId = want
            window.attributes = lp
        }
    }

    // ================================================================== szuflada

    private fun setDrawerProgress(p: Float) {
        val wasOpen = drawerProgress >= 1f
        drawerProgress = p.coerceIn(0f, 1f)
        drawer.setProgress(drawerProgress)
        val q = drawerProgress
        homeContainer.scaleX = 1f - 0.07f * q
        homeContainer.scaleY = homeContainer.scaleX
        homeContainer.alpha = 1f - 0.55f * q
        val blur = 26f * resources.displayMetrics.density * q
        if (Build.VERSION.SDK_INT >= 31) {
            homeContainer.setRenderEffect(if (blur > 0.5f) RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) else null)
        }
        gravityBtn.alpha = 1f - q
        // rozmyta tapeta pod szufladą (jak w HyperOS)
        if (blurSupported && Build.VERSION.SDK_INT >= 31) {
            val r = (q * 60f * resources.displayMetrics.density).roundToInt()
            if (r != lastBlur) {
                lastBlur = r
                runCatching { window.setBackgroundBlurRadius(r) }
            }
        }
        if (wasOpen != (drawerProgress >= 1f) || drawerProgress == 0f) updateLive()
    }

    private fun animateDrawer(target: Float) {
        drawerAnim?.cancel()
        val from = drawerProgress
        if (from == target) {
            setDrawerProgress(target)
            return
        }
        if (target == 0f) drawer.closeSearch(false)
        drawerAnim = ValueAnimator.ofFloat(from, target).apply {
            duration = (140 + 260 * abs(target - from)).toLong()
            interpolator = if (target > from) PathInterpolator(0.2f, 0.9f, 0.3f, 1f) else DecelerateInterpolator(1.6f)
            addUpdateListener { setDrawerProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    updateRefreshRate()
                    updateLive()
                }
            })
            start()
        }
        updateRefreshRate()
    }

    private fun openDrawer() = animateDrawer(1f)

    override fun onVerticalDrag(dy: Float) {
        drawerAnim?.cancel()
        if (dy < 0f) setDrawerProgress(-dy / (root.height * 0.42f)) else if (drawerProgress > 0f) setDrawerProgress(0f)
    }

    override fun onVerticalRelease(dy: Float, vy: Float) {
        val v = dp(700).toFloat()
        if (dy > 0f && drawerProgress == 0f) {
            // jak w HyperOS: lewa połowa = powiadomienia, prawa = centrum sterowania
            if (dy > dp(60)) {
                if (lastDownX > root.width / 2f) AppActions.expandControlCenter(this) else AppActions.expandNotifications(this)
            }
            return
        }
        val open = vy < -v || (drawerProgress > 0.35f && vy < v)
        animateDrawer(if (open) 1f else 0f)
    }

    override fun onBasketCloseDrag(dy: Float) {
        drawerAnim?.cancel()
        if (drawer.searchActive) return
        setDrawerProgress(1f - dy / (root.height * 0.42f))
    }

    override fun onBasketCloseRelease(dy: Float, vy: Float) {
        if (drawer.searchActive) return
        val v = dp(700).toFloat()
        val close = vy > v || (drawerProgress < 0.65f && vy > -v)
        animateDrawer(if (close) 0f else 1f)
    }

    override fun onBasketTap(app: AppEntry, iconRectInView: Rect) {
        AppActions.launch(this, app, drawer.basket, iconRectInView)
    }

    override fun onSearchLaunch(app: AppEntry) {
        AppActions.launch(this, app, null, null)
    }

    override fun onDrawerSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    override val colorAnimations get() = prefs.colorAnimations

    /** 10 najczęściej używanych (uzupełnione dokiem i pierwszymi stronami, jak w POCO) */
    override fun suggestionKeys(): List<String> {
        if (!prefs.appSuggestions) return emptyList()
        val apps = appMap()
        val out = LinkedHashSet<String>()
        for (k in prefs.topApps(20)) if (k in apps && out.size < 10) out += k
        for (k in model.dock) if (k in apps && out.size < 10) out += k
        for (p in model.pages) for (it in p) if (!it.isWidget && it.appKey in apps && out.size < 10) out += it.appKey
        return out.toList()
    }

    override fun onBasketLongPress(app: AppEntry) {
        val onHome = model.dock.contains(app.key) || model.pages.any { p -> p.any { it.appKey == app.key } }
        val items = arrayOf(if (onHome) tr("Already on home screen", "Już jest na pulpicie") else tr("Add to home screen", "Dodaj na pulpit"), tr("App info", "Informacje o aplikacji"), tr("Uninstall", "Odinstaluj"))
        dialog().setTitle(app.label).setIcon(app.icon).danger(2).setItems(items) { _, which ->
            when (which) {
                0 -> if (!onHome) addAppsToHome(listOf(app))
                1 -> AppActions.appInfo(this, app)
                2 -> AppActions.uninstall(this, app)
            }
        }.show()
    }

    // ================================================================== Workspace.Listener

    override fun onPageScroll(position: Float) {
        indicator.set(workspace.pages.size, position)
        if (position != position.roundToInt().toFloat()) indicator.onScrolling()
        // tryb grawitacji: nowa strona rusza już przy końcu dojazdu (ogon animacji przewijania to ~150 ms bez ruchu)
        if (prefs.gravityMode && drag == null && workspace.settling &&
            abs(position - workspace.currentPage) < 0.12f) gravityToPage(workspace.currentPage, early = true)
    }

    override fun onPageSettled(index: Int) {
        indicator.set(workspace.pages.size, index.toFloat())
        indicator.onSettled()
        // tryb grawitacji przechodzi razem ze stroną: stara wraca na siatkę, nowa zaczyna spadać
        if (prefs.gravityMode && drag == null) gravityToPage(index, early = false)
    }

    private fun gravityToPage(index: Int, early: Boolean) {
        val cur = workspace.pages.getOrNull(index) ?: return
        if (early && cur.inGravity) return
        // poprzednia strona zostaje ułożona tak, jak leżała
        captureOffsets()
        for ((i, p) in workspace.pages.withIndex()) if (i != index && p.inGravity) p.detachGravity()
        if (!cur.inGravity && cur.width > 0) {
            if (early) {
                cur.enterGravity(homeSim)
                updateLive()
            } else {
                // następna klatka – żeby start fizyki i czujników nie przyciął końca przewijania
                root.post {
                    if (workspace.currentPage == index && !cur.inGravity && prefs.gravityMode) {
                        cur.enterGravity(homeSim)
                        updateLive()
                    }
                }
            }
        }
    }

    // ================================================================== dotknięcia elementów

    override fun onItemTap(page: HomePage, item: HomeItem, view: View) {
        if (item.isWidget) return
        val app = appMap()[item.appKey] ?: return
        AppActions.launch(this, app, view, Rect(0, 0, view.width, view.height))
    }

    override fun onDockTap(index: Int, view: IconView) {
        val app = view.app ?: return
        AppActions.launch(this, app, view, Rect(0, 0, view.width, view.height))
    }

    override fun onEmptyDoubleTap(page: HomePage) {
        if (!prefs.doubleTapLock) return
        val svc = GestureService.instance
        if (svc == null || !svc.lockScreen()) {
            Toast.makeText(this, tr("Turn on Gravity gestures to lock with a double tap", "Włącz gesty Gravity, żeby blokować podwójnym dotknięciem"), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onEmptyLongPress(page: HomePage) {
        val pageIdx = workspace.currentPage
        val canDelete = model.pages.size > 1 && model.pages.getOrNull(pageIdx)?.isEmpty() == true
        val options = ArrayList<Pair<String, () -> Unit>>()
        options += tr("Add apps…", "Dodaj aplikacje…") to { pickAppsToAdd() }
        options += tr("Add widget…", "Dodaj widżet…") to { pickWidget() }
        options += tr("New page", "Nowy pulpit") to { addPage() }
        if (canDelete) options += tr("Remove this page", "Usuń ten pulpit") to { deletePage(pageIdx) }
        options += (if (prefs.gravityMode) tr("Turn gravity off", "Wyłącz grawitację") else tr("Turn gravity on", "Włącz grawitację")) to { setGravityMode(!prefs.gravityMode) }
        options += tr("Wallpaper", "Tapeta") to { AppActions.changeWallpaper(this) }
        options += tr("Launcher settings", "Ustawienia launchera") to { startActivity(Intent(this, SettingsActivity::class.java)) }
        dialog().setItems(options.map { it.first }.toTypedArray()) { _, w -> options[w].second() }.show()
    }

    private fun addPage() {
        model.pages.add(ArrayList())
        model.save()
        bindHome(model.pages.size - 1)
    }

    private fun deletePage(i: Int) {
        if (model.pages.size <= 1) return
        model.pages.removeAt(i)
        model.save()
        bindHome((i - 1).coerceAtLeast(0))
    }

    private fun pickAppsToAdd() {
        val onHome = HashSet<String>(model.dock)
        for (p in model.pages) for (it in p) if (!it.isWidget) onHome += it.appKey
        val candidates = repo.apps.filter { it.key !in onHome }
        if (candidates.isEmpty()) {
            Toast.makeText(this, tr("All apps are already on the home screen", "Wszystkie aplikacje już są na pulpicie"), Toast.LENGTH_SHORT).show()
            return
        }
        // katalog: siatka ikon z wyszukiwarką, zaznaczanie kilku naraz
        AppPicker(this, candidates.sortedBy { it.label.lowercase() }) { addAppsToHome(it) }.show()
    }

    private fun addAppsToHome(apps: List<AppEntry>) {
        if (apps.isEmpty()) return
        var firstPage = -1
        for (a in apps) {
            val p = model.addToFirstFree(HomeItem(HomeItem.APP, appKey = a.key), cols, rows, workspace.currentPage)
            if (firstPage < 0) firstPage = p
        }
        model.save()
        if (drawerProgress > 0f) animateDrawer(0f)
        bindHome(if (firstPage >= 0) firstPage else workspace.currentPage)
        Toast.makeText(this, if (apps.size == 1) tr("Added to home screen", "Dodano na pulpit") else tr("Added ${apps.size} apps", "Dodano ${apps.size} aplikacji"), Toast.LENGTH_SHORT).show()
    }

    private fun showItemMenu(item: HomeItem?, dockIndex: Int) {
        if (item != null && item.isWidget) {
            dialog().setTitle(tr("Widget", "Widżet")).danger(1).setItems(arrayOf(tr("Resize", "Zmień rozmiar"), tr("Remove widget", "Usuń widżet"))) { _, w ->
                if (w == 0) resizeWidget(item) else removeWidget(item)
            }.show()
            return
        }
        val key = item?.appKey ?: model.dock.getOrNull(dockIndex) ?: return
        val app = appMap()[key] ?: return
        val removeLabel = if (item == null) tr("Remove from dock", "Usuń z doku") else tr("Remove from home screen", "Usuń z pulpitu")
        // „Odinstaluj” tylko w szufladzie – na pulpicie łatwo go trafić przypadkiem
        dialog().setTitle(app.label).setIcon(app.icon).setItems(arrayOf(tr("App info", "Informacje o aplikacji"), removeLabel)) { _, w ->
            when (w) {
                0 -> AppActions.appInfo(this, app)
                1 -> {
                    if (item == null) model.dock.removeAt(dockIndex) else model.pages.forEach { it.remove(item) }
                    val cur = model.removeEmptyPages(workspace.currentPage)
                    model.save()
                    bindHome(cur)
                }
            }
        }.show()
    }

    /** menu w stylu matowego szkła (ten sam łańcuch co AlertDialog.Builder) */
    private fun dialog() = GlassMenu(this)

    // ================================================================== przeciąganie

    private class Drag(
        val item: HomeItem?, val dockIndex: Int, val fromPage: Int, val source: View,
        val floating: ImageView, val offX: Float, val offY: Float, val startX: Float, val startY: Float,
    ) {
        var moved = false
    }

    private var drag: Drag? = null
    private var edgeDir = 0
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop * 1.5f }

    private val edgeRunnable = object : Runnable {
        override fun run() {
            if (drag == null || edgeDir == 0) return
            val target = workspace.currentPage + edgeDir
            if (target < 0) return
            if (target >= workspace.pages.size) {
                model.pages.add(ArrayList())
                workspace.addPage(HomePage(this@MainActivity, this@MainActivity))
            }
            currentPage()?.dropHint = null
            workspace.snapToPage(target)
            root.postDelayed(this, 900)
        }
    }

    override fun onItemLongPress(page: HomePage, item: HomeItem, view: View, rawX: Float, rawY: Float) {
        startDrag(item, -1, workspace.currentPage, view, rawX, rawY)
    }

    /** tryb grawitacji: przytrzymanie ikony w miejscu – jej menu (bez przeciągania na siatkę) */
    override fun onGravityItemLongPress(item: HomeItem) = showItemMenu(item, -1)

    override fun onDockLongPress(index: Int, view: IconView, rawX: Float, rawY: Float) {
        val mi = dockModelIndex(index)
        if (mi < 0) return
        startDrag(null, mi, -1, view, rawX, rawY)
    }

    private var boundDock: List<String> = emptyList()

    /** pozycja ikony w widoku doku -> indeks w model.dock (-1 gdy brak) */
    private fun dockModelIndex(viewIndex: Int) = boundDock.getOrNull(viewIndex)?.let { model.dock.indexOf(it) } ?: -1

    /** miejsce wstawienia w widoku doku -> miejsce wstawienia w model.dock */
    private fun dockModelSlot(viewSlot: Int): Int =
        if (viewSlot < boundDock.size) model.dock.indexOf(boundDock[viewSlot.coerceAtLeast(0)]).coerceAtLeast(0) else model.dock.size

    private fun startDrag(item: HomeItem?, dockIndex: Int, fromPage: Int, view: View, rawX: Float, rawY: Float) {
        if (drag != null || view.width == 0) return
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val dl = IntArray(2)
        dragLayer.getLocationOnScreen(dl)
        val iv = ImageView(this).apply { setImageBitmap(bmp) }
        dragLayer.addView(iv, FrameLayout.LayoutParams(view.width, view.height))
        iv.x = (loc[0] - dl[0]).toFloat()
        iv.y = (loc[1] - dl[1]).toFloat()
        iv.animate().scaleX(1.1f).scaleY(1.1f).setDuration(140).start()
        view.alpha = 0f
        drag = Drag(item, dockIndex, fromPage, view, iv, rawX - loc[0], rawY - loc[1], rawX, rawY)
        updateLive()
        updateRefreshRate()
    }

    override fun onDragMove(rawX: Float, rawY: Float) {
        val d = drag ?: return
        if (!d.moved && hypot(rawX - d.startX, rawY - d.startY) > slop) d.moved = true
        val dl = IntArray(2)
        dragLayer.getLocationOnScreen(dl)
        d.floating.x = rawX - d.offX - dl[0]
        d.floating.y = rawY - d.offY - dl[1]
        if (!d.moved) return
        val w = root.width
        val dir = when {
            rawX < dp(22) -> -1
            rawX > w - dp(22) -> 1
            else -> 0
        }
        if (dir != edgeDir) {
            edgeDir = dir
            root.removeCallbacks(edgeRunnable)
            if (dir != 0) root.postDelayed(edgeRunnable, 550)
        }
        val t = computeDrop(rawX, rawY, d)
        val page = currentPage()
        page?.dropHint = if (t.type == DROP_PAGE && t.valid && page != null) {
            val sx = d.item?.spanX ?: 1
            val sy = d.item?.spanY ?: 1
            page.cellRect(t.x, t.y, sx, sy).apply { inset(dp(4).toFloat(), dp(4).toFloat()) }
        } else null
    }

    private class DropTarget(val type: Int, val x: Int = 0, val y: Int = 0, val index: Int = 0, val valid: Boolean = false)

    private fun computeDrop(rawX: Float, rawY: Float, d: Drag): DropTarget {
        val dockLoc = IntArray(2)
        dock.getLocationOnScreen(dockLoc)
        val isWidget = d.item?.isWidget == true
        if (!isWidget && rawY >= dockLoc[1]) {
            return DropTarget(DROP_DOCK, index = dockModelSlot(dock.dropIndex(rawX - dockLoc[0])), valid = true)
        }
        val page = currentPage() ?: return DropTarget(DROP_NONE)
        val pl = IntArray(2)
        page.getLocationOnScreen(pl)
        val p = workspace.currentPage
        if (isWidget) {
            val it = d.item!!
            val dl = IntArray(2)
            dragLayer.getLocationOnScreen(dl)
            val left = d.floating.x + dl[0] - pl[0]
            val top = d.floating.y + dl[1] - pl[1]
            val cx = (left / page.cellW).roundToInt().coerceIn(0, max(0, cols - it.spanX))
            val cy = (top / page.cellH).roundToInt().coerceIn(0, max(0, rows - it.spanY))
            return DropTarget(DROP_PAGE, cx, cy, valid = model.isFree(p, cx, cy, it.spanX, it.spanY, cols, rows, it))
        }
        val cell = page.cellAt(rawX - pl[0], rawY - pl[1])
        val occupant = model.itemAt(p, cell[0], cell[1])
        val valid = occupant == null || occupant === d.item || !occupant.isWidget
        return DropTarget(DROP_PAGE, cell[0], cell[1], valid = valid)
    }

    override fun onDragEnd(rawX: Float, rawY: Float, cancelled: Boolean) {
        val d = drag ?: return
        drag = null
        edgeDir = 0
        root.removeCallbacks(edgeRunnable)
        for (p in workspace.pages) p.dropHint = null
        val target = if (!cancelled && d.moved) computeDrop(rawX, rawY, d) else null
        val ok = target != null && target.valid && applyDrop(d, target)
        if (!ok) {
            // wróć na miejsce
            val loc = IntArray(2)
            d.source.getLocationOnScreen(loc)
            val dl = IntArray(2)
            dragLayer.getLocationOnScreen(dl)
            d.floating.animate().x((loc[0] - dl[0]).toFloat()).y((loc[1] - dl[1]).toFloat()).scaleX(1f).scaleY(1f)
                .setDuration(200).withEndAction {
                    dragLayer.removeView(d.floating)
                    d.source.alpha = 1f
                }.start()
            // pusta strona dodana podczas przeciągania
            val cur = model.removeEmptyPages(workspace.currentPage)
            if (workspace.pages.size != model.pages.size) bindHome(cur)
            if (!d.moved && !cancelled) showItemMenu(d.item, d.dockIndex)
        } else {
            d.floating.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setDuration(160)
                .withEndAction { dragLayer.removeView(d.floating) }.start()
            val cur = model.removeEmptyPages(workspace.currentPage)
            model.save()
            bindHome(cur)
        }
        updateLive()
        updateRefreshRate()
    }

    /** zmiana modelu po upuszczeniu; false = nieprawidłowe miejsce */
    private fun applyDrop(d: Drag, t: DropTarget): Boolean {
        val p = workspace.currentPage
        while (model.pages.size <= p) model.pages.add(ArrayList())
        val item = d.item
        if (t.type == DROP_DOCK) {
            if (item == null) {
                // przestawienie w doku
                val key = model.dock.removeAt(d.dockIndex)
                var idx = t.index
                if (idx > d.dockIndex) idx--
                model.dock.add(idx.coerceIn(0, model.dock.size), key)
                return true
            }
            if (item.isWidget) return false
            if (model.dock.size < DOCK_MAX) {
                model.pages.getOrNull(d.fromPage)?.remove(item)
                model.dock.add(t.index.coerceIn(0, model.dock.size), item.appKey)
            } else {
                // pełny dok: zamiana z ikoną w tym miejscu
                val occ = t.index.coerceIn(0, model.dock.size - 1)
                val other = model.dock[occ]
                model.dock[occ] = item.appKey
                item.appKey = other
            }
            return true
        }
        if (t.type != DROP_PAGE) return false
        if (item == null) {
            // z doku na stronę
            val key = model.dock.getOrNull(d.dockIndex) ?: return false
            val occupant = model.itemAt(p, t.x, t.y)
            if (occupant == null) {
                model.dock.removeAt(d.dockIndex)
                model.pages[p] += HomeItem(HomeItem.APP, appKey = key, x = t.x, y = t.y)
            } else if (!occupant.isWidget) {
                model.dock[d.dockIndex] = occupant.appKey
                occupant.appKey = key
            } else return false
            return true
        }
        if (model.isFree(p, t.x, t.y, item.spanX, item.spanY, cols, rows, item)) {
            model.pages.getOrNull(d.fromPage)?.remove(item)
            item.x = t.x
            item.y = t.y
            model.pages[p] += item
            return true
        }
        if (item.isWidget) return false
        val occupant = model.itemAt(p, t.x, t.y) ?: return false
        if (occupant.isWidget || occupant === item) return false
        // zamiana miejscami dwóch ikon
        model.pages[p].remove(occupant)
        model.pages.getOrNull(d.fromPage)?.remove(item)
        occupant.x = item.x
        occupant.y = item.y
        model.pages.getOrNull(d.fromPage)?.add(occupant)
        item.x = t.x
        item.y = t.y
        model.pages[p] += item
        return true
    }

    // ================================================================== widżety

    private var pendingWidgetId = -1
    private var pendingWidgetInfo: AppWidgetProviderInfo? = null

    private fun pickWidget() {
        val um = getSystemService(UserManager::class.java)
        val providers = um.userProfiles.flatMap { runCatching { awm.getInstalledProvidersForProfile(it) }.getOrDefault(emptyList()) }
        if (providers.isEmpty()) {
            Toast.makeText(this, tr("No widgets available", "Brak dostępnych widżetów"), Toast.LENGTH_SHORT).show()
            return
        }
        val pm = packageManager
        val rowsList = providers.map {
            val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it.provider.packageName, 0)).toString() }.getOrDefault(it.provider.packageName)
            WidgetPicker.Row(it, app, it.loadLabel(pm) ?: "", spanFor(it))
        }
        // katalog z podglądami (jak w Androidzie), pogrupowany według aplikacji
        WidgetPicker(this, rowsList) { startAddWidget(it) }.show()
    }

    /** opcje rozmiaru (dp) dla widżetu w domyślnym rozmiarze – te same marginesy co HomePage.rectFor */
    private fun widgetOptions(info: AppWidgetProviderInfo): Bundle {
        val (cw, ch) = cellSizePx()
        val (sx, sy) = spanFor(info)
        val d = resources.displayMetrics.density
        val wDp = ((cw * sx - cw * 0.45f) / d).coerceAtLeast(40f)
        val hDp = ((ch * sy - ch * 0.32f) / d).coerceAtLeast(40f)
        return Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp.toInt())
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp.toInt())
            if (Build.VERSION.SDK_INT >= 31) putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(android.util.SizeF(wDp, hDp)))
        }
    }

    private fun cellSizePx(): Pair<Float, Float> {
        val w = workspace.width.coerceAtLeast(1)
        val h = workspace.height.coerceAtLeast(1)
        return w.toFloat() / cols to h.toFloat() / rows
    }

    private fun spanFor(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val (cw, ch) = cellSizePx()
        var sx = ceil((info.minWidth + dp(8)) / cw).toInt()
        var sy = ceil((info.minHeight + dp(8)) / ch).toInt()
        if (Build.VERSION.SDK_INT >= 31) {
            if (info.targetCellWidth > 0) sx = info.targetCellWidth
            if (info.targetCellHeight > 0) sy = info.targetCellHeight
        }
        return sx.coerceIn(1, cols) to sy.coerceIn(1, rows)
    }

    private fun minSpanFor(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val (cw, ch) = cellSizePx()
        val mw = if (info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0 && info.minResizeWidth > 0) info.minResizeWidth else info.minWidth
        val mh = if (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0 && info.minResizeHeight > 0) info.minResizeHeight else info.minHeight
        return ceil((mw + dp(8)) / cw).toInt().coerceIn(1, cols) to ceil((mh + dp(8)) / ch).toInt().coerceIn(1, rows)
    }

    @Suppress("DEPRECATION")
    private fun startAddWidget(info: AppWidgetProviderInfo) {
        val id = widgetHost.allocateAppWidgetId()
        pendingWidgetId = id
        pendingWidgetInfo = info
        // rozmiar podajemy od razu przy wiązaniu – pierwsza wersja widżetu ma się narysować w docelowym rozmiarze
        val ok = runCatching { awm.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, widgetOptions(info)) }.getOrDefault(false)
        if (ok) {
            configureOrAddWidget()
        } else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            try {
                startActivityForResult(i, REQ_BIND)
            } catch (t: Throwable) {
                Log.w(TAG, "bind", t)
                widgetHost.deleteAppWidgetId(id)
                Toast.makeText(this, tr("The system didn't allow adding the widget", "System nie pozwolił dodać widżetu"), Toast.LENGTH_SHORT).show()
                widgetFlowDone()
            }
        }
    }

    private fun configureOrAddWidget() {
        val id = pendingWidgetId
        val info = pendingWidgetInfo ?: return
        val configOptional = Build.VERSION.SDK_INT >= 31 &&
            (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) != 0
        val needsConfig = info.configure != null && !configOptional
        if (needsConfig) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, null)
                return
            } catch (t: Throwable) {
                Log.w(TAG, "configure", t)
            }
        }
        addWidget(id, info)
    }

    /** „pakiet/klasa#numer profilu” dostawcy widżetu (zapisywany przy widżecie na pulpicie) */
    private fun providerKey(info: AppWidgetProviderInfo): String {
        val serial = getSystemService(UserManager::class.java).getSerialNumberForUser(info.profile)
        return info.provider.flattenToString() + "#" + serial
    }

    private fun addWidget(id: Int, info: AppWidgetProviderInfo) {
        val pl = pendingPlace
        val prov = providerKey(info)
        val p: Int
        if (pl != null) {
            // widżet z importu: dokładnie to miejsce, jeśli wolne
            while (model.pages.size <= pl.page) model.pages.add(ArrayList())
            val w = pl.w.coerceIn(1, cols)
            val h = pl.h.coerceIn(1, rows)
            if (model.isFree(pl.page, pl.x, pl.y, w, h, cols, rows)) {
                model.pages[pl.page] += HomeItem(HomeItem.WIDGET, widgetId = id, x = pl.x, y = pl.y, spanX = w, spanY = h, provider = prov)
                p = pl.page
            } else {
                p = model.addToFirstFree(HomeItem(HomeItem.WIDGET, widgetId = id, spanX = w, spanY = h, provider = prov), cols, rows, pl.page)
            }
        } else {
            val (sx, sy) = spanFor(info)
            p = model.addToFirstFree(HomeItem(HomeItem.WIDGET, widgetId = id, spanX = sx, spanY = sy, provider = prov), cols, rows, workspace.currentPage)
        }
        if (p < 0) {
            widgetHost.deleteAppWidgetId(id)
            widgetFlowDone()
            return
        }
        model.save()
        bindHome(if (pl != null) workspace.currentPage else p)
        widgetFlowDone()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val id = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId) ?: pendingWidgetId
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK) configureOrAddWidget() else {
                widgetHost.deleteAppWidgetId(id)
                widgetFlowDone()
            }
            REQ_CONFIG -> {
                val info = pendingWidgetInfo
                if (resultCode == RESULT_OK && info != null) addWidget(id, info) else {
                    widgetHost.deleteAppWidgetId(id)
                    widgetFlowDone()
                }
            }
        }
    }

    private fun removeWidget(item: HomeItem) {
        model.pages.forEach { it.remove(item) }
        widgetViews.remove(item.widgetId)
        runCatching { widgetHost.deleteAppWidgetId(item.widgetId) }
        val cur = model.removeEmptyPages(workspace.currentPage)
        model.save()
        bindHome(cur)
    }

    private fun resizeWidget(item: HomeItem) {
        val info = awm.getAppWidgetInfo(item.widgetId) ?: return
        val (minX, minY) = minSpanFor(info)
        val page = model.pages.indexOfFirst { it.contains(item) }
        if (page < 0) return
        // każdy rozmiar dostaje najbliższe wolne miejsce na tym pulpicie (nie tylko obecną pozycję) –
        // dzięki temu po zmniejszeniu da się wrócić do większego, np. pierwotnego 4×2
        val options = ArrayList<Triple<Int, Int, Pair<Int, Int>>>()
        for (h in minY..rows) for (w in minX..cols) {
            if (w * h > 24) continue
            val spot = nearestFree(page, item, w, h) ?: continue
            options += Triple(w, h, spot)
        }
        if (options.isEmpty()) {
            Toast.makeText(this, tr("No room for another size", "Brak miejsca na inny rozmiar"), Toast.LENGTH_SHORT).show()
            return
        }
        val (defX, defY) = spanFor(info)
        val labels = options.map {
            var s = "${it.first} × ${it.second}"
            if (it.first == item.spanX && it.second == item.spanY) s += "  (" + tr("current", "teraz") + ")"
            else if (it.first == defX && it.second == defY) s += "  (" + tr("default", "domyślny") + ")"
            s
        }
        dialog().setTitle(tr("Widget size", "Rozmiar widżetu")).setItems(labels.toTypedArray()) { _, which ->
            val (w, h, spot) = options[which]
            item.x = spot.first
            item.y = spot.second
            item.spanX = w
            item.spanY = h
            model.save()
            bindHome(page)
        }.show()
    }

    /** najbliższa (w komórkach) pozycja, gdzie widżet w rozmiarze w×h zmieści się na pulpicie, albo null */
    private fun nearestFree(page: Int, item: HomeItem, w: Int, h: Int): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var bestD = Int.MAX_VALUE
        for (y in 0..(rows - h)) for (x in 0..(cols - w)) {
            if (!model.isFree(page, x, y, w, h, cols, rows, item)) continue
            val d = abs(x - item.x) + abs(y - item.y) * 2
            if (d < bestD) { bestD = d; best = x to y }
        }
        return best
    }

    companion object {
        /** pulpit Gravity jest na wierzchu (usługa gestów rozpoznaje po tym aplikacje bez własnej nazwy okna) */
        @Volatile
        var homeVisible = false
            private set

        private const val TAG = "GravityMain"
        private const val DRAWER_BOUNCE = 0.1f
        private const val DRAWER_GRAVITY = 0.175f
        /** po jakim czasie bezruchu pulpitu stają animacje widżetów */
        private const val WIDGET_REST_MS = 5000L
        private const val WIDGET_HOST_ID = 1024
        private const val REQ_BIND = 11
        private const val REQ_CONFIG = 12
        private const val DOCK_MAX = 5
        private const val DROP_NONE = 0
        private const val DROP_PAGE = 1
        private const val DROP_DOCK = 2
        private const val IMPORT_FILE = "layout_import.json"
    }
}
