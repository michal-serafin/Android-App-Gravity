package pl.gravity.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * "Kosz" w szufladzie: wszystkie aplikacje jako ciała z grawitacją, rysowane na Canvas
 * (szybko nawet przy ~200 ikonach). Zmiana filtra = płynne przejście: znikające ikony kurczą się
 * (bez kolizji), nowe wyrastają, a wszystkie zmieniają rozmiar, żeby wypełnić miejsce.
 */
class BasketView(ctx: Context, private val sim: Simulation, private val host: Host) : View(ctx), Simulation.Listener {

    interface Host {
        fun onBasketTap(app: AppEntry, iconRectInView: Rect)
        fun onBasketLongPress(app: AppEntry)
        fun onBasketCloseDrag(dy: Float)
        fun onBasketCloseRelease(dy: Float, vy: Float)
    }

    private class Item(var app: AppEntry) {
        var scale = 0f
        var target = 1f
    }

    private val items = ArrayList<Item>()
    private var all: List<AppEntry> = emptyList()
    private var filter: (AppEntry) -> Boolean = { true }

    var iconSizeDp = 56f
    var labelsPref = true
    /** rozmiar ikon w szufladzie względem automatycznego dopasowania (ustawienia) */
    var drawerScale = 1f
    private val density = resources.displayMetrics.density
    private var dispS = 0f          // aktualny rozmiar ikony (px), animowany
    private var targetS = 0f
    private var labelsOn = true
    private var topInset = 0f
    private var bottomInset = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()

    val world get() = sim.world
    private val fullPx get() = (iconSizeDp * density).roundToInt().coerceAtLeast(16)

    init {
        // kosz steruje swoją symulacją: animacje filtrów + przerysowanie co klatkę
        sim.listener = this
        // gęsty stos ikon: twarde granice, bez wchodzenia na siebie i bez „sprężynowania”
        world.hardContacts = true
    }

