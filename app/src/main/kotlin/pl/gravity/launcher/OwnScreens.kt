package pl.gravity.launcher

import android.app.Activity
import java.lang.ref.WeakReference

/**
 * Otwarte ekrany Gravity poza pulpitem (ustawienia, instrukcja). Ostatnie aplikacje pokazują je jako zwykłą
 * kartę; „zamknięcie” karty kończy te ekrany – nigdy procesu, bo w tym samym procesie działa pulpit i gesty.
 */
object OwnScreens {
    private val open = ArrayList<WeakReference<Activity>>()

    fun opened(a: Activity) {
        open.removeAll { it.get() == null || it.get() === a }
        open += WeakReference(a)
    }

    fun closed(a: Activity) {
        open.removeAll { it.get() == null || it.get() === a }
    }

    fun finishAll() {
        for (r in open.toList()) r.get()?.let { runCatching { it.finishAndRemoveTask() } }
        open.clear()
    }

    fun isOwnScreen(cls: String) = cls.endsWith(".SettingsActivity") || cls.endsWith(".GuideActivity")
}
