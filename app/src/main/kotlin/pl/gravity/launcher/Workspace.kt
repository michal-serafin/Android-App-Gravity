package pl.gravity.launcher

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Przewijane w poziomie strony pulpitu. Przejmuje gest:
 *  - poziomy -> zmiana strony (chyba że tryb grawitacji)
 *  - pionowy -> szuflada (w górę) / powiadomienia (w dół), z podążaniem za palcem
 */
class Workspace(ctx: Context, private val listener: Listener) : ViewGroup(ctx) {

    interface Listener {
        fun onPageScroll(position: Float)
        fun onPageSettled(index: Int)
        fun onVerticalDrag(dy: Float)
        fun onVerticalRelease(dy: Float, vy: Float)
    }

    val pages = ArrayList<HomePage>()
    var currentPage = 0
        private set
    var pagingEnabled = true

    private val scroller = OverScroller(ctx, DecelerateInterpolator(2.2f))
    private var tracker: VelocityTracker? = null
    private val vc = ViewConfiguration.get(ctx)
    private val slop = vc.scaledTouchSlop.toFloat()
    private val minFling = vc.scaledMinimumFlingVelocity * 4f
    private var mode = NONE
    private var downX = 0f
    private var downY = 0f
    private var startScroll = 0
    private var settlePending = false

    init {
        clipChildren = false
    }

    fun setPages(list: List<HomePage>, current: Int) {
        removeAllViews()
        pages.clear()
        pages.addAll(list)
        for (p in list) addView(p)
        currentPage = current.coerceIn(0, max(0, pages.size - 1))
        scroller.forceFinished(true)
        requestLayout()
        post {
            scrollTo(currentPage * width, 0)
            listener.onPageScroll(currentPage.toFloat())
        }
    }

    fun addPage(p: HomePage) {
        pages += p
        addView(p)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (p in pages) p.measure(ws, hs)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        for ((i, p) in pages.withIndex()) p.layout(i * w, 0, (i + 1) * w, b - t)
        if (scroller.isFinished && mode != PAGING) scrollTo(currentPage * w, 0)
    }

    private fun detect(e: MotionEvent): Boolean {
        val dx = e.x - downX
        val dy = e.y - downY
        if (abs(dx) > slop && abs(dx) > abs(dy) * 1.2f && pagingEnabled && pages.size > 1) {
            mode = PAGING
            startScroll = scrollX
            downX = e.x
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (abs(dy) > slop && abs(dy) > abs(dx)) {
            val page = pages.getOrNull(currentPage)
            if (page != null && page.isWidgetAt(e.x, downY)) return false
            mode = VERTICAL
            return true
        }
        return false
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
        vt.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                mode = NONE
                if (!scroller.isFinished && pagingEnabled) {
                    scroller.abortAnimation()
                    mode = PAGING
                    startScroll = scrollX
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> if (mode == NONE) return detect(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (mode == NONE) recycle()
        }
        return mode != NONE
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val vt = tracker ?: VelocityTracker.obtain().also { tracker = it }
        vt.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                mode = NONE
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == NONE) detect(e)
                when (mode) {
                    PAGING -> {
                        val w = width
                        val maxS = max(0, (pages.size - 1) * w)
                        var target = startScroll - (e.x - downX)
                        if (target < 0) target *= 0.35f
                        if (target > maxS) target = maxS + (target - maxS) * 0.35f
                        scrollTo(target.roundToInt(), 0)
                        if (w > 0) listener.onPageScroll(scrollX / w.toFloat())
                    }
                    VERTICAL -> listener.onVerticalDrag(e.y - downY)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancel = e.actionMasked == MotionEvent.ACTION_CANCEL
                vt.computeCurrentVelocity(1000)
                when (mode) {
                    PAGING -> {
                        val w = width.coerceAtLeast(1)
                        val vx = if (cancel) 0f else vt.xVelocity
                        val target = when {
                            vx < -minFling -> currentPage + 1
                            vx > minFling -> currentPage - 1
                            else -> (scrollX / w.toFloat()).roundToInt()
                        }
                        snapToPage(target)
                    }
                    VERTICAL -> listener.onVerticalRelease(if (cancel) 0f else e.y - downY, if (cancel) 0f else vt.yVelocity)
                }
                mode = NONE
                recycle()
            }
        }
        return true
    }

    private fun recycle() {
        tracker?.recycle()
        tracker = null
    }

    /** trwa dojazd do strony [currentPage] (po puszczeniu palca) */
    val settling get() = settlePending

    fun snapToPage(index: Int, animate: Boolean = true) {
        val target = index.coerceIn(0, max(0, pages.size - 1))
        currentPage = target
        val dx = target * width - scrollX
        if (!animate || width == 0) {
            scroller.forceFinished(true)
            scrollTo(target * width, 0)
            listener.onPageScroll(target.toFloat())
            listener.onPageSettled(target)
            return
        }
        scroller.startScroll(scrollX, 0, dx, 0, (220 + abs(dx) / width.toFloat() * 160).toInt().coerceAtMost(420))
        settlePending = true
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            if (width > 0) listener.onPageScroll(scrollX / width.toFloat())
            postInvalidateOnAnimation()
        } else if (settlePending) {
            settlePending = false
            listener.onPageSettled(currentPage)
        }
    }

    companion object {
        private const val NONE = 0
        private const val PAGING = 1
        private const val VERTICAL = 2
    }
}