    fun setInsets(top: Float, bottom: Float) {
        if (top == topInset && bottom == bottomInset) return
        topInset = top
        bottomInset = bottom
        updateBounds()
        if (sim.live) sim.wake() else {
            world.clampAll()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updateBounds()
        refresh(false)
    }

    private fun updateBounds() {
        val w = world
        w.screenW = width.toFloat()
        w.screenH = height.toFloat()
        w.left = 0f
        w.right = width.toFloat()
        w.top = topInset
        w.bottom = max(topInset + 10f, height - bottomInset)
        w.cornerRadius = 0f
    }

    fun setApps(list: List<AppEntry>) {
        all = list
        refresh(sim.live)
    }

    fun setFilter(animated: Boolean = true, f: (AppEntry) -> Boolean) {
        filter = f
        refresh(animated && sim.live)
    }

    fun setLook(sizeDp: Float, labels: Boolean, scale: Float = 1f) {
        if (sizeDp == iconSizeDp && labels == labelsPref && scale == drawerScale) return
        iconSizeDp = sizeDp
        labelsPref = labels
        drawerScale = scale
        refresh(false)
    }

    fun visibleApps(): List<AppEntry> = items.filter { it.target > 0f }.map { it.app }

    // ------------------------------------------------------------------ zbiór i przejścia

    private fun fitSize(count: Int): Pair<Float, Boolean> {
        val area = (world.right - world.left) * (world.bottom - world.top)
        // suwak „rozmiar ikon w szufladzie”: większe ikony = większa część kosza zajęta.
        // need liczy pole przy idealnym (heksagonalnym) ułożeniu; usypane losowo okręgi potrzebują ~10% więcej,
        // a stos musi mieć luz – powyżej ~62% ikony fizycznie się nie mieszczą i wchodzą na siebie
        val base = fullPx * drawerScale
        var s = base
        var labels = labelsPref
        if (count <= 0 || area <= 0f) return s to labels
        val fill = (0.55f * drawerScale * drawerScale).coerceIn(0.12f, 0.8f)
        fun fit(b: Float, lab: Boolean): Float {
            val r = IconGeom.radius(b, lab)
            val need = count * 3.46f * r * r
            val cap = fill * area
            return if (need > cap) b * sqrt(cap / need) else b
        }
        s = fit(s, labels)
        if (labels && s < 40f * density) {
            labels = false
            s = fit(base, false)
        }
        return s to labels
    }

    private fun refresh(animated: Boolean) {
        if (width == 0 || height == 0) return
        val desired = all.filter(filter)
        val desiredMap = HashMap<String, AppEntry>(desired.size * 2)
        for (a in desired) desiredMap[a.key] = a
        val w = world
        val oldItems = ArrayList(items)
        val oldIndex = HashMap<Item, Int>()
        oldItems.forEachIndexed { i, it -> oldIndex[it] = i }
        val present = HashSet<String>()
        for (it in items) {
            val a = desiredMap[it.app.key]
            if (a != null) {
                it.app = a
                it.target = 1f
                present += a.key
            } else {
                it.target = 0f
            }
        }
        val added = ArrayList<Item>()
        for (a in desired) if (a.key !in present) added += Item(a)
        if (!animated) {
            items.removeAll { it.target == 0f }
            for (it in items) it.scale = 1f
            for (it in added) it.scale = 1f
        }
        items.addAll(added)

        val (s, lab) = fitSize(desired.size)
        targetS = s
        val labelsChanged = lab != labelsOn
        labelsOn = lab
        if (!animated || dispS == 0f || labelsChanged) dispS = s

        // przebuduj tablice ciał zachowując stan istniejących
        val ox = w.x; val oy = w.y; val ovx = w.vx; val ovy = w.vy; val oa = w.ang; val oav = w.av
        val on = w.n
        w.allocate(items.size)
        grabs.clear()
        removeCallbacks(longPress)
        val bw = w.right - w.left
        val bh = w.bottom - w.top
        val r0 = IconGeom.radius(dispS, labelsOn)
        val firstFill = on == 0
        val cols = max(1, (bw / (2.1f * r0)).toInt())
        for ((k, it) in items.withIndex()) {
            val o = oldIndex[it]
            if (o != null && o < on) {
                w.x[k] = ox[o]; w.y[k] = oy[o]; w.vx[k] = ovx[o]; w.vy[k] = ovy[o]
                w.ang[k] = oa[o]; w.av[k] = oav[o]
            } else if (firstFill) {
                w.x[k] = w.left + bw / cols * (k % cols + 0.5f)
                w.y[k] = w.top + r0 * 1.05f + (k / cols) * 2.1f * r0
            } else {
                w.x[k] = w.left + r0 + Random.nextFloat() * max(1f, bw - 2 * r0)
                w.y[k] = w.top + r0 + Random.nextFloat() * max(1f, bh - 2 * r0)
                w.vx[k] = (Random.nextFloat() - 0.5f) * 300f * density
                w.vy[k] = -Random.nextFloat() * 300f * density
            }
            w.r[k] = r0 * max(it.scale, 0.05f)
            w.ghost[k] = it.target == 0f
        }
        w.computeMasses(r0)
        w.clampAll()
        sim.resetSleepCheck()
        context.iconCache.trim(all.mapTo(HashSet()) { it.key })
        invalidate()
        if (animated) sim.wake()
    }

    override fun isSimBusy(): Boolean {
        if (abs(dispS - targetS) > 0.5f) return true
        for (it in items) if (abs(it.scale - it.target) > 0.01f) return true
        return false
    }

    override fun onBeforeStep(dt: Float) {
        val w = world
        dispS += (targetS - dispS) * min(1f, dt * 9f)
        val k = min(1f, dt * 7f)
        var removed = false
        for (it in items) {
            it.scale += (it.target - it.scale) * k
            if (abs(it.target - it.scale) < 0.01f) it.scale = it.target
            if (it.target == 0f && it.scale < 0.03f) removed = true
        }
        if (removed) {
            // usuń zniknięte ikony z tablic ciał
            val keep = items.indices.filter { !(items[it].target == 0f && items[it].scale < 0.03f) }
            val ox = w.x; val oy = w.y; val ovx = w.vx; val ovy = w.vy; val oa = w.ang; val oav = w.av
            val newItems = keep.map { items[it] }
            w.allocate(newItems.size)
            for ((k2, o) in keep.withIndex()) {
                w.x[k2] = ox[o]; w.y[k2] = oy[o]; w.vx[k2] = ovx[o]; w.vy[k2] = ovy[o]
                w.ang[k2] = oa[o]; w.av[k2] = oav[o]
            }
            removeCallbacks(longPress)
            items.clear()
            items.addAll(newItems)
            grabs.clear()
            sim.resetSleepCheck()
        }
        val r0 = IconGeom.radius(dispS, labelsOn)
        for ((i, it) in items.withIndex()) {
            w.r[i] = r0 * max(it.scale, 0.05f)
            w.ghost[i] = it.target == 0f
        }
        if (removed) w.computeMasses(r0)
    }

    override fun onSimFrame() = invalidate()

    // ------------------------------------------------------------------ rysowanie

    override fun onDraw(canvas: Canvas) {
        val w = world
        val n = min(w.n, items.size)
        val cache = context.iconCache
        val px = fullPx
        val rot = w.rotation
        for (i in 0 until n) {
            val it = items[i]
            val k = it.scale
            if (k < 0.02f) continue
            val s = dispS * k
            val cx = w.x[i]
            val cy = w.y[i]
            paint.alpha = (255 * min(1f, k * 1.4f)).toInt()
            canvas.save()
            val icy = cy + IconGeom.iconOffY(dispS, labelsOn) * k
            // squish: spłaszczenie / wydłużenie w osiach ekranu, wokół środka ikony
            if (sim.squish.fill(i, cx, icy, squishM)) canvas.concat(squishM)
            canvas.translate(cx, icy)
            if (rot) canvas.rotate(Math.toDegrees(w.ang[i].toDouble()).toFloat())
            if (w.grabbed[i]) canvas.scale(1.12f, 1.12f)
            rect.set(-s / 2f, -s / 2f, s / 2f, s / 2f)
            val sl = sim.slime
            if (sl.active && sl.isDeformed(i)) {
                // galaretka: ikona wygięta falą kropli (wokół środka ikony)
                sl.drawWarped(canvas, cache.icon(it.app, px), -s / 2f, -s / 2f, s, 0f, 0f,
                    if (rot) w.ang[i] else 0f, i, 1f, paint)
            } else {
                canvas.drawBitmap(cache.icon(it.app, px), null, rect, paint)
            }
            canvas.restore()
            if (labelsOn) {
                val lb = cache.label(it.app, px, wide = false)
                val f = s / px
                val lw = lb.width * f
                val lh = lb.height * f
                val top = cy + IconGeom.labelTop(dispS) * k
                rect.set(cx - lw / 2f, top, cx + lw / 2f, top + lh)
                canvas.drawBitmap(lb, null, rect, paint)
            }
        }
        paint.alpha = 255
    }

    private val squishM = android.graphics.Matrix()

    // ---- dwa palce na jednej ikonie: rozciąganie (squish)
    private var stretchBody = -1
    private var stretchA = -1
    private var stretchB = -1
    private var stretchD0 = 0f

    private fun pointerXY(e: MotionEvent, id: Int): FloatArray? {
        val k = e.findPointerIndex(id)
        return if (k < 0) null else floatArrayOf(e.getX(k), e.getY(k))
    }

    private fun iconRect(i: Int): Rect {
        val s = dispS
        val cx = world.x[i]
        val cy = world.y[i] + IconGeom.iconOffY(s, labelsOn)
        return Rect((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
    }

    // ------------------------------------------------------------------ dotyk

    private class Grab(val body: Int, val offX: Float, val offY: Float, val downX: Float, val downY: Float, val t: Long) {
        var moved = false
    }

    private val grabs = HashMap<Int, Grab>()
    private var tracker: VelocityTracker? = null
    private val vc = ViewConfiguration.get(ctx)
    private val slop = vc.scaledTouchSlop.toFloat()
    private val maxFling = vc.scaledMaximumFlingVelocity.toFloat()
    private val longMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var emptyDown = false
    private var emptyX = 0f
    private var emptyY = 0f
    private var closing = false
    private var longFired = false

    private val longPress = Runnable {
        if (grabs.size == 1) {
            val (id, g) = grabs.entries.first()
            if (!g.moved && g.body < items.size) {
                longFired = true
                grabs.remove(id)
                world.grabbed[g.body] = false
                Haptics.tick(context)
                invalidate()
                host.onBasketLongPress(items[g.body].app)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
        vt.addMovement(e)
        val w = world
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val px = e.getX(idx)
                val py = e.getY(idx)
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    longFired = false
                    closing = false
                    emptyDown = false
                }
                val i = w.hit(px, py)
                if (i >= 0 && !w.grabbed[i] && i < items.size && items[i].target > 0f) {
                    w.grabbed[i] = true
                    w.tx[i] = w.x[i]; w.ty[i] = w.y[i]
                    grabs[e.getPointerId(idx)] = Grab(i, px - w.x[i], py - w.y[i], px, py, e.eventTime)
                    sim.wake()
                    if (grabs.size == 1) postDelayed(longPress, longMs) else removeCallbacks(longPress)
                } else if (i >= 0 && w.grabbed[i] && stretchBody < 0 && sim.squish.canStretch()) {
                    // drugi palec na tej samej ikonie: rozciąganie
                    val first = grabs.entries.firstOrNull { it.value.body == i }
                    if (first != null) {
                        removeCallbacks(longPress)
                        first.value.moved = true
                        stretchBody = i
                        stretchA = first.key
                        stretchB = e.getPointerId(idx)
                        val a = pointerXY(e, stretchA)
                        stretchD0 = if (a != null) hypot(px - a[0], py - a[1]).coerceAtLeast(1f) else 1f
                        sim.wake()
                    }
                } else if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    emptyDown = true
                    emptyX = px
                    emptyY = py
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (stretchBody >= 0) {
                    val a = pointerXY(e, stretchA)
                    val b = pointerXY(e, stretchB)
                    if (a != null && b != null) {
                        val dx = b[0] - a[0]; val dy = b[1] - a[1]
                        sim.squish.stretch(stretchBody, dx, dy, hypot(dx, dy) / stretchD0)
                        sim.wake()
                    }
                }
                for (k in 0 until e.pointerCount) {
                    val g = grabs[e.getPointerId(k)] ?: continue
                    val px = e.getX(k)
                    val py = e.getY(k)
                    if (!g.moved && hypot(px - g.downX, py - g.downY) > slop) {
                        g.moved = true
                        removeCallbacks(longPress)
                    }
                    if (g.moved && g.body < w.n) {
                        w.tx[g.body] = px - g.offX
                        w.ty[g.body] = py - g.offY
                        sim.wake()
                    }
                }
                if (emptyDown) {
                    val dy = e.y - emptyY
                    val dx = e.x - emptyX
                    if (!closing && dy > slop && dy > abs(dx)) closing = true
                    if (closing) host.onBasketCloseDrag(max(0f, dy))
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (stretchBody >= 0 && (id == stretchA || id == stretchB)) {
                    sim.squish.release(stretchBody)
                    stretchBody = -1
                    sim.wake()
                }
                val g = grabs.remove(id)
                if (g != null && g.body < w.n) {
                    w.grabbed[g.body] = false
                    removeCallbacks(longPress)
                    // krótsze niż MIN_TAP_MS to muśnięcie dłonią, nie stuknięcie (jak na pulpicie i w doku)
                    if (!g.moved && !longFired && e.eventTime - g.t < longMs && e.eventTime - g.t >= MIN_TAP_MS) {
                        if (g.body < items.size) host.onBasketTap(items[g.body].app, iconRect(g.body))
                    } else if (g.moved) {
                        vt.computeCurrentVelocity(1000, maxFling)
                        w.vx[g.body] = vt.getXVelocity(id)
                        w.vy[g.body] = vt.getYVelocity(id)
                    }
                    sim.wake()
                }
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (closing) {
                        vt.computeCurrentVelocity(1000)
                        host.onBasketCloseRelease(e.y - emptyY, vt.yVelocity)
                    }
                    closing = false
                    emptyDown = false
                    tracker?.recycle()
                    tracker = null
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (stretchBody >= 0) { sim.squish.release(stretchBody); stretchBody = -1 }
                for (g in grabs.values) if (g.body < w.n) w.grabbed[g.body] = false
                grabs.clear()
                if (closing) host.onBasketCloseRelease(0f, 0f)
                closing = false
                emptyDown = false
                tracker?.recycle()
                tracker = null
            }
        }
        return true
    }
}
