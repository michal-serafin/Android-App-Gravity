package pl.gravity.launcher

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Własny ekran ostatnich aplikacji Gravity w stylu POCO / HyperOS:
 * dwie kolumny kart (ikona + nazwa nad podglądem), przewijanie w pionie, X na dole.
 *  - dotknięcie karty: karta rośnie do pełnego ekranu i otwiera aplikację,
 *  - przesunięcie karty w bok: zamyka ją, pozostałe płynnie się przestawiają,
 *  - dotknięcie pustego miejsca / wstecz: zamyka ekran i wraca tam, skąd przyszliśmy
 *    (aplikacja leży pod spodem – nic nie trzeba ponownie uruchamiać),
 *  - X: zamyka wszystkie i idzie na pulpit.
 * Okno to nakładka usługi gestów (TYPE_ACCESSIBILITY_OVERLAY).
 */
class RecentsOverlay(private val svc: GestureService) {

    interface Host {
        fun snapshot(pkg: String): Bitmap?
        fun launchPkg(pkg: String)
        /** [cb] gdy okno aplikacji [pkg] już jest na ekranie (albo po limicie czasu) */
        fun awaitShown(pkg: String, cb: () -> Unit)
        fun onDismissed(pkg: String)
        fun onClearAll(pkgs: List<String>)
        /** ekran zamknięty; goHome = trzeba jeszcze przejść na pulpit (np. zamknięto bieżącą aplikację) */
        fun onClosed(goHome: Boolean)
    }

    private val host: Host = svc
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val d = svc.resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val ease = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
    private val slop = ViewConfiguration.get(svc).scaledTouchSlop

    private var root: FrameLayout? = null
    private var scroll: ScrollView? = null
    private var content: FrameLayout? = null
    private var emptyText: TextView? = null
    private var clearBtn: ImageView? = null
    private var dimAnim: ValueAnimator? = null
    private val items = ArrayList<Item>()
    private var fromPkg: String? = null
    private var fromDismissed = false
    private var closing = false

    private var sw = 0
    private var sh = 0
    private var side = 0f
    private var colGap = 0f
    private var cardW = 0f
    private var cardH = 0f
    private var headerH = 0f
    private var rowPitch = 0f
    private var top0 = 0f

    val showing get() = root != null
    /** nakładka właśnie się zamyka (np. podgląd odlatuje na pulpit) – nie przerywać */
    val closingAnim get() = root != null && closing

    private class Item(val pkg: String, val view: FrameLayout, val image: ImageView, var index: Int) {
        /** spirala: pozycja na schodach (płynnie goni [index] po zamknięciu innej karty) */
        var slot = index.toFloat()
        /** spirala: przesunięcie palcem w bok (zamykanie) */
        var dragDx = 0f
        /** spirala: dodatkowa przezroczystość (wejście) */
        var fade = 1f
    }

    /** jedna karta: na środku ekranu i większa */
    private var single = false
    /** motyw kart z ustawień: siatka (POCO), żelki, spirala */
    private var style = Prefs.RECENTS_GRID
    private val spiral get() = style == Prefs.RECENTS_SPIRAL && !single
    private val jelly get() = style == Prefs.RECENTS_JELLY

    private fun computeMetrics(count: Int = 2) {
        val (w, h) = Compat.screenSize(wm)
        sw = w
        sh = h
        // proporcje zmierzone na ekranie ostatnich POCO
        side = 28f * d
        colGap = 27f * d
        single = count == 1
        val big = single || style == Prefs.RECENTS_SPIRAL
        // spirala trochę mniejsza niż pojedyncza karta – boczne stopnie nie zasłaniają przedniej
        cardW = if (single) sw * 0.6f else if (big) sw * 0.52f else (sw - 2 * side - colGap) / 2f
        cardH = cardW * sh / sw
        headerH = 44f * d
        rowPitch = headerH + cardH + 30f * d
        top0 = sh * 0.285f
    }

    // spirala: wszystkie karty mają ten sam prostokąt bazowy (przód spirali), resztę robią przekształcenia
    private fun xOf(i: Int) = if (single || spiral) (sw - cardW) / 2f else side + (i % 2) * (cardW + colGap)
    private fun yOf(i: Int) = when {
        single -> (sh - headerH - cardH) / 2f - 24f * d
        // spirala: przednia karta niżej, schody wznoszą się za nią
        spiral -> (sh - headerH - cardH) / 2f + cardH * 0.3f
        else -> top0 + (i / 2) * rowPitch
    }

    // ------------------------------------------------------------------ otwieranie

