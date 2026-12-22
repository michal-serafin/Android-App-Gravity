package pl.gravity.launcher

import android.animation.ValueAnimator
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.SizeF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Jedna strona pulpitu: siatka cols × rows z ikonami i widżetami.
 * W trybie grawitacji elementy odklejają się od siatki i są ciałami w [Simulation]
 * (ikony = dyski, widżety = prostokąty); po wyłączeniu wracają sprężyście na miejsce.
 */
class HomePage(ctx: Context, private val host: Host) : ViewGroup(ctx), Simulation.Listener {

    interface Host {
        val cols: Int
        val rows: Int
        fun onItemTap(page: HomePage, item: HomeItem, view: View)
        fun onItemLongPress(page: HomePage, item: HomeItem, view: View, rawX: Float, rawY: Float)
        fun onDragMove(rawX: Float, rawY: Float)
        fun onDragEnd(rawX: Float, rawY: Float, cancelled: Boolean)
        fun onEmptyLongPress(page: HomePage)
        /** dwa szybkie dotknięcia pustego miejsca (blokada ekranu) */
        fun onEmptyDoubleTap(page: HomePage)
        /** tryb grawitacji: ikona przytrzymana w miejscu */
        fun onGravityItemLongPress(item: HomeItem) {}
    }

    val items = ArrayList<HomeItem>()
    val itemViews = ArrayList<View>()
    var showHint = false
        set(v) {
            field = v; invalidate()
        }
    var dropHint: RectF? = null
        set(v) {
            field = v; invalidate()
        }

