package pl.gravity.launcher

import android.app.Application
import android.content.Context
import kotlin.math.roundToInt

class LauncherApp : Application() {
    lateinit var repo: AppRepository
        private set
    val iconCache by lazy { IconCache(this) }

    override fun onCreate() {
        super.onCreate()
        repo = AppRepository(this)
        // proces wstał (np. po ubiciu przez system): jeśli usługa gestów nie działa, wróć do przycisków
        GestureService.safetyCheck(this)
        runCatching { SafetyJob.schedule(this) }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            // awaria w Gravity: zanim proces padnie, przywróć przyciski i animacje
            runCatching {
                // przyciski przywracamy tylko, jeśli to Gravity je schowała
                if (GestureService.ownsFsg(this)) {
                    android.provider.Settings.Global.putInt(contentResolver, "force_fsg_nav_bar", 0)
                    Prefs(this).fsgOwned = false
                }
                val saved = Prefs(this).savedTransitionScale
                if (saved >= 0f) android.provider.Settings.Global.putFloat(contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, saved)
            }
            prev?.uncaughtException(th, e)
        }
    }
}

val Context.repo: AppRepository get() = (applicationContext as LauncherApp).repo
val Context.iconCache: IconCache get() = (applicationContext as LauncherApp).iconCache

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density
