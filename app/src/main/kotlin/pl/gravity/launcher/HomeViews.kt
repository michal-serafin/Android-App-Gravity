package pl.gravity.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Ikona aplikacji na pulpicie / w doku (bitmapa ikony + podpis). */
class IconView(ctx: Context) : View(ctx) {
    var app: AppEntry? = null
        private set
    var iconPx = 0
        private set
    var showLabel = true
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun bind(a: AppEntry, px: Int, labels: Boolean) {
        app = a
        iconPx = px
        showLabel = labels
        contentDescription = a.label
        invalidate()
    }

    /** galaretka: gdy ustawione, ikona rysuje się wygięta kształtem kropli [slimeIndex] */
    var slime: Slime? = null
    var slimeIndex = 0
    var slimeFactor = 1f
    /** woda: ikonę rysuje pulpit (rozciągniętą na kroplę) */
    var hiddenInWater = false

    /** promień kolizji w trybie grawitacji */
    val bodyRadius: Float get() = IconGeom.radius(iconPx.toFloat(), showLabel)

    override fun onDraw(canvas: Canvas) {
        val a = app ?: return
        if (hiddenInWater) return
        val cache = context.iconCache
        val s = iconPx.toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val ib = cache.icon(a, iconPx)
        val sl = slime
        if (sl != null) {
            // środek kształtu = środek ciała (środek widoku); kąty sprężyn są w osiach ekranu → + obrót widoku
            sl.drawWarped(canvas, ib, cx - s / 2f, cy + IconGeom.iconOffY(s, showLabel) - s / 2f, s,
                cx, cy, Math.toRadians(rotation.toDouble()).toFloat(), slimeIndex, slimeFactor, paint)
        } else {
            canvas.drawBitmap(ib, cx - s / 2f, cy + IconGeom.iconOffY(s, showLabel) - s / 2f, paint)
        }
        if (showLabel) {
            val lb = cache.label(a, iconPx)
            canvas.drawBitmap(lb, cx - lb.width / 2f, cy + IconGeom.labelTop(s), paint)
        }
    }
}

/**
 * Nad dokiem, jak w HyperOS: w spoczynku strzałka „^” (szuflada),
 * podczas przewijania stron płynnie zamienia się w kreski stron.
 */
class PageIndicator(ctx: Context) : View(ctx) {
    private var count = 1
    private var pos = 0f
    private var dotsAlpha = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val d = resources.displayMetrics.density
    private var fade: android.animation.ValueAnimator? = null
    private val hide = Runnable { animateDots(0f) }

    fun set(count: Int, position: Float) {
        this.count = count
        this.pos = position
        invalidate()
    }

    /** strony się przesuwają – pokaż kreski */
    fun onScrolling() {
        removeCallbacks(hide)
        if (dotsAlpha < 1f && fade?.isRunning != true) animateDots(1f)
    }

    /** strona osiadła – po chwili wróć do strzałki */
    fun onSettled() {
        removeCallbacks(hide)
        postDelayed(hide, 700)
    }

