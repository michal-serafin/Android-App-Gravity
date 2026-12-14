package pl.gravity.launcher

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import java.text.Collator
import java.util.concurrent.Executors

class AppEntry(
    val key: String,
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    val icon: Drawable,
    val category: Int,
    val isWork: Boolean,
    /** dominujący kolor ikony: [ColorGroup] */
    val colorGroup: Int,
    /** wszystkie grupy kolorów ikony (bit = grupa); wielokolorowe ikony są w kilku – jak w POCO */
    val colorMask: Int = 1 shl colorGroup,
) {
    val packageName: String get() = component.packageName
    fun inColor(g: Int) = g == ColorGroup.ALL || (colorMask and (1 shl g)) != 0
}

/** Grupy kolorów do filtra w szufladzie (jak w POCO Launcherze). */
object ColorGroup {
    const val ALL = -1
    const val RED = 0
    const val YELLOW = 1
    const val GREEN = 2
    const val BLUE = 3
    const val PURPLE = 4
    const val GRAY = 5

    val swatches = intArrayOf(0xFFF0443A.toInt(), 0xFFFFC21A.toInt(), 0xFF34C759.toInt(), 0xFF2F80FF.toInt(), 0xFFA05CFF.toInt(), 0xFF3A3A3C.toInt())

    fun of(d: Drawable): Int = analyze(d) and 0xFF

    /** młodsze 8 bitów: grupa główna; od bitu 8: maska wszystkich grup */
    fun analyze(d: Drawable): Int {
        val s = 36
        val bmp = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888)
        val dd = (d.constantState?.newDrawable() ?: d).mutate()
        dd.setBounds(0, 0, s, s)
        dd.draw(android.graphics.Canvas(bmp))
        val px = IntArray(s * s)
        bmp.getPixels(px, 0, s, 0, 0, s, s)
        bmp.recycle()
        val bins = FloatArray(36)
        val hsv = FloatArray(3)
        var chroma = 0f
        var count = 0
        for (p in px) {
            if ((p ushr 24) < 128) continue
            count++
            android.graphics.Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.22f || hsv[2] < 0.18f) continue
            val w = hsv[1] * hsv[2]
            bins[(hsv[0] / 10f).toInt().coerceIn(0, 35)] += w
            chroma += w
        }
        if (count == 0 || chroma / count < 0.12f) return GRAY or ((1 shl GRAY) shl 8)
        var best = 0
        var bestV = -1f
        for (b in 0 until 36) {
            val v = bins[(b + 35) % 36] * 0.5f + bins[b] + bins[(b + 1) % 36] * 0.5f
            if (v > bestV) {
                bestV = v
                best = b
            }
        }
        val primary = groupOfHue(best * 10f + 5f)
        // udział każdej grupy w kolorowych pikselach
        val share = FloatArray(6)
        for (b in 0 until 36) share[groupOfHue(b * 10f + 5f)] += bins[b]
        var mask = 1 shl primary
        for (g in 0..4) if (share[g] >= chroma * 0.24f && share[g] / count >= 0.05f) mask = mask or (1 shl g)
        return primary or (mask shl 8)
    }

    private fun groupOfHue(hue: Float) = when {
        // POCO liczy pomarańczowe i różowe jako czerwone
        hue < 38f || hue >= 315f -> RED
        hue < 70f -> YELLOW
        hue < 165f -> GREEN
        hue < 250f -> BLUE
        else -> PURPLE
    }
}

/**
 * Lista aplikacji z launcherem. Odświeża się sama po instalacji / usunięciu / aktualizacji
 * (LauncherApps.Callback – system powiadamia, nic nie odpytujemy w pętli).
 */
class AppRepository(private val ctx: Context) {
    private val launcherApps = ctx.getSystemService(LauncherApps::class.java)
    private val userManager = ctx.getSystemService(UserManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val listeners = LinkedHashSet<() -> Unit>()

    private var pendingFull = false
    private val pendingPkgs = HashSet<String>()
    private var scheduled = false

    @Volatile
    private var latest: List<AppEntry> = emptyList()

    var apps: List<AppEntry> = emptyList()
        private set
    var loaded = false
        private set

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed(packageName)
        override fun onPackagesAvailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) =
            changed(*packageNames)

