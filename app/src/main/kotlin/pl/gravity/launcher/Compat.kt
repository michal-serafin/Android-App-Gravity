package pl.gravity.launcher

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager

/**
 * Zgodność ze starszymi Androidami (od 8.0 / API 26): nowe API tam, gdzie są, starsze odpowiedniki gdzie indziej.
 */
object Compat {
    /** wcięcia pasków systemowych: [lewo, góra, prawo, dół] */
    fun bars(ins: WindowInsets): IntArray =
        if (Build.VERSION.SDK_INT >= 30) ins.getInsets(WindowInsets.Type.systemBars()).let { intArrayOf(it.left, it.top, it.right, it.bottom) }
        else @Suppress("DEPRECATION") intArrayOf(
            ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom,
        )

    /** wysokość klawiatury (przed Androidem 11 jest już wliczona w dolne wcięcie pasków) */
    fun imeBottom(ins: WindowInsets): Int = if (Build.VERSION.SDK_INT >= 30) ins.getInsets(WindowInsets.Type.ime()).bottom else 0

    fun showIme(v: View) {
        if (Build.VERSION.SDK_INT >= 30) v.windowInsetsController?.show(WindowInsets.Type.ime())
        else v.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideIme(v: View) {
        if (Build.VERSION.SDK_INT >= 30) v.windowInsetsController?.hide(WindowInsets.Type.ime())
        else v.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    /** pełny rozmiar ekranu w pikselach */
    fun screenSize(wm: WindowManager): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else Point().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(it) }.let { it.x to it.y }

    /** nakładka na cały ekran, także pod wycięciem aparatu i paskami */
    fun fullscreenOverlay(lp: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            lp.fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else ctx.getSystemService(Vibrator::class.java)
}
