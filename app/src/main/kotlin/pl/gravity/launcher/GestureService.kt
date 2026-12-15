package pl.gravity.launcher

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * Gesty nawigacji w stylu HyperOS dla Gravity jako ekranu głównego.
 *
 * HyperOS przy obcym launcherze wymusza 3 przyciski, a jego gesty działają tylko z launcherem Xiaomi.
 * Ta usługa ułatwień dostępu:
 *  - NIE czyta zawartości ekranu (canRetrieveWindowContent=false); dostaje tylko nazwę pakietu
 *    aplikacji na pierwszym planie (lista ostatnio używanych jest tylko w pamięci, nigdzie nie zapisywana), żeby „wstecz”
 *    z ostatnich aplikacji wróciło do niej – POCO-we ostatnie zawsze idą na ekran główny,
 *  - kładzie paski przy krawędziach: z boku = „wstecz”, z dołu w górę = „home”,
 *    w górę i przytrzymaj = ostatnie aplikacje (otwierają się od razu, jeszcze z palcem na ekranie),
 *  - jeśli ma WRITE_SECURE_SETTINGS (adb), sama chowa 3 przyciski i przywraca je po wyłączeniu.
 * Działa tylko, gdy Gravity jest domyślnym ekranem głównym.
 */
class GestureService : AccessibilityService(), RecentsOverlay.Host {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val strips = ArrayList<View>()
    private var arrow: BackArrowView? = null
    private var arrowLp: WindowManager.LayoutParams? = null
    /** aplikacja na pierwszym planie przed otwarciem ostatnich (null = pulpit) */
    @Volatile private var lastApp: String? = null
    @Volatile private var recentsOnTop = false
    private var recentsAt = 0L
    /** dotknięto „wyczyść wszystko” w ostatnich – wtedy nie wracamy do aplikacji */
    private var clearAllPressed = false
    private var clearGuard: View? = null
    private var imePkgs: Set<String> = emptySet()
    private val d get() = resources.displayMetrics.density
    private val weChangedFsg get() = Prefs(this).fsgOwned