        override fun onPackagesUnavailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) =
            changed(*packageNames)

        override fun onPackagesSuspended(packageNames: Array<String>, user: UserHandle) = changed(*packageNames)
        override fun onPackagesUnsuspended(packageNames: Array<String>, user: UserHandle) = changed(*packageNames)
    }

    init {
        launcherApps.registerCallback(callback, main)
        requestReload(null)
    }

    fun addListener(l: () -> Unit) {
        listeners += l
    }

    fun removeListener(l: () -> Unit) {
        listeners -= l
    }

    private fun changed(vararg pkgs: String) {
        Log.d(TAG, "zmiana pakietów: ${pkgs.joinToString()}")
        requestReload(pkgs.toSet())
    }

    /** pkgs == null -> pełne przeładowanie; inaczej przeładuj tylko te pakiety, resztę weź z poprzedniej listy */
    fun requestReload(pkgs: Set<String>?) {
        if (pkgs == null) pendingFull = true else pendingPkgs += pkgs
        if (scheduled) return
        scheduled = true
        // zbieramy serię zdarzeń (aktualizacja = remove+add) w jedno przeładowanie
        main.postDelayed({
            scheduled = false
            val full = pendingFull
            val changed = HashSet(pendingPkgs)
            pendingFull = false
            pendingPkgs.clear()
            io.execute {
                val list = try {
                    load(if (full) emptyMap() else latest.associateBy { it.key }, changed)
                } catch (t: Throwable) {
                    Log.e(TAG, "nie udało się wczytać listy aplikacji", t)
                    null
                }
                if (list != null) {
                    latest = list
                    main.post {
                        apps = list
                        loaded = true
                        listeners.toList().forEach { it() }
                    }
                }
            }
        }, 120)
    }

    private fun load(prev: Map<String, AppEntry>, changed: Set<String>): List<AppEntry> {
        val dpi = ctx.resources.displayMetrics.densityDpi
        val me = Process.myUserHandle()
        val out = ArrayList<AppEntry>()
        for (user in userManager.userProfiles) {
            if (user != me && userManager.isQuietModeEnabled(user)) continue
            val serial = userManager.getSerialNumberForUser(user)
            val infos = try {
                launcherApps.getActivityList(null, user)
            } catch (t: Throwable) {
                Log.w(TAG, "getActivityList($user)", t)
                emptyList()
            }
            for (info in infos) {
                val cn = info.componentName
                // ekran główny nie jest aplikacją do uruchamiania; „Gravity – ustawienia” zostaje (jak w POCO)
                if (cn.packageName == ctx.packageName && cn.className.endsWith(".MainActivity")) continue
                val key = cn.flattenToShortString() + "#" + serial
                val old = prev[key]
                if (old != null && cn.packageName !in changed) {
                    out += old
                    continue
                }
                val icon = try {
                    info.getBadgedIcon(dpi)
                } catch (t: Throwable) {
                    ctx.packageManager.defaultActivityIcon
                }
                val colors = try {
                    ColorGroup.analyze(icon)
                } catch (t: Throwable) {
                    ColorGroup.GRAY or ((1 shl ColorGroup.GRAY) shl 8)
                }
                out += AppEntry(
                    key = key,
                    label = info.label?.toString()?.trim().orEmpty().ifEmpty { cn.packageName },
                    component = cn,
                    user = user,
                    icon = icon,
                    category = info.applicationInfo.category,
                    isWork = user != me,
                    colorGroup = colors and 0xFF,
                    colorMask = colors ushr 8,
                )
            }
        }
        val collator = Collator.getInstance()
        out.sortWith { a, b -> collator.compare(a.label, b.label) }
        Log.d(TAG, "wczytano ${out.size} aplikacji")
        return out
    }

    companion object {
        private const val TAG = "GravityApps"
    }
}