    /**
     * @param pkgs kolejność kart (najnowsza pierwsza)
     * @param from aplikacja, z której otwarto (leży pod spodem); null = pulpit
     * @param hero pełnoekranowy zrzut tej aplikacji – karta „zmniejsza się” z pełnego ekranu
     */
    fun show(pkgs: List<String>, from: String?, hero: Bitmap?) {
        if (root != null) return
        if (buildWindow(pkgs, from, hero)) animateIn(hero)
    }

    private var winLp: WindowManager.LayoutParams? = null

    companion object {
        /** kąt między kolejnymi kartami na spirali (~42°) */
        /** kąt między kolejnymi kartami na spirali (60° – pełny obrót co 6 kart) */
        private const val SPIRAL_STEP_RAD = 1.047f
    }
    private var lastBlur = -1

    private fun buildWindow(pkgs: List<String>, from: String?, hero: Bitmap?): Boolean {
        style = Prefs(svc).recentsStyle
        spiralPos = 0f
        spinAnim?.cancel()
        computeMetrics(pkgs.size)
        fromPkg = from
        fromDismissed = false
        closing = false
        items.clear()

        val r = FrameLayout(svc)
        val sc = ScrollView(svc).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
        }
        val c = FrameLayout(svc).apply {
            isClickable = true
            setOnClickListener { close() }   // puste miejsce
        }
        // spirala: przewijanie palcem także po pustym miejscu (stuknięcie dalej zamyka)
        if (spiral) c.setOnTouchListener(SpiralEmptyTouch())
        sc.addView(c, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        r.addView(sc, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        for ((i, p) in pkgs.withIndex()) {
            val it = buildItem(p, i, if (p == from) hero else null)
            items += it
            c.addView(it.view, itemLp(i))
        }
        c.minimumHeight = contentHeight()
        if (spiral) applySpiral()

        val empty = TextView(svc).apply {
            text = svc.tr("No recent apps", "Brak ostatnich aplikacji")
            setTextColor(0x99FFFFFF.toInt())
            textSize = 16f
            visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
        r.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val x = ImageView(svc).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER
            // szklany okrągły przycisk jak w szufladzie
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x38FFFFFF); setStroke(px(1f), 0x33FFFFFF) }
            setOnClickListener { clearAll() }
            visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        }
        r.addView(x, FrameLayout.LayoutParams(px(52f), px(52f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = px(46f)
        })
        // górna krawędź: przeciągnięcie w dół otwiera powiadomienia (nakładka zasłania pasek stanu)
        r.addView(View(svc).apply { setOnTouchListener(ShadeTouch()) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, statusBarH() + px(14f)))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_BLUR_BEHIND,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            Compat.fullscreenOverlay(this)
            // rozmyta aplikacja/pulpit pod spodem (jak tło ekranu ostatnich w HyperOS); narasta razem z przyciemnieniem
            if (android.os.Build.VERSION.SDK_INT >= 31) blurBehindRadius = 0
        }
        lastBlur = 0
        if (runCatching { wm.addView(r, lp) }.isFailure) return false
        winLp = lp
        root = r
        scroll = sc
        content = c
        emptyText = empty
        clearBtn = x
        return true
    }

    private fun applyDim(f: Float) {
        val r = root ?: return
        r.tag = f
        // przyciemnienie z lekką niebieską poświatą (jak w szufladzie)
        val bg = r.background as? android.graphics.drawable.LayerDrawable
            ?: Glass.backdrop(svc, Color.argb(205, 8, 8, 10)).also { r.background = it }
        bg.alpha = (f * 255).toInt()
        val rad = (60 * d * f).toInt()
        val lp = winLp ?: return
        if (android.os.Build.VERSION.SDK_INT < 31) return
        if (abs(rad - lastBlur) >= 4 || (rad == 0) != (lastBlur == 0)) {
            lastBlur = rad
            lp.blurBehindRadius = rad
            runCatching { wm.updateViewLayout(r, lp) }
        }
    }

    // ------------------------------------------------------------------ podgląd za palcem (gest od dołu)

    private var trackHero: ImageView? = null
    val tracking get() = trackHero != null

    /** palec ruszył od dołu w aplikacji: jej zrzut zaczyna się zmniejszać razem z palcem */
    fun trackBegin(pkgs: List<String>, from: String, hero: Bitmap): Boolean {
        if (root != null) return false
        if (!buildWindow(pkgs, from, hero)) return false
        val r = root ?: return false
        for (it in items) {
            if (spiral) { it.fade = 0f; applySpiral(it) } else { it.view.alpha = 0f; it.view.translationY = 70 * d }
        }
        clearBtn?.alpha = 0f
        val hv = ImageView(svc).apply {
            setImageBitmap(hero)
            scaleType = ImageView.ScaleType.FIT_XY
            outlineProvider = roundOutline(40f * d)
            clipToOutline = true
            pivotX = 0f
            pivotY = 0f
        }
        r.addView(hv, FrameLayout.LayoutParams(sw, sh))
        trackHero = hv
        return true
    }

    fun trackUpdate(up: Float, dx: Float) {
        val hv = trackHero ?: return
        val u = max(up, 0f)
        val p = (u / (sh * 0.36f)).coerceIn(0f, 1f)
        val s = 1f - 0.5f * p
        hv.scaleX = s
        hv.scaleY = s
        hv.translationX = (sw - sw * s) / 2f + dx * 0.55f
        hv.translationY = max(sh - u - sh * s, sh * 0.06f)
        // karty innych aplikacji dopiero po rozpoznaniu gestu – szybki gest na pulpit ich nie pokazuje
        applyDim(min(1f, p * 1.4f))
    }

    /** gest rozpoznany jako „ostatnie aplikacje”: podgląd ląduje w swojej karcie */
    fun trackToRecents() {
        val hv = trackHero ?: return
        trackHero = null
        val r = root ?: return
        setDim(1f, 180)
        val first = items.firstOrNull()
        val heroIsFirst = first != null && first.pkg == fromPkg
        if (spiral) fadeInSpiral(skipFirst = heroIsFirst)
        else for ((i, it) in items.withIndex()) {
            if (heroIsFirst && i == 0) continue
            it.view.animate().alpha(1f).translationY(0f).setStartDelay(10L * min(i, 6))
                .setDuration(190).setInterpolator(ease).start()
        }
        clearBtn?.animate()?.alpha(1f)?.setDuration(150)?.start()
        if (heroIsFirst && first != null) {
            if (spiral) {
                // przednia karta: pozycja na schodach już teraz (wcześniej zostawała ukryta aż do dotyku)
                first.fade = 1f
                applySpiral(first)
                first.view.visibility = View.VISIBLE
                first.view.alpha = 0f
            } else first.view.translationY = 0f
            hv.animate().translationX(xOf(0)).translationY(yOf(0) + headerH).scaleX(cardW / sw).scaleY(cardH / sh)
                .setDuration(210).setInterpolator(ease)
                .withEndAction {
                    first.view.alpha = 1f
                    r.removeView(hv)
                }.start()
            first.view.animate().alpha(1f).setStartDelay(80).setDuration(80).start()
        } else {
            hv.animate().alpha(0f).setDuration(140).withEndAction { r.removeView(hv) }.start()
        }
    }

    /** gest rozpoznany jako „pulpit”: podgląd odlatuje i znika, pulpit odsłania się spod spodu */
    fun trackToHome() {
        val hv = trackHero ?: return
        trackHero = null
        closing = true
        for (it in items) it.view.animate().alpha(0f).setDuration(110).start()
        clearBtn?.animate()?.alpha(0f)?.setDuration(100)?.start()
        val s = 0.2f
        hv.animate().scaleX(s).scaleY(s).translationX((sw - sw * s) / 2f).translationY(sh * 0.45f).alpha(0f)
            .setDuration(230).setInterpolator(ease).start()
        // przyciemnienie i rozmycie schodzą trochę dłużej – przykrywają systemowe przejście aplikacja → pulpit
        setDim(0f, 260) { removeQuiet() }
    }

    /** gest przerwany: podgląd wraca na pełny ekran (aplikacja leży pod nim) i nakładka znika */
    fun trackCancel() {
        val hv = trackHero ?: return
        trackHero = null
        closing = true
        for (it in items) it.view.animate().alpha(0f).setDuration(100).start()
        clearBtn?.animate()?.alpha(0f)?.setDuration(100)?.start()
        hv.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(170).setInterpolator(ease).start()
        setDim(0f, 170) { removeQuiet() }
    }

    private fun removeQuiet() {
        val r = root ?: return
        runCatching { wm.removeView(r) }
        root = null
        trackHero = null
        items.clear()
    }

    private fun itemLp(i: Int) = FrameLayout.LayoutParams(cardW.toInt(), (headerH + cardH).toInt()).apply {
        leftMargin = xOf(i).toInt()
        topMargin = yOf(i).toInt()
    }

    // jedna karta / spirala: bez przewijania (fillViewport wypełnia ekran)
    private fun contentHeight() = if (single || spiral) 0 else (yOf(max(items.size - 1, 0)) + rowPitch + 140 * d).toInt()

    private fun roundOutline(radius: Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }

    private fun buildItem(pkg: String, index: Int, fresh: Bitmap? = null): Item {
        val (label, icon) = appInfo(pkg)

        val v = FrameLayout(svc).apply { clipChildren = false }
        val header = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(svc).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(px(28f), px(28f)))
        header.addView(TextView(svc).apply {
            text = label
            setTextColor(0xF2FFFFFF.toInt())
            textSize = 15.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setShadowLayer(6f * d, 0f, 1f * d, 0x4D000000)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(9f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        v.addView(header, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, headerH.toInt()).apply {
            leftMargin = px(6f)
        })

        val img = ImageView(svc).apply {
            outlineProvider = roundOutline(18f * d)
            clipToOutline = true
            // cienka jasna krawędź szkła wokół karty (skaluje się razem z kartą)
            foreground = GradientDrawable().apply { cornerRadius = 18f * d; setStroke(px(1f), 0x29FFFFFF) }
            val snap = fresh ?: host.snapshot(pkg)
            if (snap != null) {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(snap)
                setBackgroundColor(0xFF111113.toInt())
            } else {
                // bez podglądu: ciemna karta z dużą ikoną
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(icon)
                val pad = (cardW * 0.3f).toInt()
                setPadding(pad, pad, pad, pad)
                // szklana karta zamiast płaskiej szarej
                setBackgroundColor(0x2EFFFFFF)
            }
        }
        v.addView(img, FrameLayout.LayoutParams(cardW.toInt(), cardH.toInt()).apply { topMargin = headerH.toInt() })
        val item = Item(pkg, v, img, index)
        v.setOnTouchListener(CardTouch(item))
        return item
    }

    /** ikona i nazwa z pamięci podręcznej – wczytywanie ikon z systemu to główny koszt otwarcia */
    private fun appInfo(pkg: String): Pair<String, Drawable?> {
        infoCache[pkg]?.let { return it }
        val pm = svc.packageManager
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val v = (ai?.let { pm.getApplicationLabel(it).toString() } ?: pkg) to
            ai?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
        infoCache[pkg] = v
        return v
    }

    /** wczytaj z wyprzedzeniem (wołane, gdy palec dopiero jedzie w górę) */
    fun preload(pkgs: List<String>) {
        for (p in pkgs) appInfo(p)
    }

    fun forget(pkg: String) {
        infoCache.remove(pkg)
    }

    /** lista aplikacji się zmieniła (aktualizacja, nowa ikona) – nazwy i ikony kart od nowa */
    fun clearInfo() {
        infoCache.clear()
    }

    private val infoCache = HashMap<String, Pair<String, Drawable?>>()

    private fun setDim(target: Float, dur: Long, end: (() -> Unit)? = null) {
        val r = root ?: return
        dimAnim?.cancel()
        val start = (r.tag as? Float) ?: 0f
        dimAnim = ValueAnimator.ofFloat(start, target).apply {
            duration = dur
            interpolator = ease
            addUpdateListener { applyDim(it.animatedValue as Float) }
            // cancel() też woła onAnimationEnd – przerwana animacja nie może wykonać swojego końca
            // (inaczej np. removeQuiet poprzedniej zdejmował okno przed nową i onClosed nie było wołane)
            if (end != null) addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) end() }
            })
            start()
        }
    }

    private fun animateIn(hero: Bitmap?) {
        val r = root ?: return
        setDim(1f, 200)
        val first = items.firstOrNull()
        val useHero = hero != null && first != null && first.pkg == fromPkg
        if (spiral) {
            for ((i, it) in items.withIndex()) it.fade = if (useHero && i == 0) 1f else 0f
            applySpiral()
            fadeInSpiral(skipFirst = useHero)
        } else for ((i, it) in items.withIndex()) {
            if (useHero && i == 0) continue
            it.view.alpha = 0f
            it.view.translationY = 70 * d
            it.view.animate().alpha(1f).translationY(0f).setStartDelay(14L * min(i, 6))
                .setDuration(220).setInterpolator(ease).start()
        }
        clearBtn?.let { b ->
            b.alpha = 0f
            b.animate().alpha(1f).setStartDelay(60).setDuration(160).start()
        }
        if (useHero && first != null) {
            // zrzut bieżącej aplikacji zmniejsza się z pełnego ekranu do swojej karty
            first.view.alpha = 0f
            val heroView = ImageView(svc).apply {
                setImageBitmap(hero)
                scaleType = ImageView.ScaleType.FIT_XY
                outlineProvider = roundOutline(0f)
                clipToOutline = true
                pivotX = 0f
                pivotY = 0f
            }
            r.addView(heroView, FrameLayout.LayoutParams(sw, sh))
            val tx = xOf(0)
            val ty = yOf(0) + headerH
            val s = cardW / sw
            heroView.animate().translationX(tx).translationY(ty).scaleX(s).scaleY(cardH / sh)
                .setDuration(230).setInterpolator(ease)
                .withEndAction {
                    first.view.alpha = 1f
                    r.removeView(heroView)
                }.start()
            first.view.animate().alpha(1f).setStartDelay(90).setDuration(80).start()
        }
    }

    // ------------------------------------------------------------------ zamykanie

    /** zamknij ekran i odsłoń to, co pod spodem (aplikację, z której przyszliśmy, albo pulpit) */
    fun close(goHome: Boolean = false) {
        val r = root ?: return
        if (closing) return
        closing = true
        val home = goHome || fromDismissed
        val first = items.firstOrNull()
        if (!home && first != null && first.pkg == fromPkg && fromPkg != null) {
            // karta bieżącej aplikacji rośnie z powrotem do pełnego ekranu
            zoomToFull(first) { finish(false) }
            for (it in items) if (it !== first) it.view.animate().alpha(0f).setDuration(160).start()
        } else {
            // pulpit uruchamiany od razu pod nakładką; tło nakładki znika dopiero, gdy pulpit jest narysowany –
            // inaczej przez chwilę prześwitywała zamknięta aplikacja (duch)
            for (it in items) it.view.animate().alpha(0f).translationY(40 * d).setDuration(170).start()
            clearBtn?.animate()?.alpha(0f)?.setDuration(150)?.start()
            if (home && fromPkg != null) {
                host.awaitShown(svc.packageName) { setDim(0f, 180) { finish(false) } }
                host.onClosed(true)
            } else {
                if (home) host.onClosed(true)
                setDim(0f, 180) { finish(false) }
            }
        }
    }

    fun closeNow() {
        val r = root ?: return
        runCatching { wm.removeView(r) }
        root = null
        trackHero = null
        items.clear()
    }

    private fun finish(goHome: Boolean) {
        val r = root ?: return
        // krótkie przenikanie: pod spodem jest już narysowana nowa aplikacja (bez mignięcia poprzedniej)
        r.animate().alpha(0f).setDuration(70).withEndAction {
            runCatching { wm.removeView(r) }
        }.start()
        root = null
        trackHero = null
        items.clear()
        host.onClosed(goHome)
    }

    /** karta rośnie do pełnego ekranu (dotknięcie karty / powrót do bieżącej aplikacji) */
    private fun zoomToFull(it: Item, end: () -> Unit) {
        val r = root ?: return
        val loc = IntArray(2)
        it.image.getLocationOnScreen(loc)
        val rootLoc = IntArray(2)
        r.getLocationOnScreen(rootLoc)
        val hero = ImageView(svc).apply {
            setImageDrawable(it.image.drawable)
            scaleType = it.image.scaleType
            setPadding(it.image.paddingLeft, it.image.paddingTop, it.image.paddingRight, it.image.paddingBottom)
            background = it.image.background?.constantState?.newDrawable()
            outlineProvider = roundOutline(18f * d / (cardW / sw))
            clipToOutline = true
            pivotX = 0f
            pivotY = 0f
        }
        r.addView(hero, FrameLayout.LayoutParams(sw, sh))
        hero.translationX = (loc[0] - rootLoc[0]).toFloat()
        hero.translationY = (loc[1] - rootLoc[1]).toFloat()
        hero.scaleX = it.image.width.toFloat() / sw
        hero.scaleY = it.image.height.toFloat() / sh
        it.view.alpha = 0f
        hero.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(200).setInterpolator(ease).withEndAction(end).start()
    }

    private fun launch(it: Item) {
        if (closing) return
        if (it.pkg == fromPkg && !fromDismissed) {
            close()
            return
        }
        closing = true
        for (o in items) if (o !== it) o.view.animate().alpha(0f).setDuration(150).start()
        clearBtn?.animate()?.alpha(0f)?.setDuration(120)?.start()
        zoomToFull(it) {
            host.launchPkg(it.pkg)
            // nakładka znika dopiero, gdy okno nowej aplikacji już jest – inaczej prześwituje poprzednia
            host.awaitShown(it.pkg) { finish(false) }
        }
    }

    private fun dismiss(it: Item, dir: Float) {
        if (it.pkg == fromPkg) fromDismissed = true
        // żelki: karta rozciąga się w kierunku rzutu; spirala: odlatuje z obrotem
        if (jelly) it.view.animate().scaleX(1.25f).scaleY(0.82f)
        if (spiral) it.view.animate().rotationY(it.view.rotationY - dir * 50f)
        it.view.animate().translationX(it.view.translationX + dir * sw).alpha(0f)
            .setDuration(if (jelly || spiral) 180 else 120).setInterpolator(ease)
            .withEndAction {
                content?.removeView(it.view)
                items.remove(it)
                host.onDismissed(it.pkg)
                reflow()
            }.start()
    }

    /**
     * Została jedna karta: przejdź na układ „jedna karta” (na środku, większa). Karta dostaje nowy rozmiar,
     * a skala i przesunięcie startują z jej starego prostokąta – płynnie rośnie na środek.
     */
    private fun growToSingle(it: Item) {
        // prostokąt na ekranie przed zmianą (spirala: z jej przekształceniami, przybliżenie przez skalę)
        val wasSpiral = spiral
        val oldW = cardW * (if (wasSpiral) it.view.scaleX else 1f)
        val oldX = xOf(it.index) + (if (wasSpiral) it.view.translationX + cardW * (1f - it.view.scaleX) / 2f else 0f)
        val oldY = yOf(it.index) + (if (wasSpiral) it.view.translationY + (headerH + cardH) * (1f - it.view.scaleY) / 2f else 0f)
        spinAnim?.cancel()
        computeMetrics(1)
        it.index = 0
        it.view.layoutParams = itemLp(0)
        (it.image.layoutParams as FrameLayout.LayoutParams).let { lp ->
            lp.width = cardW.toInt(); lp.height = cardH.toInt(); lp.topMargin = headerH.toInt()
            it.image.layoutParams = lp
        }
        if (it.image.scaleType == ImageView.ScaleType.FIT_CENTER) {
            val pad = (cardW * 0.3f).toInt()
            it.image.setPadding(pad, pad, pad, pad)
        }
        val k = oldW / cardW
        // ze spirali: bez obrotu 3D i głębi
        it.view.rotationY = 0f
        it.view.translationZ = 0f
        it.view.alpha = 1f
        it.view.visibility = View.VISIBLE
        it.dragDx = 0f
        it.view.pivotX = 0f
        it.view.pivotY = 0f
        it.view.scaleX = k
        it.view.scaleY = k
        it.view.translationX = oldX - xOf(0)
        it.view.translationY = oldY - yOf(0)
        it.view.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(0)
            .setDuration(220).setInterpolator(ease)
            // z powrotem środek jako punkt skalowania (wciśnięcie karty kurczy ją do środka)
            .withEndAction { it.view.pivotX = it.view.width / 2f; it.view.pivotY = it.view.height / 2f }
            .start()
        content?.minimumHeight = contentHeight()
    }

    /** po zamknięciu karty pozostałe płynnie zajmują nowe miejsca */
    private fun reflow() {
        if (items.size == 1 && !single) {
            growToSingle(items[0])
            return
        }
        if (spiral && items.isNotEmpty()) {
            for ((i, it) in items.withIndex()) it.index = i
            spinTo(spiralPos.coerceIn(0f, (items.size - 1).toFloat()).roundToInt().toFloat(), slotsToo = true)
            return
        }
        for ((i, it) in items.withIndex()) {
            val ox = xOf(it.index)
            val oy = yOf(it.index)
            it.index = i
            it.view.layoutParams = itemLp(i)
            it.view.translationX = ox - xOf(i)
            it.view.translationY = oy - yOf(i)
            // pozostałe karty dojeżdżają na miejsce szybko (wcześniej 320 ms); żelki – z odbiciem i spłaszczeniem
            if (jelly && (ox != xOf(i) || oy != yOf(i))) {
                it.view.animate().translationX(0f).translationY(0f).setStartDelay(0)
                    .setDuration(280).setInterpolator(OvershootInterpolator(2.4f))
                    .withEndAction { landSquash(it.view) }.start()
            } else {
                it.view.animate().translationX(0f).translationY(0f).setStartDelay(0)
                    .setDuration(135).setInterpolator(ease).start()
            }
        }
        content?.minimumHeight = contentHeight()
        if (items.isEmpty()) {
            // jak w POCO: po zamknięciu ostatniej karty od razu na pulpit (bez napisu „brak ostatnich aplikacji”)
            clearBtn?.animate()?.alpha(0f)?.setDuration(120)?.start()
            close(goHome = true)
        }
    }

    private fun clearAll() {
        if (closing || items.isEmpty()) {
            if (items.isEmpty()) close(goHome = fromPkg != null && fromDismissed)
            return
        }
        closing = true
        val pkgs = items.map { it.pkg }
        for ((i, it) in items.withIndex()) {
            it.view.animate().translationX(sw.toFloat()).alpha(0f).setStartDelay(25L * i)
                .setDuration(220).setInterpolator(ease).start()
        }
        clearBtn?.animate()?.rotation(180f)?.alpha(0f)?.setDuration(260)?.start()
        root?.postDelayed({
            host.onClearAll(pkgs)
            if (fromPkg != null) {
                host.awaitShown(svc.packageName) { setDim(0f, 150) { finish(false) } }
                host.onClosed(true)
            } else {
                // otwarte z pulpitu: pulpit już jest pod spodem, nie ma na co czekać
                host.onClosed(true)
                setDim(0f, 150) { finish(false) }
            }
        }, 200L + 25L * min(items.size, 8))
    }

    // ------------------------------------------------------------------ dotyk karty

    // ================================================================== żelki

    /** karta „ląduje”: krótkie spłaszczenie i sprężysty powrót */
    private fun landSquash(v: View) {
        v.animate().scaleX(1.08f).scaleY(0.91f).setDuration(70).setInterpolator(ease).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(OvershootInterpolator(3.2f)).start()
        }.start()
    }

    // ================================================================== spirala (kręcone schody 3D)

    /** która karta jest z przodu (płynnie: 1.5 = między drugą a trzecią) */
    private var spiralPos = 0f
    private var spinAnim: ValueAnimator? = null
    private var spinStartPos = 0f
    /** ile pikseli ruchu palca przewija o jedną kartę */
    private val spinStep get() = 170f * d

    private fun isFront(it: Item) = abs(it.index - spiralPos) < 0.5f

    /** karta na schodach: kąt wokół osi spirali, stopień w pionie, głębia → skala i jasność, kolejność rysowania */
    private fun applySpiral(it: Item) {
        val t = it.slot - spiralPos
        val th = t * SPIRAL_STEP_RAD
        val depth = cos(th)                       // 1 = przód, -1 = tył
        val radius = sw * 0.36f
        val v = it.view
        v.cameraDistance = 9000f * d
        v.pivotX = cardW / 2f
        v.pivotY = (headerH + cardH) / 2f
        val front = (depth + 1f) / 2f              // 1 = przód, 0 = tył
        val sc = 0.5f + 0.5f * front
        v.scaleX = sc
        v.scaleY = sc
        // pełny obrót wokół osi: przód → prawo → tył → lewo → przód (o stopień wyżej)
        v.translationX = radius * sin(th) + it.dragDx
        // starsze karty wyżej – każdy obrót o jedno piętro schodów
        v.translationY = -t * cardH * 0.22f
        // jak na walcu: wewnętrzna krawędź (od strony przedniej karty) chowa się w głąb, zewnętrzna wychodzi –
        // róg bocznej karty nie nachodzi na przednią; bez obracania się „plecami”
        v.rotationY = sin(th) * 30f
        v.rotation = if (it.dragDx != 0f) it.dragDx / sw * 12f else 0f
        v.translationZ = depth * 40f * d
        // widać jeden pełny obrót w górę; karty już przewinięte (t < 0) szybko znikają w dół
        val far = if (t < 0f) (-t / 0.8f) else ((t - 4f) / 1f).coerceAtLeast(0f)
        val back = 0.35f + 0.65f * front
        val swipe = 1f - min(0.85f, abs(it.dragDx) / (cardW * 1.3f))
        v.alpha = (1f - far).coerceIn(0f, 1f) * back * swipe * it.fade
        v.visibility = if (v.alpha < 0.02f) View.INVISIBLE else View.VISIBLE
    }

    private fun applySpiral() {
        for (it in items) applySpiral(it)
    }

    /** wejście: karty spirali pojawiają się (przednia może właśnie przyjmować zrzut aplikacji) */
    private fun fadeInSpiral(skipFirst: Boolean) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = ease
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                for ((i, it) in items.withIndex()) {
                    if (skipFirst && i == 0) continue
                    it.fade = f
                    applySpiral(it)
                }
            }
            start()
        }
    }

    private fun spinBegin() {
        spinAnim?.cancel()
        spinStartPos = spiralPos
    }

    private fun spinMove(dy: Float) {
        val maxP = (items.size - 1).toFloat()
        // palec w dół = starsze karty schodzą na przód
        var p = spinStartPos + dy / spinStep
        if (p < 0f) p *= 0.35f                     // za końcami – opór gumki
        if (p > maxP) p = maxP + (p - maxP) * 0.35f
        spiralPos = p
        applySpiral()
    }

    private fun spinEnd(vy: Float) {
        val target = (spiralPos + vy / spinStep * 0.18f).roundToInt().coerceIn(0, max(items.size - 1, 0)).toFloat()
        spinTo(target)
    }

    /** obróć schody do [target]; [slotsToo] – karty doganiają też nowe miejsca po zamknięciu jednej */
    private fun spinTo(target: Float, slotsToo: Boolean = false) {
        spinAnim?.cancel()
        val from = spiralPos
        val fromSlots = items.map { it.slot }
        spinAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                spiralPos = from + (target - from) * f
                if (slotsToo) for ((i, item) in items.withIndex()) {
                    val s0 = fromSlots.getOrElse(i) { item.slot }
                    item.slot = s0 + (item.index - s0) * f
                }
                applySpiral()
            }
            start()
        }
    }

    private fun springBackDrag(it: Item) {
        val from = it.dragDx
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 220
            interpolator = OvershootInterpolator(1.5f)
            addUpdateListener { a -> it.dragDx = from * (a.animatedValue as Float); applySpiral(it) }
            start()
        }
    }

    /** puste miejsce przy spirali: pion przewija, stuknięcie zamyka (jak dotąd) */
    private fun statusBarH(): Int {
        val id = svc.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) svc.resources.getDimensionPixelSize(id) else px(32f)
    }

    /** pasek u góry nakładki: palec w dół → zamknij ostatnie i otwórz powiadomienia; stuknięcie → zamknij */
    private inner class ShadeTouch : View.OnTouchListener {
        private var y0 = 0f
        private var x0 = 0f
        private var done = false
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; x0 = e.rawX; done = false }
                MotionEvent.ACTION_MOVE -> if (!done && !closing && e.rawY - y0 > 28f * d) {
                    done = true
                    close()
                    svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                }
                MotionEvent.ACTION_UP -> if (!done && !closing && abs(e.rawY - y0) < slop && abs(e.rawX - x0) < slop) close()
            }
            return true
        }
    }

    private inner class SpiralEmptyTouch : View.OnTouchListener {
        private var y0 = 0f
        private var x0 = 0f
        private var moved = false
        private var vt: VelocityTracker? = null
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            if (closing) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; moved = false
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    if (!moved && abs(e.rawY - y0) > slop) { moved = true; spinBegin() }
                    if (moved) spinMove(e.rawY - y0)
                }
                MotionEvent.ACTION_UP -> {
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    if (moved) spinEnd(vy) else if (abs(e.rawX - x0) < slop) close()
                }
                MotionEvent.ACTION_CANCEL -> { vt?.recycle(); vt = null; if (moved) spinEnd(0f) }
            }
            return true
        }
    }

    private inner class CardTouch(private val item: Item) : View.OnTouchListener {
        private var x0 = 0f
        private var y0 = 0f
        private var decided = false
        private var dragging = false
        private var vt: VelocityTracker? = null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            if (closing) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY
                    decided = false; dragging = false
                    vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    if (!spiral) v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(110).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (!decided && (abs(dx) > slop || abs(dy) > slop)) {
                        decided = true
                        // spirala: w bok zamyka tylko przednią kartę; pion przewija schody
                        dragging = abs(dx) > abs(dy) && (!spiral || isFront(item))
                        if (dragging) v.parent?.requestDisallowInterceptTouchEvent(true)
                        else if (spiral) spinBegin()
                        else v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    }
                    if (dragging) {
                        if (spiral) {
                            item.dragDx = dx
                            applySpiral(item)
                        } else {
                            v.translationX = dx
                            v.alpha = 1f - min(0.85f, abs(dx) / (cardW * 1.3f))
                        }
                    } else if (decided && spiral) spinMove(dy)
                }
                MotionEvent.ACTION_UP -> {
                    vt?.addMovement(e)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null
                    if (!spiral) v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    val dx = e.rawX - x0
                    if (dragging) {
                        val fling = abs(vx) > 900 * d && sign(vx) == sign(dx)
                        // próg przesunięcia: jedna karta 60%, wiele kart 80% dawnego (0.4 szerokości karty)
                        val need = cardW * 0.4f * (if (single) 0.6f else 0.8f)
                        if (abs(dx) > need || fling) dismiss(item, if (dx != 0f) sign(dx) else sign(vx))
                        else if (spiral) springBackDrag(item)
                        else v.animate().translationX(0f).alpha(1f).setDuration(200).setInterpolator(ease).start()
                    } else if (decided && spiral) {
                        spinEnd(vy)
                    } else if (!decided) {
                        // spirala: przednia karta – otwórz; inna – obróć schody do niej
                        if (spiral && !isFront(item)) spinTo(item.index.toFloat()) else launch(item)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    vt?.recycle(); vt = null
                    if (spiral) { item.dragDx = 0f; spinEnd(0f) }
                    else v.animate().scaleX(1f).scaleY(1f).translationX(0f).alpha(1f).setDuration(150).start()
                }
            }
            return true
        }
    }
}