    private var sim: Simulation? = null
    val inGravity get() = sim != null
    private var returnAnim: ValueAnimator? = null
    private val density = resources.displayMetrics.density
    private val widgetPad = (4 * density).roundToInt()

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 14f * density
        setShadowLayer(3f * density, 0f, density, 0x99000000.toInt())
    }
    private val dropFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val dropStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * density
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun bind(list: List<Pair<HomeItem, View>>) {
        exitGravity(false)
        removeAllViews()
        items.clear()
        itemViews.clear()
        for ((item, v) in list) {
            (v.parent as? ViewGroup)?.removeView(v)
            v.translationX = 0f; v.translationY = 0f; v.rotation = 0f; v.alpha = 1f
            v.scaleX = 1f; v.scaleY = 1f
            items += item
            itemViews += v
            addView(v)
        }
        requestLayout()
        invalidate()
    }

    val cellW get() = (if (width > 0) width else measuredWidth).toFloat() / host.cols
    val cellH get() = (if (height > 0) height else measuredHeight).toFloat() / host.rows

    fun cellRect(x: Int, y: Int, sx: Int, sy: Int) =
        RectF(x * cellW, y * cellH, (x + sx) * cellW, (y + sy) * cellH)

    fun cellAt(lx: Float, ly: Float) = intArrayOf(
        floor(lx / cellW).toInt().coerceIn(0, host.cols - 1),
        floor(ly / cellH).toInt().coerceIn(0, host.rows - 1),
    )

    private fun rectFor(i: Int): RectF {
        val it = items[i]
        val r = cellRect(it.x, it.y, it.spanX, it.spanY)
        if (it.type == HomeItem.WIDGET) {
            // marginesy widżetu jak w HyperOS (zmierzone na POCO)
            r.left += cellW * 0.2f
            r.right -= cellW * 0.25f
            r.top += cellH * 0.07f
            r.bottom -= cellH * 0.25f
        } else if (it.isWidget) r.inset(widgetPad.toFloat(), widgetPad.toFloat())
        return r
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        if (w == 0 || h == 0) return
        for ((i, v) in itemViews.withIndex()) {
            val rc = rectFor(i)
            v.measure(
                MeasureSpec.makeMeasureSpec(max(1, rc.width().toInt()), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(max(1, rc.height().toInt()), MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, v) in itemViews.withIndex()) {
            val rc = rectFor(i)
            v.layout(rc.left.toInt(), rc.top.toInt(), rc.left.toInt() + v.measuredWidth, rc.top.toInt() + v.measuredHeight)
            if (v is AppWidgetHostView) {
                val key = "${v.measuredWidth}x${v.measuredHeight}"
                // pomijamy chwilowe, zbyt małe pomiary (np. zanim pulpit dostał rozmiar) – inaczej widżet
                // wybierał najmniejszy układ i rysował się za mały w normalnej ramce
                if (v.measuredWidth > cellW * 0.5f && v.measuredHeight > cellH * 0.3f && v.getTag(R.id.tag_widget_size) != key) {
                    v.setTag(R.id.tag_widget_size, key)
                    val wDp = v.measuredWidth / density
                    val hDp = v.measuredHeight / density
                    post {
                        runCatching {
                            if (android.os.Build.VERSION.SDK_INT >= 31) v.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp, hDp)))
                            else @Suppress("DEPRECATION") v.updateAppWidgetSize(null, wDp.toInt(), hDp.toInt(), wDp.toInt(), hDp.toInt())
                        }
                    }
                }
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        dropHint?.let {
            val rr = 18f * density
            canvas.drawRoundRect(it, rr, rr, dropFill)
            canvas.drawRoundRect(it, rr, rr, dropStroke)
        }
        if (showHint && items.isEmpty()) {
            val cy = height * 0.42f
            canvas.drawText(context.tr("Long-press an empty spot", "Przytrzymaj puste miejsce,"), width / 2f, cy, hintPaint)
            canvas.drawText(context.tr("to add apps or widgets", "aby dodać aplikacje lub widżety"), width / 2f, cy + 20f * density, hintPaint)
            canvas.drawText(context.tr("Swipe up – all apps", "Przesuń w górę – wszystkie aplikacje"), width / 2f, cy + 48f * density, hintPaint)
        }
        // twarde pionowe granice strony: krople (i drgające ikony) nie prześwitują na sąsiedni pulpit
        val sc = canvas.save()
        canvas.clipRect(0, 0, width, height)
        drawGoo(canvas)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(sc)
    }

    private fun indexAt(lx: Float, ly: Float): Int {
        for (i in items.indices.reversed()) if (rectFor(i).contains(lx, ly)) return i
        return -1
    }

    fun isWidgetAt(lx: Float, ly: Float): Boolean {
        if (inGravity) return false
        val i = indexAt(lx, ly)
        return i >= 0 && items[i].isWidget
    }

    // ================================================================== dotyk – zwykły pulpit

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private val maxFling = ViewConfiguration.get(ctx).scaledMaximumFlingVelocity.toFloat()
    private val longMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var downIndex = -1
    private var downX = 0f
    private var downY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var moved = false
    private var longFired = false
    private var dragging = false
    private var widgetDown = false
    private var downT = 0L

    private val longPress = Runnable {
        longFired = true
        Haptics.tick(context)
        if (downIndex in items.indices) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            host.onItemLongPress(this, items[downIndex], itemViews[downIndex], lastRawX, lastRawY)
        } else {
            host.onEmptyLongPress(this)
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (inGravity) {
            // w trybie grawitacji przejmujemy dotyk z widżetów – da się je łapać i rzucać
            if (e.actionMasked == MotionEvent.ACTION_DOWN) return (sim?.world?.hit(e.x, e.y) ?: -1) >= 0
            return false
        }
        lastRawX = e.rawX
        lastRawY = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val i = indexAt(e.x, e.y)
                widgetDown = i >= 0 && items[i].isWidget
                if (widgetDown) {
                    // widżet sam obsługuje dotyk – my tylko pilnujemy przytrzymania
                    downIndex = i
                    downX = e.x; downY = e.y
                    moved = false; longFired = false; dragging = false
                    postDelayed(longPress, longMs)
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (widgetDown && !moved && hypot(e.x - downX, e.y - downY) > slop) {
                    moved = true
                    if (!longFired) removeCallbacks(longPress)
                }
                if (dragging) {
                    host.onDragMove(e.rawX, e.rawY)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (widgetDown) {
                    removeCallbacks(longPress)
                    if (dragging) {
                        dragging = false
                        host.onDragEnd(e.rawX, e.rawY, e.actionMasked == MotionEvent.ACTION_CANCEL)
                        widgetDown = false
                        return true
                    }
                }
                widgetDown = false
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (inGravity) return gravityTouch(e)
        lastRawX = e.rawX
        lastRawY = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downIndex = indexAt(e.x, e.y)
                downX = e.x; downY = e.y; downT = e.eventTime
                widgetDown = false
                moved = false; longFired = false; dragging = false
                postDelayed(longPress, longMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) host.onDragMove(e.rawX, e.rawY)
                else if (!moved && hypot(e.x - downX, e.y - downY) > slop) {
                    moved = true
                    removeCallbacks(longPress)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (dragging) host.onDragEnd(e.rawX, e.rawY, false)
                else if (!moved && !longFired && downIndex in items.indices && !items[downIndex].isWidget &&
                    e.eventTime - downT >= MIN_TAP_MS) {
                    host.onItemTap(this, items[downIndex], itemViews[downIndex])
                } else if (!moved && !longFired && downIndex !in items.indices) {
                    emptyTap(e.x, e.y, e.eventTime)
                }
                dragging = false
                widgetDown = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (dragging) host.onDragEnd(e.rawX, e.rawY, true)
                dragging = false
                widgetDown = false
            }
        }
        return true
    }

    // ================================================================== tryb grawitacji

    /** woda bez rdzenia: kształty kropli tej strony (zapamiętane przy odłączeniu, oddawane przy powrocie) */
    private var softShape: FloatArray? = null

    fun enterGravity(s: Simulation) {
        // ponowne wejście na tej samej stronie: zachowaj kształty kropli
        if (sim === s && softShape == null) softShape = s.soft.exportRel()
        frozen = null
        returnAnim?.cancel()
        returnAnim = null
        sim = s
        val w = s.world
        w.allocate(items.size)
        w.left = 0f; w.top = 0f
        w.right = width.toFloat(); w.bottom = height.toFloat()
        w.screenW = width.toFloat(); w.screenH = height.toFloat()
        w.cornerRadius = 0f
        var refR = 40f * density
        for (i in items.indices) {
            val v = itemViews[i]
            w.x[i] = v.left + v.width / 2f + v.translationX
            w.y[i] = v.top + v.height / 2f + v.translationY
            w.ang[i] = Math.toRadians(v.rotation.toDouble()).toFloat()
            if (v is IconView) {
                w.r[i] = v.bodyRadius
                refR = v.bodyRadius
            } else {
                // pudełko z tego, co widżet naprawdę rysuje – widok ma przezroczyste marginesy (padding hosta,
                // tło widżetu mniejsze niż ramka) i krople odbijały się od powietrza obok widżetu
                // (tylko widżety systemowe; wbudowany zegar zostaje pełnym prostokątem)
                val ins = if (v is AppWidgetHostView) bodyInsets(v) else floatArrayOf(0f, 0f)
                w.hw[i] = (v.width / 2f - ins[0]).coerceAtLeast(v.width * 0.2f)
                w.hh[i] = (v.height / 2f - ins[1]).coerceAtLeast(v.height * 0.2f)
                w.r[i] = hypot(w.hw[i], w.hh[i])
            }
        }
        w.computeMasses(refR)
        w.clampAll()
        s.soft.pending = softShape?.takeIf { it.size == items.size * SoftWater.K * 2 }
        softShape = null
        s.listener = this
        s.resetSleepCheck()
        s.wake()
    }

    /**
     * Przezroczyste marginesy widżetu [poziomo, pionowo] w px: mniejszy z lewego/prawego i z górnego/dolnego
     * (pudełko fizyki jest wyśrodkowane na widoku, więc bierzemy bezpieczniejszy). Liczone z małego zrzutu
     * widoku raz na rozmiar; gdy nie da się go narysować (np. bitmapy sprzętowe) – brak marginesów, jak dawniej.
     */
    private fun bodyInsets(v: View): FloatArray {
        val key = "${v.width}x${v.height}"
        (v.getTag(R.id.tag_widget_body) as? Pair<*, *>)?.let { if (it.first == key) return it.second as FloatArray }
        val out = floatArrayOf(0f, 0f)
        if (v.width < 8 || v.height < 8) return out
        runCatching {
            val sc = 0.25f
            val bw = max(1, (v.width * sc).roundToInt()); val bh = max(1, (v.height * sc).roundToInt())
            val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            cv.scale(sc, sc)
            v.draw(cv)
            val row = IntArray(bw)
            var x0 = bw; var x1 = -1; var y0 = bh; var y1 = -1
            for (y in 0 until bh) {
                bmp.getPixels(row, 0, bw, 0, y, bw, 1)
                for (x in 0 until bw) if ((row[x] ushr 24) > 24) {
                    if (x < x0) x0 = x; if (x > x1) x1 = x
                    if (y < y0) y0 = y; if (y > y1) y1 = y
                }
            }
            bmp.recycle()
            if (x1 >= x0 && y1 >= y0) {
                out[0] = min(x0, bw - 1 - x1) / sc
                out[1] = min(y0, bh - 1 - y1) / sc
            }
        }
        v.setTag(R.id.tag_widget_body, key to out)
        return out
    }

    /** odłącz od fizyki, ale zostaw ikony tam, gdzie leżą (np. przy przejściu na inny pulpit) */
    fun detachGravity() {
        val s = sim ?: return
        // woda: strona zostaje z kroplami w takim kształcie, w jakim leżały (ikony widoków dalej ukryte)
        if (s.slime.water) frozen = s.slime.frozenCopy() else clearSquish()
        softShape = s.soft.exportRel()
        if (s.listener === this) s.listener = null
        sim = null
        releaseAllGrabs(s)
    }

    /** przesunięcia elementów względem siatki: [tx, ty, obrót] (null = leży na siatce) */
    fun offsetOf(i: Int): FloatArray? {
        val v = itemViews.getOrNull(i) ?: return null
        if (v.translationX == 0f && v.translationY == 0f && v.rotation == 0f) return null
        return floatArrayOf(v.translationX, v.translationY, v.rotation)
    }

    fun applyOffset(i: Int, o: FloatArray) {
        val v = itemViews.getOrNull(i) ?: return
        v.translationX = o[0]; v.translationY = o[1]; v.rotation = o[2]
    }

    fun exitGravity(animate: Boolean) {
        val s = sim
        if (s != null) {
            if (s.listener === this) s.listener = null
            sim = null
            releaseAllGrabs(s)
        }
        frozen = null
        softShape = null
        clearSquish()
        invalidate()   // bez warstwy wody
        if (!animate) {
            for (v in itemViews) {
                v.translationX = 0f; v.translationY = 0f; v.rotation = 0f
            }
            return
        }
        val tx0 = FloatArray(itemViews.size) { itemViews[it].translationX }
        val ty0 = FloatArray(itemViews.size) { itemViews[it].translationY }
        val r0 = FloatArray(itemViews.size) {
            var r = itemViews[it].rotation % 360f
            if (r > 180f) r -= 360f
            if (r < -180f) r += 360f
            r
        }
        returnAnim = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 520
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                for ((i, v) in itemViews.withIndex()) {
                    if (i >= tx0.size) break
                    v.translationX = tx0[i] * f
                    v.translationY = ty0[i] * f
                    v.rotation = r0[i] * f
                }
            }
            start()
        }
    }

    override fun onSimFrame() {
        val w = sim?.world ?: return
        val n = minOf(w.n, itemViews.size)
        for (i in 0 until n) {
            val v = itemViews[i]
            v.translationX = w.x[i] - (v.left + v.width / 2f)
            v.translationY = w.y[i] - (v.top + v.height / 2f)
            // ikony i widżety obracają się tak samo (widżety to obrócone prostokąty w fizyce)
            v.rotation = Math.toDegrees(w.ang[i].toDouble()).toFloat()
            if (v is IconView) {
                val g = w.grabbed[i]
                v.scaleX = if (g) 1.1f else 1f
                v.scaleY = v.scaleX
            }
            applySquish(i, v)
            // galaretka: ikona wygina się razem z kroplą (w wodzie część odkształcenia – ikona ma zostać czytelna)
            if (v is IconView) {
                val sl = sim?.slime
                // woda: ikonę rysuje strona (rozciągniętą na kroplę) – sam widok nic nie rysuje
                val hide = sl != null && sl.water
                if (v.hiddenInWater != hide) { v.hiddenInWater = hide; v.invalidate() }
                val on = sl != null && sl.active && !hide && sl.isDeformed(i)
                if (on) {
                    v.slime = sl; v.slimeIndex = i
                    v.slimeFactor = if (sl!!.water) 0.45f else 1f
                    v.invalidate()
                } else if (v.slime != null) {
                    v.slime = null
                    v.invalidate()
                }
            }
        }
        // woda: warstwa cieczy pod ikonami rysuje się od nowa co klatkę
        if (sim?.slime?.water == true) invalidate()
    }

    // ---- woda (ultra-żel): tło każdej ikony wypełnia jej hitbox, a stykające się krople zlewają się w jedną ciecz
    private var gooNode: android.graphics.RenderNode? = null
    private val gooPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gooColors = HashMap<String, Int>()
    private val gooM = android.graphics.Matrix()
    private val gooPath = android.graphics.Path()
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val glossRect = RectF()

    private var skinNode: android.graphics.RenderNode? = null
    private val skinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val skinPath = android.graphics.Path()
    private val skinM = android.graphics.Matrix()

    /**
     * Jedna masa szlamu: pod ikonami wspólna „skóra” – obrysy kropli (lekko powiększone) i mostki między
     * bliskimi kroplami, rozmyte i progowane (metaballe): szczeliny się wypełniają, brzeg masy jest gładki,
     * kolory na łączeniach mieszają się. Mostek cienieje z odległością i znika tam, gdzie kończy się spójność.
     */
    private fun drawSkin(
        canvas: Canvas, sl: Slime, n: Int,
        bx: (Int) -> Float, by: (Int) -> Float, br: (Int) -> Float, coreK: Float, reach: Float, cohesion: Float,
    ) {
        // spójność masy 0% = osobne krople, bez wspólnej skóry
        if (cohesion < 0.03f) return
        if (android.os.Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated) return
        val node = skinNode ?: android.graphics.RenderNode("skin").also { nd ->
            val blur = 7f * density
            val cm = android.graphics.ColorMatrix(floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 18f, -1530f,
            ))
            nd.setRenderEffect(android.graphics.RenderEffect.createChainEffect(
                android.graphics.RenderEffect.createColorFilterEffect(android.graphics.ColorMatrixColorFilter(cm)),
                android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL),
            ))
            skinNode = nd
        }
        // rozmycie liczy się dla całego prostokąta warstwy, więc obejmuje ona tylko krople (z zapasem na skórę
        // i rozmycie), a nie cały ekran – przy stosie na dole to ułamek pracy procesora graficznego
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            if (itemViews[i] !is IconView) continue
            val ext = br(i) * maxOf(sl.maxMult(i), 1f) * 1.1f + 24f * density
            x0 = minOf(x0, bx(i) - ext); x1 = maxOf(x1, bx(i) + ext)
            y0 = minOf(y0, by(i) - ext); y1 = maxOf(y1, by(i) + ext)
        }
        val lx = maxOf(x0, 0f).toInt(); val ty = maxOf(y0, 0f).toInt()
        val rr = minOf(x1, width.toFloat()).toInt(); val bb = minOf(y1, height.toFloat()).toInt()
        if (rr <= lx || bb <= ty) return
        node.setPosition(lx, ty, rr, bb)
        val rc = node.beginRecording()
        rc.translate(-lx.toFloat(), -ty.toFloat())
        // mostki
        for (i in 0 until n) {
            val vi = itemViews[i] as? IconView ?: continue
            for (j in i + 1 until n) {
                val vj = itemViews[j] as? IconView ?: continue
                val xi = bx(i); val yi = by(i); val xj = bx(j); val yj = by(j)
                val ri = br(i); val rj = br(j)
                val dx = xj - xi; val dy = yj - yi
                val d = hypot(dx, dy)
                val d0 = (ri + rj) * coreK
                val range = d0 + reach * minOf(ri, rj)
                if (d >= range || d < 1e-3f) continue
                // szerokość szyjki: pełna przy styku, cienka na końcu zasięgu
                val t = ((d - d0) / (range - d0)).coerceIn(0f, 1f)
                val half = minOf(ri, rj) * (0.55f - 0.42f * t)
                val nx = -dy / d * half; val ny = dx / d * half
                val mx = (xi + xj) / 2f; val my = (yi + yj) / 2f
                skinPaint.color = gooColor(vi)
                skinPath.rewind()
                skinPath.moveTo(xi + nx, yi + ny); skinPath.lineTo(mx + nx * 0.8f, my + ny * 0.8f)
                skinPath.lineTo(mx - nx * 0.8f, my - ny * 0.8f); skinPath.lineTo(xi - nx, yi - ny); skinPath.close()
                rc.drawPath(skinPath, skinPaint)
                skinPaint.color = gooColor(vj)
                skinPath.rewind()
                skinPath.moveTo(xj + nx, yj + ny); skinPath.lineTo(mx + nx * 0.8f, my + ny * 0.8f)
                skinPath.lineTo(mx - nx * 0.8f, my - ny * 0.8f); skinPath.lineTo(xj - nx, yj - ny); skinPath.close()
                rc.drawPath(skinPath, skinPaint)
            }
        }
        // obrysy kropli (5% większe – skóra wychodzi lekko spod ikony i łączy sąsiadów)
        for (i in 0 until n) {
            val v = itemViews[i] as? IconView ?: continue
            val x = bx(i); val y = by(i)
            sl.outline(i, x, y, br(i), skinPath)
            // im większa spójność, tym dalej skóra wychodzi spod kropli i mocniej łączy sąsiadów
            val sk = 1f + 0.1f * cohesion
            skinM.setScale(sk, sk, x, y)
            skinPath.transform(skinM)
            skinPaint.color = gooColor(v)
            rc.drawPath(skinPath, skinPaint)
        }
        node.endRecording()
        canvas.drawRenderNode(node)
    }

    /** kolor tła ikony: średnia nieprzezroczystych próbek na okręgu blisko krawędzi */
    private fun gooColor(v: IconView): Int {
        val a = v.app ?: return 0xFF808080.toInt()
        val key = a.key + "#" + v.iconPx
        gooColors[key]?.let { return it }
        val b = context.iconCache.icon(a, v.iconPx)
        val s = b.width
        var rs = 0; var gs = 0; var bs = 0; var cnt = 0
        for (k in 0 until 32) {
            val an = k * Math.PI * 2 / 32
            val px = (s / 2f + Math.cos(an).toFloat() * s * 0.40f).toInt().coerceIn(0, s - 1)
            val py = (s / 2f + Math.sin(an).toFloat() * s * 0.40f).toInt().coerceIn(0, s - 1)
            val p = b.getPixel(px, py)
            if ((p ushr 24) > 200) {
                rs += (p shr 16) and 0xFF; gs += (p shr 8) and 0xFF; bs += p and 0xFF; cnt++
            }
        }
        val col = if (cnt == 0) 0xFF808080.toInt()
        else (0xFF shl 24) or ((rs / cnt) shl 16) or ((gs / cnt) shl 8) or (bs / cnt)
        gooColors[key] = col
        return col
    }

    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** woda: ikona rozciągnięta na cały obrys kropli (= hitbox), podpis na środku na niej, połysk na wierzchu */
    /** strona odłączona od fizyki (inny pulpit na wierzchu): zamrożone kształty kropli – rysujemy je dalej */
    private var frozen: Slime? = null

    private fun drawGoo(canvas: Canvas) {
        val live = sim?.takeIf { it.slime.water }
        val sl = live?.slime ?: frozen ?: return
        val w = live?.world
        val n = if (w != null) minOf(w.n, itemViews.size) else itemViews.size
        val cache = context.iconCache
        fun bx(i: Int): Float { val v = itemViews[i]; return w?.x?.get(i) ?: (v.left + v.width / 2f + v.translationX) }
        fun by(i: Int): Float { val v = itemViews[i]; return w?.y?.get(i) ?: (v.top + v.height / 2f + v.translationY) }
        fun br(i: Int): Float = w?.r?.get(i) ?: (itemViews[i] as IconView).bodyRadius
        drawSkin(canvas, sl, n, ::bx, ::by, ::br, w?.coreK ?: 0.74f, w?.cohesionReach ?: 0.95f, w?.cohesion ?: 0.5f)
        for (i in 0 until n) {
            val v = itemViews[i]
            if (v !is IconView) continue
            val a = v.app ?: continue
            val x = bx(i); val y = by(i); val r = br(i)
            canvas.save()
            // rozciąganie palcami / w locie (macierz squish) działa też na kroplę
            if (live != null && live.squish.fill(i, x, y, gooM)) canvas.concat(gooM)
            sl.drawFilled(canvas, cache.icon(a, v.iconPx), x, y, r, i, waterPaint)
            if (v.showLabel) {
                val lb = cache.label(a, v.iconPx)
                canvas.drawBitmap(lb, x - lb.width / 2f, y - lb.height / 2f + r * 0.18f, waterPaint)
            }
            canvas.restore()
        }
        // połysk: miękkie odblaski na „kopule” (u góry po stronie światła) i mały refleks przy dole
        val ux = w?.gux ?: sl.frozenUx
        val uy = w?.guy ?: sl.frozenUy
        val tx = -uy; val ty = ux
        for (i in 0 until n) {
            if (itemViews[i] !is IconView) continue
            val x = bx(i); val y = by(i); val r = br(i)
            fun gloss(dx0: Float, dy0: Float, at: Float, len: Float, thick: Float, alpha: Int) {
                val l = hypot(dx0, dy0)
                val dx = dx0 / l; val dy = dy0 / l
                val rr = r * sl.multAt(i, kotlin.math.atan2(dy, dx)) * at
                val px = x + dx * rr
                val py = y + dy * rr
                glossPaint.alpha = alpha
                canvas.save()
                canvas.rotate(Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()).toFloat() + 90f, px, py)
                glossRect.set(px - len * r / 2f, py - thick * r / 2f, px + len * r / 2f, py + thick * r / 2f)
                canvas.drawOval(glossRect, glossPaint)
                canvas.restore()
            }
            // „góra-lewo” względem grawitacji: duży odblask + kropka obok, „dół-prawo”: słaby refleks
            gloss(-ux * 0.78f + tx * 0.62f, -uy * 0.78f + ty * 0.62f, 0.8f, 0.42f, 0.13f, 0x70)
            gloss(-ux * 0.35f + tx * 0.94f, -uy * 0.35f + ty * 0.94f, 0.84f, 0.09f, 0.08f, 0x80)
            gloss(ux * 0.55f - tx * 0.83f, uy * 0.55f - ty * 0.83f, 0.84f, 0.26f, 0.08f, 0x40)
        }
    }

    /** ultra-żel wyłączony: zwykłe ikony na wszystkich stronach */
    fun clearWater() {
        frozen = null
        clearSquish()
        invalidate()
    }

    private val squishM = android.graphics.Matrix()

    /**
     * Squish jako dodatkowa macierz widoku (Android 10+). RenderNode stosuje ją po left/top, a przed
     * translation/rotation – więc środek to (w/2 + translationX, h/2 + translationY) w osiach ekranu.
     */
    private fun applySquish(i: Int, v: View) {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        val sq = sim?.squish ?: return
        val on = sq.fill(i, v.width / 2f + v.translationX, v.height / 2f + v.translationY, squishM)
        if (on) {
            v.animationMatrix = squishM
            v.setTag(R.id.tag_squish, true)
        } else if (v.getTag(R.id.tag_squish) == true) {
            v.animationMatrix = null
            v.setTag(R.id.tag_squish, null)
        }
    }

    private fun clearSquish() {
        for (v in itemViews) if (v is IconView && (v.slime != null || v.hiddenInWater)) {
            v.slime = null; v.hiddenInWater = false; v.invalidate()
        }
        if (android.os.Build.VERSION.SDK_INT < 29) return
        for (v in itemViews) if (v.getTag(R.id.tag_squish) == true) {
            v.animationMatrix = null
            v.setTag(R.id.tag_squish, null)
        }
    }

    // ---- dwa palce na jednej ikonie: rozciąganie (squish)
    private var stretchBody = -1
    private var stretchA = -1
    private var stretchB = -1
    private var stretchD0 = 0f

    private fun pointerXY(e: MotionEvent, id: Int): FloatArray? {
        val k = e.findPointerIndex(id)
        return if (k < 0) null else floatArrayOf(e.getX(k), e.getY(k))
    }

    // ---- przytrzymanie ikony w trybie grawitacji: menu
    private var gravLongId = -1
    private val gravLongPress = Runnable {
        val s = sim ?: return@Runnable
        val g = grabs[gravLongId] ?: return@Runnable
        if (g.moved || g.body >= items.size) return@Runnable
        grabs.remove(gravLongId)
        if (g.body < s.world.n) s.world.grabbed[g.body] = false
        gravLongId = -1
        Haptics.tick(context)
        host.onGravityItemLongPress(items[g.body])
    }

    private class Grab(val body: Int, val offX: Float, val offY: Float, val downX: Float, val downY: Float, val t: Long) {
        var moved = false
    }

    private val grabs = HashMap<Int, Grab>()
    private var tracker: VelocityTracker? = null

    private fun releaseAllGrabs(s: Simulation) {
        for (g in grabs.values) if (g.body < s.world.n) s.world.grabbed[g.body] = false
        grabs.clear()
        tracker?.recycle()
        tracker = null
    }

    private var lastEmptyTap = 0L
    private var lastEmptyX = 0f
    private var lastEmptyY = 0f
    private var emptyDownT = 0L

    private fun emptyTap(x: Float, y: Float, t: Long) {
        if (t - lastEmptyTap < 330 && hypot(x - lastEmptyX, y - lastEmptyY) < 90 * density) {
            lastEmptyTap = 0L
            host.onEmptyDoubleTap(this)
        } else {
            lastEmptyTap = t; lastEmptyX = x; lastEmptyY = y
        }
    }

    private fun gravityTouch(e: MotionEvent): Boolean {
        val s = sim ?: return false
        val w = s.world
        val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
        vt.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val px = e.getX(idx)
                val py = e.getY(idx)
                val i = w.hit(px, py)
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    emptyDownT = if (i < 0) e.eventTime else 0L
                    downX = px; downY = py
                    // przytrzymanie pustego miejsca także w trybie grawitacji: menu (dodaj aplikacje, widżet, tapeta…)
                    if (i < 0) {
                        downIndex = -1
                        longFired = false
                        postDelayed(longPress, longMs)
                    }
                } else removeCallbacks(longPress)
                if (i >= 0 && !w.grabbed[i]) {
                    if (w.isBox(i) && w.rotation) {
                        // widżet wisi na palcu jak na gwoździu: punkt pod palcem idzie za nim, reszta się kołysze
                        w.pin(i, px, py)
                        grabs[e.getPointerId(idx)] = Grab(i, 0f, 0f, px, py, e.eventTime)
                    } else {
                        w.grabbed[i] = true
                        w.tx[i] = w.x[i]; w.ty[i] = w.y[i]
                        grabs[e.getPointerId(idx)] = Grab(i, px - w.x[i], py - w.y[i], px, py, e.eventTime)
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    s.wake()
                    // ikona albo widżet przytrzymany w miejscu → jego menu (także w trybie grawitacji)
                    removeCallbacks(gravLongPress)
                    if (e.actionMasked == MotionEvent.ACTION_DOWN && i < items.size) {
                        gravLongId = e.getPointerId(idx)
                        postDelayed(gravLongPress, longMs)
                    }
                } else if (i >= 0 && stretchBody < 0 && s.squish.canStretch(w.isBox(i))) {
                    // drugi palec na tej samej ikonie: rozciąganie
                    val first = grabs.entries.firstOrNull { it.value.body == i }
                    if (first != null) {
                        removeCallbacks(gravLongPress)
                        first.value.moved = true          // to już nie stuknięcie
                        stretchBody = i
                        stretchA = first.key
                        stretchB = e.getPointerId(idx)
                        val a = pointerXY(e, stretchA)
                        stretchD0 = if (a != null) hypot(px - a[0], py - a[1]).coerceAtLeast(1f) else 1f
                        pinchStart = 0f                   // to nie uszczypnięcie pulpitu
                        parent?.requestDisallowInterceptTouchEvent(true)
                        s.wake()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (emptyDownT > 0 && hypot(e.x - downX, e.y - downY) > slop) removeCallbacks(longPress)
                if (stretchBody >= 0) {
                    val a = pointerXY(e, stretchA)
                    val b = pointerXY(e, stretchB)
                    if (a != null && b != null) {
                        val dx = b[0] - a[0]; val dy = b[1] - a[1]
                        s.squish.stretch(stretchBody, dx, dy, hypot(dx, dy) / stretchD0)
                        s.wake()
                    }
                }
                for (k in 0 until e.pointerCount) {
                    val g = grabs[e.getPointerId(k)] ?: continue
                    val px = e.getX(k)
                    val py = e.getY(k)
                    if (!g.moved && hypot(px - g.downX, py - g.downY) > slop) {
                        g.moved = true
                        removeCallbacks(gravLongPress)
                    }
                    if (g.moved && g.body < w.n) {
                        w.tx[g.body] = px - g.offX
                        w.ty[g.body] = py - g.offY
                        s.wake()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                removeCallbacks(gravLongPress)
                val id = e.getPointerId(e.actionIndex)
                if (stretchBody >= 0 && (id == stretchA || id == stretchB)) {
                    // puszczone – ikona odskakuje z drganiem
                    s.squish.release(stretchBody)
                    stretchBody = -1
                    s.wake()
                }
                val g = grabs.remove(id)
                if (g != null && g.body < w.n) {
                    w.grabbed[g.body] = false
                    if (!g.moved && e.eventTime - g.t < longMs && e.eventTime - g.t >= MIN_TAP_MS) {
                        if (g.body < items.size && items[g.body].isWidget) tapWidget(itemViews[g.body], g.downX, g.downY, g.t)
                        else if (g.body < items.size) host.onItemTap(this, items[g.body], itemViews[g.body])
                    } else if (g.moved) {
                        vt.computeCurrentVelocity(1000, maxFling)
                        val k = w.invM[g.body].coerceAtMost(1f).coerceAtLeast(0.35f)
                        if (w.pinned[g.body]) w.throwPinned(g.body, vt.getXVelocity(id) * k, vt.getYVelocity(id) * k)
                        else {
                            w.vx[g.body] = vt.getXVelocity(id) * k
                            w.vy[g.body] = vt.getYVelocity(id) * k
                        }
                    }
                    s.wake()
                }
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (g == null && emptyDownT > 0 && e.eventTime - emptyDownT < 300 &&
                        hypot(e.x - downX, e.y - downY) < slop
                    ) emptyTap(e.x, e.y, e.eventTime)
                    emptyDownT = 0L
                    tracker?.recycle()
                    tracker = null
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                removeCallbacks(gravLongPress)
                if (stretchBody >= 0) { s.squish.release(stretchBody); stretchBody = -1 }
                releaseAllGrabs(s)
            }
        }
        return true
    }

    /**
     * Krótkie stuknięcie w widżet w trybie grawitacji: dotyk przejęła fizyka, więc odtwarzamy go
     * w układzie (obróconego) widżetu – przycisk pod palcem dostaje zwykłe kliknięcie.
     */
    private fun tapWidget(v: View, px: Float, py: Float, t0: Long) {
        val inv = android.graphics.Matrix()
        if (!v.matrix.invert(inv)) return
        val p = floatArrayOf(px - v.left, py - v.top)
        inv.mapPoints(p)
        if (p[0] < 0f || p[1] < 0f || p[0] > v.width || p[1] > v.height) return
        val now = android.os.SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, p[0], p[1], 0)
        v.dispatchTouchEvent(down)
        down.recycle()
        postDelayed({
            val up = MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, p[0], p[1], 0)
            v.dispatchTouchEvent(up)
            up.recycle()
        }, 40)
    }

    // ================================================================== uszczypnięcie – edycja pulpitu
    private var pinchStart = 0f
    private var pinchFired = false

    private fun pinchDist(e: MotionEvent) = if (e.pointerCount < 2) 0f else hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pinchStart = 0f; pinchFired = false }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                pinchStart = pinchDist(e)
                removeCallbacks(longPress)
            }
            MotionEvent.ACTION_MOVE -> if (!pinchFired && pinchStart > 0f && e.pointerCount >= 2 && pinchDist(e) < pinchStart * 0.72f) {
                // uszczypnięcie (dwa palce do siebie) – jak w HyperOS: menu edycji pulpitu
                pinchFired = true
                Haptics.tick(context)
                sim?.let { releaseAllGrabs(it) }
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                host.onEmptyLongPress(this)
                return true
            }
        }
        if (pinchFired) return true
        return super.dispatchTouchEvent(e)
    }
}