    // ---- własny ekran ostatnich
    private val recents by lazy { RecentsOverlay(this) }
    /** ostatnio używane aplikacje, najnowsza pierwsza (z naszych zdarzeń okien; tylko w pamięci, po restarcie pusta) */
    private val mru = ArrayList<String>()
    /** pakiet → chwila zamknięcia w ostatnich (zamykana aplikacja potrafi jeszcze zgłosić zmianę okna) */
    private val closedAt = HashMap<String, Long>()
    /** podglądy kart: zmniejszone zrzuty, tylko w pamięci */
    private val snapshots = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 12
    }
    private val bg = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** bieżąca aplikacja zamknięta w ostatnich, ale potem otwarto inną kartę – zamknij ją, gdy zejdzie w tło */
    private var pendingKill: String? = null
    /** który ekran Gravity (ustawienia / instrukcja) był ostatnio na wierzchu – karta Gravity go przywraca */
    private var lastOwnScreen = "pl.gravity.launcher.SettingsActivity"
    private var nextOwnScreen = false
    private var shownWantScreen = false
    private val repoListener: () -> Unit = { recents.clearInfo() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WindowManager::class.java)
        instance = this
        imePkgs = runCatching {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .enabledInputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
        fastTransitions(false) // po ewentualnym zabiciu procesu przywróć animacje
        // nazwy i ikony kart od nowa po aktualizacji aplikacji
        runCatching { repo.addListener(repoListener) }
        loadMru()
        refresh()
    }

    /** tylko TYPE_WINDOW_STATE_CHANGED: który pakiet jest na wierzchu (bez treści okien) */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString().orEmpty()
        // okno aplikacji uruchomionej z ostatnich już jest, ale zdarzenie przychodzi zanim się narysuje
        // (zwłaszcza zimny start) – daj mu ~10 klatek, inaczej spod nakładki prześwituje poprzednia aplikacja
        // pulpit (własny pakiet) liczy się tylko jako okno MainActivity – nie nasze nakładki
        val ownWanted = if (shownWantScreen) OwnScreens.isOwnScreen(cls) else cls.endsWith(".MainActivity")
        if (shownPkg != null && pkg == shownPkg && !shownSeen && (pkg != packageName || ownWanted)) {
            shownSeen = true
            handler.postDelayed({ fireShown() }, 140)
        }
        when {
            pkg == POCO -> {}
            pkg == packageName && cls.endsWith(".MainActivity") -> {
                genericCandidate = null
                launchedPkg = null
                if (!recentsSession()) lastApp = null
            }
            // ustawienia i instrukcja Gravity to zwykła „aplikacja” w ostatnich (wcześniej: „brak ostatnich aplikacji”)
            pkg == packageName && OwnScreens.isOwnScreen(cls) -> {
                lastOwnScreen = cls
                foreground(pkg)
            }
            pkg == packageName || pkg == "com.android.systemui" || pkg in imePkgs -> {}
            // ogólna klasa okna (FrameLayout itp.) to zwykle wyskakujące okienko albo nakładka innej aplikacji – nie zmienia
            // bieżącej aplikacji. Ale tak samo zgłasza się np. nowa Galeria HyperOS (bez nazwy ekranu, nawet bez „pełnego
            // ekranu”) – zapamiętaj ją jako kandydata; zostanie bieżącą, jeśli przy geście pulpitu Gravity już nie widać
            !cls.contains('.') || cls.startsWith("android.widget") || cls.startsWith("android.view") -> {
                if (pkg !in imePkgs && packageManager.getLaunchIntentForPackage(pkg) != null) {
                    // właśnie ją uruchomiliśmy z karty ostatnich – to na pewno ona, nie nakładka
                    if (pkg == expectedPkg) { expectedPkg = null; foreground(pkg) } else genericCandidate = pkg
                }
            }
            else -> {
                // klawiatura włączona już po starcie usługi nie może zostać „aplikacją”
                if (pkg !in mru) refreshImes()
                if (pkg in imePkgs) return
                if (packageManager.getLaunchIntentForPackage(pkg) != null) foreground(pkg)
            }
        }
    }

    /** ostatnia aplikacja zgłoszona tylko ogólnym oknem (np. Galeria HyperOS) – patrz [promoteCandidate] */
    private var genericCandidate: String? = null
    /** aplikacja uruchomiona przed chwilą z karty ostatnich */
    private var expectedPkg: String? = null
    /**
     * Aplikacja ostatnio uruchomiona przez Gravity (ikona, szuflada, karta ostatnich). Niektóre aplikacje
     * (np. Galeria HyperOS) w ogóle nie zgłaszają swojego okna – wtedy to jedyny pewny ślad, co jest na wierzchu.
     */
    private var launchedPkg: String? = null

    /** wołane przy każdym uruchomieniu aplikacji z Gravity */
    fun noteLaunch(pkg: String) {
        launchedPkg = pkg
    }

    /**
     * Pulpit Gravity zniknął, a żadna aplikacja nie zgłosiła się nazwą ekranu: na wierzchu jest ta, która
     * ostatnio zgłosiła się ogólnym oknem. Nakładki nad pulpitem / nad znaną aplikacją niczego nie zmieniają,
     * bo wtedy pulpit jest widoczny albo bieżąca aplikacja jest już znana.
     */
    private fun promoteCandidate() {
        val c = genericCandidate ?: launchedPkg ?: return
        if (lastApp == null && !MainActivity.homeVisible) {
            foreground(c)
        }
    }

    /** [pkg] jest teraz na wierzchu */
    private fun foreground(pkg: String) {
        if (pkg != genericCandidate) genericCandidate = null
        if (pkg != launchedPkg) launchedPkg = null
        // zamykana aplikacja potrafi jeszcze zgłosić zmianę okna – nie dopisuj jej z powrotem
        if (closedAt[pkg]?.let { SystemClock.uptimeMillis() - it < CLOSED_GUARD_MS } == true) return
        // otwarta inaczej niż z ikony (powiadomienie, link) – przy następnym starcie z ikony nie czyść jej stanu
        AppActions.closedApps.remove(pkg)
        // bieżąca aplikacja zamknięta w ostatnich, a potem wybrano inną kartę: teraz jest w tle, można ją zamknąć
        pendingKill?.let { if (it != pkg) { pendingKill = null; killLater(listOf(it), 0) } }
        lastApp = pkg
        touchMru(pkg)
        endRecents()
    }

    private fun refreshImes() {
        imePkgs = runCatching {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .enabledInputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(imePkgs)
    }

    /** zamknij ekrany Gravity (ustawienia, instrukcja) – nigdy pulpitu i nigdy procesu (to też pulpit i gesty) */
    private fun closeOwnScreens() {
        OwnScreens.finishAll()
        runCatching {
            for (task in getSystemService(android.app.ActivityManager::class.java).appTasks) {
                val base = runCatching { task.taskInfo?.baseActivity?.className }.getOrNull().orEmpty()
                if (OwnScreens.isOwnScreen(base)) task.finishAndRemoveTask()
            }
        }
    }

    /**
     * Wołane z pulpitu Gravity, gdy wraca na wierzch. Wyjście z ostatnich POCO (puste miejsce, wstecz)
     * zawsze idzie na pulpit – jeśli ostatnie otwarto z aplikacji, odeślij do niej.
     */
    fun onHomeShown(): Boolean {
        if (recents.showing && !recents.closingAnim) recents.closeNow()
        // przekierowanie tylko dla ekranu POCO i tylko przy 3 przyciskach (tam „wstecz” obsługuje POCO i idzie
        // na pulpit). Przy gestach „wstecz” robi pasek krawędzi (backToLastApp od razu), a pulpit po ostatnich
        // pojawia się też po usunięciu ostatniej karty – odesłanie uruchamiało wtedy z powrotem właśnie
        // zamkniętą aplikację (slajd / czarne mignięcie zimnego startu)
        val redirect = !Prefs(this).ownRecents && !edgeGestures() && recentsSession() && !clearAllPressed && backToLastApp()
        endRecents()
        if (!redirect) lastApp = null
        return redirect
    }

    /** paski gestów (wstecz z krawędzi) są na ekranie */
    private fun edgeGestures() = strips.any { it is EdgeStrip }

    private fun recentsSession() = recentsOnTop && SystemClock.uptimeMillis() - recentsAt < 120_000

    /** pulpit wraca z ekranu ostatnich (np. po usunięciu ostatniej karty), a nie z aplikacji */
    fun inRecents() = recentsSession()

    private val restoreTransitions = Runnable { fastTransitions(false) }

    /**
     * Na czas ostatnich aplikacji wyłącz systemowe animacje przejść okien: ekran ostatnich nie wjeżdża
     * z boku, a po wybraniu aplikacji jest się w niej od razu, bez kart w tle. Potem przywróć oryginał.
     */
    private fun fastTransitions(on: Boolean) {
        val p = Prefs(this)
        try {
            if (on) {
                handler.removeCallbacks(restoreTransitions)
                val cur = Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
                if (cur == 0f) return
                if (p.savedTransitionScale < 0f) p.savedTransitionScale = cur
                Settings.Global.putFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
            } else {
                val saved = p.savedTransitionScale
                if (saved < 0f) return
                Settings.Global.putFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, saved)
                p.savedTransitionScale = -1f
            }
        } catch (t: SecurityException) {
            Log.w(TAG, "brak WRITE_SECURE_SETTINGS – animacje przejść bez zmian")
        }
    }

    /** palec jedzie od dołu w górę: zawczasu wyłącz animacje, żeby system zdążył to przyjąć przed otwarciem ostatnich */
    internal fun prepareRecents() {
        promoteCandidate()
        val p = Prefs(this)
        // ikony i nazwy kart wczytaj już teraz, zanim palec się zatrzyma
        if (p.ownRecents) recents.preload(recentList(lastApp))
        // bez systemowych przejść okien: MIUI inaczej pokazuje „ducha” aplikacji przy wyjściu na pulpit
        if (p.instantRecents) fastTransitions(true)
    }

    /** gest od dołu skończył się bez ostatnich aplikacji */
    internal fun cancelPrepare() {
        if (!recentsOnTop) {
            handler.removeCallbacks(restoreTransitions)
            handler.postDelayed(restoreTransitions, 450)
        }
    }

    private fun endRecents() {
        if (recentsOnTop) {
            handler.removeCallbacks(restoreTransitions)
            handler.postDelayed(restoreTransitions, 450)
        }
        recentsOnTop = false
        clearGuard?.let { g ->
            strips.remove(g)
            runCatching { wm.removeView(g) }
        }
        clearGuard = null
    }

    /** niewidoczne pole nad przyciskiem X w ostatnich: zapamiętaj dotknięcie i przepuść je dalej */
    private fun addClearGuard() {
        if (clearGuard != null) return
        val g = object : View(this) {
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    clearAllPressed = true
                    passTap(e.rawX, e.rawY)
                }
                return true
            }
        }
        val s = (64 * d).toInt()
        val lp = overlayLp(s, s, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, true).apply { y = (41 * d).toInt() }
        if (runCatching { wm.addView(g, lp) }.isSuccess) {
            clearGuard = g
            strips += g
        }
    }

    /** „wstecz” w ostatnich aplikacjach: wróć do aplikacji, z której przyszliśmy (jak w POCO) */
    private fun backToLastApp(): Boolean {
        if (!recentsSession()) return false
        val pkg = lastApp ?: return false
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        i.setPackage(null)
        i.putExtra(AppActions.XSPACE_SELECTED, true)   // bez okna wyboru aplikacji dual (MIUI)
        return try {
            startActivity(i, ActivityOptions.makeCustomAnimation(this, R.anim.app_return_enter, R.anim.recents_exit).toBundle())
            endRecents()
            Log.d(TAG, "wstecz z ostatnich -> $pkg")
            true
        } catch (t: Throwable) {
            false
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        if (instance === this) instance = null
        runCatching { repo.removeListener(repoListener) }
        fastTransitions(false)
        removeStrips()
        if (weChangedFsg) setFsg(false)
    }

    private fun gravityIsHome(): Boolean {
        val r = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        return r?.activityInfo?.packageName == packageName
    }

    /** dopasuj paski i przyciski do tego, kto jest ekranem głównym */
    fun refresh() {
        if (gravityIsHome() && Prefs(this).gestureNav) {
            if (strips.isEmpty()) addStrips()
            // przyciski chowamy tylko wtedy, gdy paski gestów naprawdę są na ekranie
            if (strips.isNotEmpty()) setFsg(true)
        } else {
            removeStrips()
            if (weChangedFsg) setFsg(false)
        }
    }

    private fun setFsg(on: Boolean) {
        try {
            val cur = Settings.Global.getInt(contentResolver, FSG, 0) == 1
            if (cur == on) {
                // Gravity jest ekranem głównym (refresh), więc przy obcym launcherze 1 to wymóg naszych gestów
                if (on) Prefs(this).fsgOwned = true
                return
            }
            Settings.Global.putInt(contentResolver, FSG, if (on) 1 else 0)
            Prefs(this).fsgOwned = on
            Log.i(TAG, "force_fsg_nav_bar=${if (on) 1 else 0}")
        } catch (t: SecurityException) {
            Log.w(TAG, "brak WRITE_SECURE_SETTINGS – nie mogę schować przycisków")
        }
    }

    // ------------------------------------------------------------------ paski

    private fun overlayLp(w: Int, h: Int, gravity: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        this.gravity = gravity
        Compat.fullscreenOverlay(this)
    }

    private fun addStrips() {
        val sh = resources.displayMetrics.heightPixels
        // szerzej niż system: HyperOS tłumi dotyk tuż przy krawędzi (ochrona przed przypadkowym dotykiem)
        val edgeW = (26 * d).toInt()
        val edgeH = (sh * 0.80f).toInt()
        val bottomH = (26 * d).toInt()
        val left = EdgeStrip(this, fromLeft = true)
        val right = EdgeStrip(this, fromLeft = false)
        val bottom = BottomStrip(this)
        val added = ArrayList<View>()
        runCatching {
            wm.addView(left, overlayLp(edgeW, edgeH, Gravity.START or Gravity.CENTER_VERTICAL, true).apply { y = (sh * 0.04f).toInt() })
            added += left
            wm.addView(right, overlayLp(edgeW, edgeH, Gravity.END or Gravity.CENTER_VERTICAL, true).apply { y = (sh * 0.04f).toInt() })
            added += right
            wm.addView(bottom, overlayLp(WindowManager.LayoutParams.MATCH_PARENT, bottomH, Gravity.BOTTOM, true))
            added += bottom
            strips += left; strips += right; strips += bottom
            val a = BackArrowView(this)
            val lp = overlayLp((72 * d).toInt(), (240 * d).toInt(), Gravity.TOP or Gravity.START, false)
            a.visibility = View.GONE
            wm.addView(a, lp)
            arrow = a
            arrowLp = lp
            Log.i(TAG, "paski gestów dodane (krawędź ${edgeW}px, dół ${bottomH}px)")
        }.onFailure {
            Log.w(TAG, "nie można dodać pasków", it)
            // nie zostawiaj połowy pasków: usuń dodane, przyciski zostają widoczne
            for (v in added) runCatching { wm.removeView(v) }
            strips.clear()
        }
    }

    private fun removeStrips() {
        for (v in strips) runCatching { wm.removeView(v) }
        strips.clear()
        // pole nad X ostatnich POCO też było w strips – bez tego addClearGuard myślał, że jeszcze jest
        clearGuard = null
        arrow?.let { runCatching { wm.removeView(it) } }
        arrow = null
    }

    // ------------------------------------------------------------------ akcje

    internal fun showArrow(fromLeft: Boolean, rawY: Float, progress: Float) {
        val a = arrow ?: return
        val lp = arrowLp ?: return
        lp.gravity = Gravity.TOP or (if (fromLeft) Gravity.START else Gravity.END)
        lp.y = (rawY - lp.height / 2f).toInt()
        a.fromLeft = fromLeft
        a.progress = progress
        if (a.visibility != View.VISIBLE) a.visibility = View.VISIBLE
        runCatching { wm.updateViewLayout(a, lp) }
        a.invalidate()
    }

    /** dotknięcie, które nie było gestem: wyłącz na chwilę paski i powtórz je pod spodem */
    internal fun passTap(x: Float, y: Float) {
        setStripsTouchable(false)
        val path = Path().apply { moveTo(x, y) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 45))
            .build()
        val restore = Runnable { setStripsTouchable(true) }
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                handler.postDelayed(restore, 40)
            }
            override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                handler.postDelayed(restore, 40)
            }
        }, null)
        if (!ok) setStripsTouchable(true)
        handler.postDelayed(restore, 600) // zabezpieczenie
    }

    private fun setStripsTouchable(on: Boolean) {
        for (s in strips) runCatching {
            val lp = s.layoutParams as WindowManager.LayoutParams
            val f = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (f != lp.flags) {
                lp.flags = f
                wm.updateViewLayout(s, lp)
            }
        }
    }

    internal fun hideArrow() {
        arrow?.visibility = View.GONE
    }

    internal fun act(action: Int, v: View) {
        promoteCandidate()
        if (!gravityIsHome()) {
            refresh()
            return
        }
        Haptics.gesture(this)
        if (recents.tracking) {
            // podgląd już jedzie za palcem – dokończ go płynnie
            if (action == GLOBAL_ACTION_RECENTS) {
                recents.trackToRecents()
                restackStrips()
            } else {
                goHome()
                recents.trackToHome()
            }
            return
        }
        if (action == GLOBAL_ACTION_HOME && trackCapturing && Prefs(this).ownRecents) {
            // bardzo szybki gest: zrzut jeszcze nie przyszedł – poczekaj na niego chwilę i zrób animację z nim
            homeWaiting = true
            handler.postDelayed(homeWaitTimeout, 90)
            return
        }
        if (recents.showing) {
            // gesty przy otwartym ekranie ostatnich Gravity
            when (action) {
                GLOBAL_ACTION_HOME -> recents.close(goHome = true)
                else -> recents.close()
            }
            return
        }
        if (action == GLOBAL_ACTION_RECENTS && Prefs(this).ownRecents) {
            openOwnRecents()
            return
        }
        if (action == GLOBAL_ACTION_HOME && lastApp != null && Prefs(this).ownRecents) {
            // podgląd aplikacji do karty, potem pulpit (max ~120 ms czekania)
            val app = lastApp
            val b = trackBmp
            trackBmp = null
            if (b != null && app != null && recents.trackBegin(recentList(app), app, b)) {
                recents.trackUpdate(trackUp, trackDx)
                goHome()
                recents.trackToHome()
            } else {
                capture(app, 120) { goHome() }
            }
            return
        }
        if (action == GLOBAL_ACTION_BACK && backToLastApp()) return
        if (action == GLOBAL_ACTION_HOME) endRecents()
        if (action == GLOBAL_ACTION_RECENTS) {
            openRecents(v)
            return
        }
        val ok = performGlobalAction(action)
        Log.d(TAG, "akcja $action -> $ok")
    }

    private var lastRecents = 0L

    /**
     * Ostatnie aplikacje launchera POCO. Zamiast systemowej animacji (wjazd z boku) karty wjeżdżają od dołu
     * (własna animacja), a ciemna „kurtyna” wznosi się razem z nimi.
     */
    private fun openRecents(from: View?) {
        val now = SystemClock.uptimeMillis()
        if (now - lastRecents < 600) return
        lastRecents = now
        // ekran ostatnich POCO nie zgłasza zdarzenia okna – zapamiętaj sami, że jest otwarty
        recentsOnTop = true
        recentsAt = now
        clearAllPressed = false
        if (Prefs(this).instantRecents) {
            fastTransitions(true)
            // zabezpieczenie: gdyby nic nie zakończyło sesji ostatnich
            handler.postDelayed(restoreTransitions, 120_000)
        }
        addClearGuard()
        val curtain = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0x8C000000.toInt(), 0x00000000),
            )
        }
        val lp = overlayLp(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, Gravity.TOP, false)
        val added = runCatching { wm.addView(curtain, lp) }.isSuccess
        val h = resources.displayMetrics.heightPixels.toFloat()
        // od razu uruchom ostatnie (kurtyna jedzie równolegle, nic nie czeka na animację)
        run {
            val ok = try {
                // ekran ostatnich wyrasta z paska gestów na dole – tak jak launcher otwiera aplikację z ikony.
                // HyperOS pomija dla obcej aktywności i flagę „bez animacji”, i własną animację (wjazd od prawej),
                // ale powiększenie z prostokąta (jak przy otwieraniu aplikacji) respektuje
                val opts = if (from != null && from.width > 0 && from.height > 0) {
                    ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.width, from.height)
                } else {
                    ActivityOptions.makeCustomAnimation(this, R.anim.recents_enter, R.anim.recents_exit)
                }
                startActivity(Intent().setComponent(RECENTS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts.toBundle())
                true
            } catch (e: Throwable) {
                Log.w(TAG, "RecentsActivity niedostępne: ${e.javaClass.simpleName}")
                false
            }
            if (!ok) performGlobalAction(GLOBAL_ACTION_RECENTS)
        }
        if (!added) return
        // lekki cień przesuwa się od dołu i od razu znika – ekran ostatnich jest już pod nim (bez czarnej pauzy)
        curtain.translationY = h * 0.5f
        curtain.animate().translationY(0f).setDuration(130)
            .setInterpolator(DecelerateInterpolator(1.8f)).withEndAction {
                curtain.animate().alpha(0f).setDuration(120)
                    .withEndAction { runCatching { wm.removeView(curtain) } }.start()
            }.start()
    }

    /** pasek przy lewej/prawej krawędzi: przeciągnij do środka = wstecz */
    private class EdgeStrip(private val svc: GestureService, private val fromLeft: Boolean) : View(svc) {
        private var downX = 0f
        private var armed = false
        private var tracker: VelocityTracker? = null
        private val dens = resources.displayMetrics.density
        private val trigger = 32f * dens

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
            vt.addMovement(e)
            val dx = (e.rawX - downX) * (if (fromLeft) 1f else -1f)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    armed = false
                    Log.d(TAG, "krawędź ${if (fromLeft) "L" else "P"}: dotyk x=${e.rawX.toInt()} y=${e.rawY.toInt()}")
                }
                MotionEvent.ACTION_MOVE -> {
                    val p = (dx / trigger).coerceIn(0f, 1.3f)
                    if (p >= 1f && !armed) {
                        armed = true
                        Haptics.gesture(context, 0.6f)
                    } else if (p < 0.85f) armed = false
                    svc.showArrow(fromLeft, e.rawY, p)
                }
                MotionEvent.ACTION_UP -> {
                    svc.hideArrow()
                    vt.computeCurrentVelocity(1000)
                    val vx = vt.xVelocity * (if (fromLeft) 1f else -1f)
                    val fling = dx > 14 * dens && vx > 500 * dens
                    Log.d(TAG, "krawędź: puszczone dx=${(dx / dens).toInt()}dp vx=${(vx / dens).toInt()}dp/s")
                    if (dx >= trigger || fling) svc.act(GLOBAL_ACTION_BACK, this)
                    else if (abs(dx) < 10 * dens && e.eventTime - e.downTime < 350) svc.passTap(e.rawX, e.rawY)
                    tracker?.recycle(); tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    svc.hideArrow()
                    tracker?.recycle(); tracker = null
                }
            }
            return true
        }
    }

    /** pasek na dole: szybko w górę = home, w górę i przytrzymaj = ostatnie aplikacje (od razu, z palcem na ekranie) */
    private class BottomStrip(private val svc: GestureService) : View(svc) {
        private var downX = 0f
        private var downY = 0f
        private var lastY = 0f
        private var fired = false
        private var prepared = false
        /** najwyżej, gdzie był palec w tym geście */
        private var maxUp = 0f
        /** ostatnie otwarte w trakcie gestu, ale palec wrócił w dół – anulowane (powrót do aplikacji) */
        private var cancelled = false
        private var tracker: VelocityTracker? = null
        private val dens = resources.displayMetrics.density
        /** palec przytrzymany wysoko: ostatnie „uzbrojone” – zatwierdzą się dopiero po puszczeniu (karta dalej pływa) */
        private var armed = false
        private val hold = Runnable { arm() }

        /** bieżąca wysokość palca nad dołem */
        private var curUp = 0f

        private fun arm() {
            if (fired || armed) return
            // palec zjechał w dół od najwyższego punktu (podgląd „anulowany”) – nie uzbrajaj ponownie
            if (curUp < maxUp - 90 * dens) return
            if (svc.previewFloating()) {
                armed = true
                Haptics.tick(context)
            } else {
                // bez pływającego podglądu (np. brak zrzutu) – jak dawniej, od razu
                fired = true
                svc.act(GLOBAL_ACTION_RECENTS, this)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
            vt.addMovement(e)
            val up = downY - e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; lastY = e.rawY; downX = e.rawX
                    fired = false
                    prepared = false
                    maxUp = 0f
                    curUp = 0f
                    cancelled = false
                    armed = false
                    svc.trackStart()
                }
                MotionEvent.ACTION_MOVE -> {
                    curUp = up
                    if (up > maxUp) maxUp = up
                    // podgląd: ostatnie „zaskoczyły”, ale palec wraca w dół – zwiń je i wróć do aplikacji
                    if (fired && !cancelled && (up < 28 * dens || up < maxUp - 90 * dens)) {
                        cancelled = true
                        svc.cancelRecentsGesture()
                    }
                    if (cancelled) return true
                    if (!fired) svc.trackMove(up, e.rawX - downX)
                    if (up > 12 * dens && !prepared) {
                        prepared = true
                        svc.prepareRecents()
                    }
                    // palec zwalnia wysoko nad dołem -> ostatnie aplikacje od razu, bez czekania na zatrzymanie
                    if (!fired && !armed && up > 72 * dens && e.eventTime - e.downTime > 90) {
                        vt.computeCurrentVelocity(1000)
                        if (abs(vt.yVelocity) < 160 * dens) {
                            removeCallbacks(hold)
                            arm()
                        }
                    }
                    // uzbrojone, ale palec wrócił nisko – rozbrój (puszczenie = zostajesz w aplikacji)
                    if (armed && (up < 28 * dens || up < maxUp - 90 * dens)) armed = false
                    if (abs(e.rawY - lastY) > 5 * dens) {
                        lastY = e.rawY
                        removeCallbacks(hold)
                        if (up > 56 * dens && !fired) postDelayed(hold, 70)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(hold)
                    vt.computeCurrentVelocity(1000)
                    val vy = -vt.yVelocity
                    Log.d(TAG, "dół: puszczone up=${(up / dens).toInt()}dp vy=${(vy / dens).toInt()}dp/s fired=$fired")
                    if (cancelled) {
                        // już anulowane w trakcie – nic więcej
                    } else if (armed && up > 56 * dens && up > maxUp - 90 * dens) {
                        // puszczone po przytrzymaniu: szybki rzut w górę = pulpit, inaczej ostatnie
                        svc.act(if (vy > 1400 * dens) GLOBAL_ACTION_HOME else GLOBAL_ACTION_RECENTS, this)
                    } else if (!fired && up > 36 * dens && up > maxUp - 90 * dens) {
                        val recents = vy < 220 * dens && up > 90 * dens
                        svc.act(if (recents) GLOBAL_ACTION_RECENTS else GLOBAL_ACTION_HOME, this)
                    } else if (!fired && abs(up) < 10 * dens && e.eventTime - e.downTime < 350) {
                        // zwykłe dotknięcie (np. przycisk nawigacji, dolne menu aplikacji) – przepuść dalej
                        svc.passTap(e.rawX, e.rawY)
                    }
                    if (prepared) svc.cancelPrepare()
                    svc.trackEnd()
                    tracker?.recycle(); tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    svc.trackEnd()
                    if (prepared) svc.cancelPrepare()
                    tracker?.recycle(); tracker = null
                }
            }
            return true
        }
    }

    /** półprzezroczysty „bąbel” ze strzałką, jak przy geście wstecz w HyperOS */
    private class BackArrowView(ctx: Context) : View(ctx) {
        var fromLeft = true
        var progress = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC1C1C1E.toInt() }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val p = min(progress, 1.3f)
            if (p <= 0.02f) return
            val dd = resources.displayMetrics.density
            val h = height.toFloat()
            val bulge = 34f * dd * min(p, 1f)
            canvas.save()
            if (!fromLeft) canvas.scale(-1f, 1f, width / 2f, h / 2f)
            path.reset()
            path.moveTo(0f, 0f)
            path.cubicTo(0f, h * 0.32f, bulge, h * 0.34f, bulge, h / 2f)
            path.cubicTo(bulge, h * 0.66f, 0f, h * 0.68f, 0f, h)
            path.close()
            fill.alpha = (200 * min(p, 1f)).toInt()
            canvas.drawPath(path, fill)
            stroke.strokeWidth = 2.4f * dd
            stroke.alpha = if (p >= 1f) 255 else (160 * p).toInt()
            val cx = bulge * 0.55f
            val s = 6f * dd
            canvas.drawLine(cx + s * 0.5f, h / 2f - s, cx - s * 0.5f, h / 2f, stroke)
            canvas.drawLine(cx - s * 0.5f, h / 2f, cx + s * 0.5f, h / 2f + s, stroke)
            canvas.restore()
        }
    }

    // ------------------------------------------------------------------ własne ostatnie aplikacje

    private fun validRecent(pkg: String) =
        pkg != POCO && pkg != "com.android.systemui" && pkg !in imePkgs &&
            packageManager.getLaunchIntentForPackage(pkg) != null

    private fun touchMru(pkg: String) {
        if (mru.firstOrNull() == pkg) return
        mru.remove(pkg)
        mru.add(0, pkg)
        while (mru.size > MRU_MAX) mru.removeAt(mru.size - 1)
    }

    /**
     * Lista ostatnio używanych jest tylko w pamięci (jak obiecuje opis usługi) i po restarcie usługi
     * (aktualizacja, ubicie przez system) zaczyna się od zera. Wcześniej dokładaliśmy aplikacje ze statystyk
     * użycia – ale do nich nie ma podglądów, więc ostatnie pokazywały „losowe” karty bez podglądów.
     */
    private fun loadMru() {
        mru.clear()
        // starsze wersje zapisywały listę na stałe – usuń ją
        if (Prefs(this).recentsMru.isNotEmpty()) Prefs(this).recentsMru = ""
    }

    /** zablokuj ekran (podwójne dotknięcie pulpitu) */
    fun lockScreen() = Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    override fun snapshot(pkg: String): Bitmap? = snapshots[pkg]

    /**
     * Zrzut ekranu bieżącej aplikacji na podgląd jej karty (zmniejszony, tylko w pamięci).
     * [done] dostaje pełny zrzut (do animacji otwarcia) albo null; wołane najpóźniej po [timeoutMs].
     */
    private fun capture(pkg: String?, timeoutMs: Long, done: (Bitmap?) -> Unit) {
        // zrzuty ekranu z usługi są od Androida 11 – starsze: karty z ikonami zamiast podglądów
        if (pkg == null || Build.VERSION.SDK_INT < 30) { done(null); return }
        var called = false
        val finish = { b: Bitmap? -> if (!called) { called = true; done(b) } }
        val t0 = SystemClock.uptimeMillis()
        handler.postDelayed({ finish(null) }, timeoutMs)
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    // bitmapa trzyma własne odwołanie do bufora – nasz uchwyt zamykamy od razu (inaczej wyciek ~10 MB na gest)
                    runCatching { result.hardwareBuffer.close() }
                    finish(hw)
                    if (hw != null) bg.execute {
                        runCatching {
                            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                            val w = 420
                            val small = Bitmap.createScaledBitmap(soft, w, (soft.height.toLong() * w / soft.width).toInt(), true)
                            soft.recycle()
                            handler.post {
                                // aplikację w międzyczasie zamknięto – nie przywracaj jej starego podglądu
                                if ((closedAt[pkg] ?: -1L) < t0) snapshots[pkg] = small
                            }
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    finish(null)
                }
            })
        } catch (t: Throwable) {
            finish(null)
        }
    }

    private fun recentList(from: String?) = (listOfNotNull(from) + mru).distinct().filter { validRecent(it) }.take(20)

    private fun openOwnRecents() {
        val from = lastApp
        val t0 = SystemClock.uptimeMillis()
        capture(from, 90) { hero ->
            if (recents.showing) return@capture
            val t1 = SystemClock.uptimeMillis()
            recents.show(recentList(from), from, hero)
            Log.d(TAG, "ostatnie: zrzut ${t1 - t0} ms, okno ${SystemClock.uptimeMillis() - t1} ms, podgląd=${hero != null}")
            restackStrips()
        }
    }

    /** paski gestów muszą być nad ekranem ostatnich (wstecz / home dalej działają) */
    private fun restackStrips() {
        for (s in strips.toList()) runCatching {
            val slp = s.layoutParams as WindowManager.LayoutParams
            wm.removeView(s)
            wm.addView(s, slp)
        }
    }

    // ---- podgląd aplikacji jadący za palcem (jak okno aplikacji w gestach HyperOS)
    private var trackDown = false
    private var trackBmp: Bitmap? = null
    private var trackApp: String? = null
    private var trackUp = 0f
    private var trackDx = 0f

    /** palec dotknął dolnej krawędzi: zrzut aplikacji od razu, zanim palec ruszy */
    private var trackCapturing = false
    private var homeWaiting = false
    private val homeWaitTimeout = Runnable {
        if (homeWaiting) {
            homeWaiting = false
            goHome()
        }
    }

    /**
     * Pulpit Gravity bez systemowej animacji „aplikacja odjeżdża” (to przez nią migała aplikacja):
     * pulpit staje od razu pod nakładką z podglądem, która go odsłania.
     */
    private fun goHome() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val ok = runCatching {
            startActivity(i, android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
        }.isSuccess
        if (!ok) performGlobalAction(GLOBAL_ACTION_HOME)
    }

    internal fun trackStart() {
        promoteCandidate()
        trackDown = true
        homeWaiting = false
        trackBmp = null
        trackUp = 0f; trackDx = 0f
        val app = lastApp
        trackApp = app
        if (app == null || recents.showing || !Prefs(this).ownRecents) return
        trackCapturing = true
        capture(app, 150) { hero ->
            trackCapturing = false
            if (homeWaiting) {
                homeWaiting = false
                handler.removeCallbacks(homeWaitTimeout)
                if (hero != null && !recents.showing && recents.trackBegin(recentList(app), app, hero)) {
                    recents.trackUpdate(trackUp, trackDx)
                    goHome()
                    recents.trackToHome()
                } else goHome()
                return@capture
            }
            if (hero == null || !trackDown || trackApp != app) return@capture
            trackBmp = hero
            trackMove(trackUp, trackDx)
        }
    }

    internal fun trackMove(up: Float, dx: Float) {
        trackUp = up; trackDx = dx
        if (recents.tracking) {
            recents.trackUpdate(up, dx)
            return
        }
        val b = trackBmp ?: return
        val app = trackApp ?: return
        if (!trackDown || recents.showing || up < 16 * d) return
        trackBmp = null
        if (recents.trackBegin(recentList(app), app, b)) recents.trackUpdate(up, dx)
    }

    /** podgląd aplikacji pływa za palcem (decyzja dopiero po puszczeniu) */
    internal fun previewFloating() = recents.tracking

    /** gest od dołu: ostatnie już otwarte, ale palec wrócił w dół – zamknij je, bieżąca aplikacja wraca */
    internal fun cancelRecentsGesture() {
        Haptics.tick(this)
        if (recents.tracking) recents.trackCancel()
        else if (recents.showing) recents.close()
    }

    internal fun trackEnd() {
        trackDown = false
        trackBmp = null
        if (recents.tracking) recents.trackCancel()
    }

    override fun launchPkg(pkg: String) {
        if (pkg == packageName) {
            // karta Gravity: przywróć otwarty ekran ustawień / instrukcji (osobny task, nie pulpit)
            nextOwnScreen = true
            runCatching {
                startActivity(Intent().setClassName(this, lastOwnScreen)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }
            return
        }
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return
        expectedPkg = pkg
        launchedPkg = pkg
        i.setPackage(null)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        i.putExtra(AppActions.XSPACE_SELECTED, true)
        runCatching { startActivity(i) }
    }

    private var shownPkg: String? = null
    private var shownSeen = false
    private var shownCb: (() -> Unit)? = null
    private val shownTimeout = Runnable { fireShown() }

    override fun awaitShown(pkg: String, cb: () -> Unit) {
        // czekamy na pulpit, chyba że właśnie przywracamy ekran ustawień Gravity
        shownWantScreen = pkg == packageName && nextOwnScreen
        nextOwnScreen = false
        shownPkg = pkg
        shownSeen = false
        shownCb = cb
        handler.removeCallbacks(shownTimeout)
        handler.postDelayed(shownTimeout, 1200)
    }

    private fun fireShown() {
        handler.removeCallbacks(shownTimeout)
        val c = shownCb
        shownCb = null
        shownPkg = null
        c?.invoke()
    }

    override fun onDismissed(pkg: String) {
        recents.forget(pkg)
        AppActions.closedApps += pkg
        closedAt[pkg] = SystemClock.uptimeMillis()
        mru.remove(pkg)
        snapshots.remove(pkg)
        if (pkg == packageName) closeOwnScreens()
        // zamknij aplikację w tle (działa tylko, gdy nie jest na pierwszym planie); bieżącą – gdy zejdzie w tło
        if (pkg != lastApp) killLater(listOf(pkg), 0) else pendingKill = pkg
    }

    override fun onClearAll(pkgs: List<String>) {
        // „wyczyść wszystko” czyści całą listę, także pozycje, których nie było widać na ekranie
        val all = (pkgs + mru).distinct()
        mru.clear()
        snapshots.clear()
        AppActions.closedApps += all
        val now = SystemClock.uptimeMillis()
        closedAt.clear()
        for (p in all) closedAt[p] = now
        if (lastApp in all) lastApp = null
        if (packageName in all) closeOwnScreens()
        killLater(all, 600)
    }

    private fun killLater(pkgs: List<String>, delay: Long) {
        // Android zamyka tylko procesy już w tle – druga próba, gdy aplikacja przestanie być „poprzednią”
        for (dl in longArrayOf(delay, delay + 5000)) handler.postDelayed({
            val am = getSystemService(android.app.ActivityManager::class.java)
            // nigdy własnego procesu: w nim działa pulpit i gesty
            for (p in pkgs) if (p != lastApp && p != packageName) runCatching { am.killBackgroundProcesses(p) }
        }, dl)
    }

    override fun onClosed(goHome: Boolean) {
        if (goHome) {
            val dismissedFrom = lastApp?.takeIf { it !in mru }
            lastApp = null
            pendingKill = null
            goHome()
            if (dismissedFrom != null) killLater(listOf(dismissedFrom), 700)
        }
    }
    companion object {
        /** tyle kart pokazują ostatnie – lista w pamięci nie trzyma więcej (inaczej „wyczyść” zostawiało resztę) */
        private const val MRU_MAX = 20
        /** tyle ms po zamknięciu karty zdarzenia okna tej aplikacji nie dopisują jej z powrotem */
        private const val CLOSED_GUARD_MS = 1500L
        private const val TAG = "GravityGestures"
        private const val FSG = "force_fsg_nav_bar"
        private const val POCO = "com.mi.android.globallauncher"
        private val RECENTS = ComponentName(POCO, "com.miui.home.recents.RecentsActivity")

        @Volatile
        var instance: GestureService? = null
            private set

        fun isOn(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.startsWith(ctx.packageName + "/") }
        }

        /**
         * Czy telefon potrzebuje gestów Gravity: Xiaomi/POCO/Redmi (MIUI, HyperOS) wymuszają 3 przyciski
         * przy launcherze innym niż własny. Na pozostałych telefonach systemowe gesty działają z każdym launcherem,
         * więc usługa ułatwień dostępu jest zbędna.
         */
        fun needsOwnGestures(ctx: Context): Boolean {
            val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
            if (listOf("xiaomi", "redmi", "poco").any { it in m }) return true
            return Settings.Global.getString(ctx.contentResolver, "force_fsg_nav_bar") != null
        }

        fun canHideButtons(ctx: Context) =
            ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

        /**
         * Bezpiecznik: przyciski są schowane tylko wtedy, gdy usługa gestów naprawdę działa.
         * Gdy proces Gravity zginął (np. ubity przez system, a MIUI nie pozwolił usłudze wstać),
         * przywróć 3 przyciski i animacje okien, żeby nigdy nie zostać bez nawigacji.
         */
        private val safetyHandler = Handler(Looper.getMainLooper())
        /** czekający na wynik bezpiecznika (np. SafetyJob → jobFinished) – nowe wywołanie ich nie gubi */
        private val safetyDone = ArrayList<() -> Unit>()

        /**
         * Czy force_fsg_nav_bar=1 jest „nasze”: flaga zapisana przy chowaniu albo Gravity jest ekranem
         * głównym z włączonymi gestami (wtedy MIUI i tak nie daje własnych gestów, więc 1 ustawiła Gravity).
         */
        fun ownsFsg(ctx: Context): Boolean {
            if (Prefs(ctx).fsgOwned) return true
            if (!Prefs(ctx).gestureNav) return false
            val r = ctx.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
            )
            return r?.activityInfo?.packageName == ctx.packageName
        }

        fun safetyCheck(ctx: Context, done: (() -> Unit)? = null) {
            if (instance != null) { done?.invoke(); return }
            val app = ctx.applicationContext
            // przyciski przywracamy dopiero, gdy usługa nie podpięła się w ciągu 2,5 s – inaczej przy zwykłym
            // restarcie procesu (np. aktualizacja) bezpiecznik nadpisywał świeże ustawienie usługi
            safetyHandler.removeCallbacksAndMessages(null)
            if (done != null) safetyDone += done
            safetyHandler.postDelayed({
                // cofamy tylko ustawienie, które zrobiła Gravity – własnych gestów MIUI użytkownika nie ruszamy
                if (instance == null) runCatching {
                    if (ownsFsg(app) && Settings.Global.getInt(app.contentResolver, FSG, 0) == 1) {
                        Settings.Global.putInt(app.contentResolver, FSG, 0)
                        Prefs(app).fsgOwned = false
                        Log.w(TAG, "bezpiecznik: usługa gestów nie działa – przywracam przyciski")
                    }
                }
                val waiting = safetyDone.toList()
                safetyDone.clear()
                for (cb in waiting) cb()
            }, 2500)
            val cr = ctx.contentResolver
            try {
                val p = Prefs(ctx)
                val saved = p.savedTransitionScale
                if (saved >= 0f) {
                    Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, saved)
                    p.savedTransitionScale = -1f
                }
                // wartości, której Gravity nie zapisała (np. animacje wyłączone przez użytkownika), nie ruszamy
            } catch (_: SecurityException) {
            }
        }

        /**
         * Usługa jest włączona w ustawieniach, ale system jej nie uruchomił (np. MIUI zablokował restart):
         * przełącz ją off/on, żeby system podpiął ją od nowa. Inne usługi ułatwień dostępu zostają.
         */
        private var lastRebind = 0L

        fun rebindIfDead(ctx: Context, enableIfMissing: Boolean = false) {
            if (instance != null || !Prefs(ctx).gestureNav || !canHideButtons(ctx)) return
            // system potrzebuje chwili na podpięcie – drugie przełączenie od razu by je zerwało
            val now = SystemClock.uptimeMillis()
            if (now - lastRebind < 10_000) return
            lastRebind = now
            val cr = ctx.contentResolver
            val meCn = ComponentName(ctx, GestureService::class.java)
            val me = meCn.flattenToString()
            val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val items = list.split(':').filter { it.isNotBlank() }
            // system zapisuje też krótką formę (pakiet/.Klasa) – porównujemy komponenty, nie napisy
            fun isMe(s: String) = ComponentName.unflattenFromString(s) == meCn
            // brak na liście (np. po wymuszonym zatrzymaniu) – włączamy tylko na wyraźne żądanie (kafelek)
            if (items.none { isMe(it) } && !enableIfMissing) return
            try {
                val others = items.filterNot { isMe(it) }
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + me).joinToString(":"))
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.w(TAG, "usługa gestów była martwa – podpinam ponownie")
            } catch (_: SecurityException) {
            }
        }
    }
}
