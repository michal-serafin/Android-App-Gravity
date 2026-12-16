package pl.gravity.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.Toast

object AppActions {
    private const val TAG = "GravityActions"

    /** MIUI: aplikacja „dual” nie pokazuje okna wyboru wersji, gdy intencja ma ten znacznik */
    const val XSPACE_SELECTED = "android.intent.extra.xspace_userid_selected"

    /** intencja jak z launchera (MAIN/LAUNCHER) dla głównego profilu, bez okna wyboru aplikacji dual */
    fun mainIntent(cn: android.content.ComponentName): Intent =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            .putExtra(XSPACE_SELECTED, true)

    /**
     * Pakiety zamknięte w ostatnich aplikacjach Gravity. Android 14+ nie pozwala zwykłej aplikacji zakończyć
     * cudzego procesu, więc przy następnym uruchomieniu z ikony czyścimy stary stos ekranów aplikacji –
     * startuje od zera, jak po zamknięciu w launcherze POCO, a nie wraca do miejsca sprzed godziny.
     */
    val closedApps: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** [rectInView] – prostokąt ikony we współrzędnych [source] (do animacji otwierania z ikony). */
    fun launch(activity: Activity, app: AppEntry, source: View?, rectInView: Rect?) {
        val la = activity.getSystemService(LauncherApps::class.java)
        var screenRect: Rect? = null
        var opts: android.os.Bundle? = null
        if (source != null && rectInView != null) {
            val loc = IntArray(2)
            source.getLocationOnScreen(loc)
            screenRect = Rect(rectInView).apply { offset(loc[0], loc[1]) }
            opts = ActivityOptions.makeScaleUpAnimation(
                source, rectInView.left, rectInView.top, rectInView.width(), rectInView.height()
            ).toBundle()
        }
        try {
            if (app.user == android.os.Process.myUserHandle()) {
                // własny profil: zwykłe uruchomienie ze znacznikiem MIUI „wersja już wybrana” –
                // bez niego aplikacje „dual” zawsze pytają, którą wersję otworzyć
                val i = mainIntent(app.component).apply { sourceBounds = screenRect }
                if (closedApps.remove(app.component.packageName)) i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                activity.startActivity(i, opts)
            } else {
                la.startMainActivity(app.component, app.user, screenRect, opts)
            }
            Prefs(activity).recordLaunch(app.key)
            // usługa gestów: aplikacje, które nie zgłaszają okna (np. Galeria HyperOS), też trafią do ostatnich
            GestureService.instance?.noteLaunch(app.component.packageName)
        } catch (t: Throwable) {
            Log.w(TAG, "nie można uruchomić ${app.component}", t)
            Toast.makeText(activity, activity.tr("Can't open: ${app.label}", "Nie można uruchomić: ${app.label}"), Toast.LENGTH_SHORT).show()
        }
    }

    fun appInfo(activity: Activity, app: AppEntry) {
        try {
            activity.getSystemService(LauncherApps::class.java)
                .startAppDetailsActivity(app.component, app.user, null, null)
        } catch (t: Throwable) {
            Log.w(TAG, "appInfo", t)
        }
    }

    fun uninstall(activity: Activity, app: AppEntry) {
        try {
            val i = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.packageName, null))
                .putExtra(Intent.EXTRA_USER, app.user)
            activity.startActivity(i)
        } catch (t: Throwable) {
            Log.w(TAG, "uninstall", t)
            Toast.makeText(activity, activity.tr("Can't uninstall", "Nie można odinstalować"), Toast.LENGTH_SHORT).show()
        }
    }

    /** Przesunięcie w dół na pulpicie -> panel powiadomień (jak w HyperOS). */
    @SuppressLint("WrongConstant")
    fun expandNotifications(activity: Activity) {
        try {
            val sbm = activity.getSystemService("statusbar") ?: return
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sbm)
        } catch (t: Throwable) {
            Log.w(TAG, "expandNotificationsPanel niedostępne: ${t.javaClass.simpleName}")
        }
    }

    /** Przesunięcie w dół z prawej strony -> centrum sterowania HyperOS (panel ustawień). */
    @SuppressLint("WrongConstant")
    fun expandControlCenter(activity: Activity) {
        try {
            val sbm = activity.getSystemService("statusbar") ?: return
            Class.forName("android.app.StatusBarManager").getMethod("expandSettingsPanel").invoke(sbm)
        } catch (t: Throwable) {
            Log.w(TAG, "expandSettingsPanel niedostępne: ${t.javaClass.simpleName}")
            expandNotifications(activity)
        }
    }

    /**
     * Systemowy wybór domyślnego ekranu głównego (lista wszystkich launcherów) – wygodne przełączanie między
     * Gravity a innym launcherem w obie strony, zamiast pytania „ustawić Gravity jako domyślny?”.
     */
    fun chooseHome(activity: Activity) {
        val tries = mutableListOf(Intent(android.provider.Settings.ACTION_HOME_SETTINGS))
        if (android.os.Build.VERSION.SDK_INT >= 24) tries += Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        tries += Intent(android.provider.Settings.ACTION_SETTINGS)
        for (i in tries) {
            try { activity.startActivity(i); return } catch (_: Throwable) {}
        }
        Toast.makeText(activity, activity.tr("Can't open the launcher choice", "Nie da się otworzyć wyboru launchera"), Toast.LENGTH_SHORT).show()
    }

    fun changeWallpaper(activity: Activity) {
        try {
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), activity.tr("Wallpaper", "Tapeta")))
        } catch (t: Throwable) {
            Toast.makeText(activity, activity.tr("No app to change the wallpaper", "Brak aplikacji do zmiany tapety"), Toast.LENGTH_SHORT).show()
        }
    }
}