    private fun animateDots(to: Float) {
        fade?.cancel()
        if (count <= 1) {
            dotsAlpha = 0f
            invalidate()
            return
        }
        fade = android.animation.ValueAnimator.ofFloat(dotsAlpha, to).apply {
            duration = 220
            addUpdateListener { dotsAlpha = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        // strzałka
        if (dotsAlpha < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f * d
            paint.color = Color.argb((235 * (1f - dotsAlpha)).toInt(), 255, 255, 255)
            paint.setShadowLayer(3f * d, 0f, 0.5f * d, 0x55000000)
            val w = 8f * d
            val h = 3.6f * d
            canvas.drawLine(cx - w, cy + h, cx, cy - h, paint)
            canvas.drawLine(cx, cy - h, cx + w, cy + h, paint)
            paint.clearShadowLayer()
        }
        if (dotsAlpha <= 0f || count <= 1) return
        // kreski stron (aktywna dłuższa)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * d
        val gap = 7f * d
        val seg = 6f * d
        val active = 14f * d
        var total = 0f
        for (i in 0 until count) {
            val f = (1f - kotlin.math.abs(pos - i)).coerceIn(0f, 1f)
            total += seg + (active - seg) * f
        }
        total += gap * (count - 1)
        var x = cx - total / 2f
        for (i in 0 until count) {
            val f = (1f - kotlin.math.abs(pos - i)).coerceIn(0f, 1f)
            val len = seg + (active - seg) * f
            paint.color = Color.argb(((90 + 165 * f) * dotsAlpha).toInt(), 255, 255, 255)
            canvas.drawLine(x + 1.5f * d, cy, x + len - 1.5f * d, cy, paint)
            x += len + gap
        }
    }
}

/** Dok na dole (do 5 aplikacji, bez podpisów). */
/**
 * Najkrótsze stuknięcie, które otwiera aplikację. Muśnięcie dłonią przy trzymaniu albo przechylaniu telefonu trwa
 * kilka ms (dock otwierał aparat w kieszeni / przy przechylaniu); zwykłe stuknięcie palcem trwa 40 ms i dłużej.
 */
const val MIN_TAP_MS = 30L

class DockView(ctx: Context, private val host: Host) : ViewGroup(ctx) {
    interface Host {
        fun onDockTap(index: Int, view: IconView)
        fun onDockLongPress(index: Int, view: IconView, rawX: Float, rawY: Float)
        fun onDragMove(rawX: Float, rawY: Float)
        fun onDragEnd(rawX: Float, rawY: Float, cancelled: Boolean)
    }

    val views = ArrayList<IconView>()
    var iconPx = 0
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val longMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var downIdx = -1
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var longFired = false
    private var dragging = false
    private var downT = 0L

    fun bind(apps: List<AppEntry>, px: Int) {
        removeAllViews()
        views.clear()
        iconPx = px
        for (a in apps) {
            val v = IconView(context)
            v.bind(a, px, false)
            views += v
            addView(v)
        }
        requestLayout()
    }

    private fun slots() = max(4, views.size)
    private fun slotW() = width.toFloat() / slots()
    private fun offset() = (width - slotW() * views.size) / 2f

    /** indeks wstawienia dla punktu x (lokalnie) */
    fun dropIndex(localX: Float): Int {
        if (views.isEmpty()) return 0
        return ((localX - offset()) / slotW() + 0.5f).toInt().coerceIn(0, views.size)
    }

    fun slotIndexAt(localX: Float): Int {
        if (views.isEmpty()) return -1
        val i = ((localX - offset()) / slotW()).toInt()
        return if (i in views.indices) i else -1
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val sw = (w.toFloat() / max(4, views.size)).toInt()
        for (v in views) v.measure(MeasureSpec.makeMeasureSpec(sw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val sw = slotW()
        val off = offset()
        for ((i, v) in views.withIndex()) {
            val x = (off + sw * i).toInt()
            v.layout(x, 0, x + sw.toInt(), b - t)
        }
    }

    private val longPress = Runnable {
        longFired = true
        if (downIdx in views.indices) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            Haptics.tick(context)
            host.onDockLongPress(downIdx, views[downIdx], lastRawX, lastRawY)
        }
    }
    private var lastRawX = 0f
    private var lastRawY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        lastRawX = e.rawX
        lastRawY = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downIdx = slotIndexAt(e.x)
                downX = e.x; downY = e.y; downT = e.eventTime
                moved = false; longFired = false; dragging = false
                if (downIdx < 0) return false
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
                else if (!moved && !longFired && downIdx in views.indices && e.eventTime - downT >= MIN_TAP_MS) host.onDockTap(downIdx, views[downIdx])
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (dragging) host.onDragEnd(e.rawX, e.rawY, true)
                dragging = false
            }
        }
        return true
    }

    @Suppress("unused")
    private fun clampSize(v: Int) = min(v, width)
}
