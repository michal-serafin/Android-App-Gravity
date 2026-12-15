package pl.gravity.launcher

import android.content.Context

/** Ustawienia launchera (SharedPreferences). */
class Prefs(ctx: Context) {

    private val sp = ctx.applicationContext.getSharedPreferences("gravity_prefs", Context.MODE_PRIVATE)

    private fun f(key: String, def: Float) = sp.getFloat(key, def)
    private fun putF(key: String, v: Float) = sp.edit().putFloat(key, v).apply()
    private fun b(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putB(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()

    /**
     * Grawitacja pulpitu jako ułamek ziemskiej (1 = 100%), ujemna = odwrócona, 0 = nieważkość.
     * Starsze zapisy (dwie dawne skale) przeliczane raz, żeby odczucie się nie zmieniło.
     */
    var gravity: Float
        get() {
            if (sp.contains("gravity_k")) return f("gravity_k", 0.05f)
            val v = when {
                sp.contains("gravity2") -> f("gravity2", 1f) * 0.2f
                sp.contains("gravity") -> f("gravity", 1f)
                else -> 0.05f
            }.coerceIn(-1f, 1f)
            putF("gravity_k", v)
            return v
        }
        set(v) = putF("gravity_k", v)

    /** reakcja pulpitu na ruch telefonu (1 = pełna fizyka) */
    var motion: Float
        get() = f("motion", 0.05f); set(v) = putF("motion", v)

    /** rozmiar ikon w szufladzie (1 = automatyczne dopasowanie) */
    var drawerScale: Float
        get() = f("drawer_scale", 1f); set(v) = putF("drawer_scale", v)

    var bodyBounce: Float
        get() = f("body_bounce", 0.6f); set(v) = putF("body_bounce", v)

    var bounce: Float
        get() = f("bounce", 0.45f); set(v) = putF("bounce", v)

    /** ultra-żel: spójność masy (suwak testowy) */
    var cohesion: Float
        get() = f("cohesion", 0.5f)
        set(v) = putF("cohesion", v)

    /** ultra-żel: wodnistość (suwak testowy) */
    var wateriness: Float
        get() {
            // nowa skala suwaka: poprzednie 100% to teraz 60% (jednorazowe przeliczenie zapisanej wartości)
            if (!sp.contains("wateriness_v2")) {
                val old = f("wateriness", 1f)
                sp.edit().putFloat("wateriness", old * 0.6f).putBoolean("wateriness_v2", true).apply()
                return old * 0.6f
            }
            // kolejna zmiana skali: poprzednie 100% to teraz 50%
            if (!sp.contains("wateriness_v3")) {
                val old = f("wateriness", 0.6f)
                sp.edit().putFloat("wateriness", old * 0.5f).putBoolean("wateriness_v3", true).apply()
                return old * 0.5f
            }
            return f("wateriness", 0.3f)
        }
        set(v) = putF("wateriness", v)

    /** ultra-żel: ikony na pulpicie rozpływają się i leżą warstwami */
    /** konsystencja kropli (lepkość) 0..1, 0.5 = dotychczasowa */
    var blobConsistency: Float
        get() = f("blob_consistency", 0.5f); set(v) = putF("blob_consistency", v)

    var ultraGel: Boolean
        get() = b("ultra_gel", false); set(v) = putB("ultra_gel", v)

    /** ultra-żel: woda bez rdzenia (miękkie krople z punktów); wyłączone = dawne krople ze sztywnym rdzeniem */
    var softWater: Boolean
        get() = b("soft_water", true); set(v) = putB("soft_water", v)

    /** motyw kart ostatnich aplikacji: [RECENTS_GRID], [RECENTS_JELLY], [RECENTS_SPIRAL] */
    var recentsStyle: Int
        get() = sp.getInt("recents_style", RECENTS_GRID); set(v) = sp.edit().putInt("recents_style", v).apply()

    /** „squishiness”: 0 = sztywne ikony, 1 = galaretka (od 50% także rozciąganie dwoma palcami) */
    var squish: Float
        get() = f("squish", 0.5f); set(v) = putF("squish", v)

    /** sprężystość widżetów: 55% = dotychczasowe zachowanie (od 50% także rozciąganie dwoma palcami) */
    var widgetSquish: Float
        get() = f("widget_squish", 0.55f); set(v) = putF("widget_squish", v)

    var friction: Float
        get() = f("friction", 0.4f); set(v) = putF("friction", v)

    var iconSizeDp: Float
        get() = f("icon_size", 56f); set(v) = putF("icon_size", v)

    var rotation: Boolean
        get() = b("rotation", true); set(v) = putB("rotation", v)

    var labels: Boolean
        get() = b("labels", true); set(v) = putB("labels", v)

    /** tryb grawitacji na pulpicie (ikony i widżety bieżącej strony spadają) */
    var gravityMode: Boolean
        get() = b("gravity_mode", false); set(v) = putB("gravity_mode", v)

    var showGravityButton: Boolean
        get() = b("gravity_button", true); set(v) = putB("gravity_button", v)

    var gridCols: Int
        get() = sp.getInt("grid_cols", 4); set(v) = sp.edit().putInt("grid_cols", v).apply()

    var gridRows: Int
        get() = sp.getInt("grid_rows", 0); set(v) = sp.edit().putInt("grid_rows", v).apply()

    /** układ pulpitu (strony, widżety, dok) jako JSON */
    var homeLayout: String
        get() = sp.getString("home_layout", "") ?: ""
        set(v) = sp.edit().putString("home_layout", v).apply()

    /** język interfejsu: "en" (domyślnie) albo "pl" */
    var language: String
        get() = sp.getString("language", "en") ?: "en"
        set(v) = sp.edit().putString("language", v).apply()

    /** wibracja przy gestach i dotyku: długość w ms (0 = wyłączona) */
    var hapticMs: Int
        get() = sp.getInt("haptic_ms", 12); set(v) = sp.edit().putInt("haptic_ms", v).apply()

    /** siła wibracji 1–255 (jeśli telefon pozwala) */
    var hapticAmp: Int
        get() = sp.getInt("haptic_amp", 170); set(v) = sp.edit().putInt("haptic_amp", v).apply()

    /** true = gesty (paski + schowane przyciski), false = 3 przyciski systemowe */
    var gestureNav: Boolean
        get() = sp.getBoolean("gesture_nav", true); set(v) = sp.edit().putBoolean("gesture_nav", v).apply()

    /** ostatnie aplikacje bez systemowych animacji okien (wejście i wybór aplikacji natychmiast) */
    var instantRecents: Boolean
        get() = sp.getBoolean("instant_recents", true); set(v) = sp.edit().putBoolean("instant_recents", v).apply()

    /** oryginalna systemowa skala animacji przejść, gdy chwilowo ją wyłączyliśmy (-1 = nic nie zmienione) */
    var savedTransitionScale: Float
        get() = sp.getFloat("saved_transition_scale", -1f)
        set(v) { sp.edit().putFloat("saved_transition_scale", v).commit() }

    /** własny ekran ostatnich aplikacji Gravity zamiast ekranu POCO */
    var ownRecents: Boolean
        get() = sp.getBoolean("own_recents", true); set(v) = sp.edit().putBoolean("own_recents", v).apply()

    /** kolejność ostatnich aplikacji (pakiety po przecinku) */
    /** Gravity sama ustawiła force_fsg_nav_bar=1 – tylko wtedy wolno jej to cofnąć */
    var fsgOwned: Boolean
        get() = sp.getBoolean("fsg_owned", false)
        set(v) = sp.edit().putBoolean("fsg_owned", v).apply()

    var recentsMru: String
        get() = sp.getString("recents_mru", "") ?: ""
        set(v) = sp.edit().putString("recents_mru", v).apply()

    /** podwójne dotknięcie pustego miejsca pulpitu blokuje telefon */
    var doubleTapLock: Boolean
        get() = sp.getBoolean("double_tap_lock", true); set(v) = sp.edit().putBoolean("double_tap_lock", v).apply()

    /** grawitacja włącza się po odblokowaniu i wyłącza przy zablokowaniu */
    var autoGravity: Boolean
        get() = sp.getBoolean("auto_gravity", true); set(v) = sp.edit().putBoolean("auto_gravity", v).apply()

    /** ułożenie ikon w trybie grawitacji (JSON: klucz elementu -> [tx, ty, obrót]) */
    var gravityOffsets: String
        get() = sp.getString("gravity_offsets", "") ?: ""
        set(v) = sp.edit().putString("gravity_offsets", v).apply()

    var hapticImpacts: Boolean
        get() = sp.getBoolean("haptic_impacts", true); set(v) = sp.edit().putBoolean("haptic_impacts", v).apply()
    var hapticGestures: Boolean
        get() = sp.getBoolean("haptic_gestures", true); set(v) = sp.edit().putBoolean("haptic_gestures", v).apply()
    var hapticTouch: Boolean
        get() = sp.getBoolean("haptic_touch", true); set(v) = sp.edit().putBoolean("haptic_touch", v).apply()

    /** wibracja przy uderzeniu ikon: maks. długość (ms) i siła 1–255 */
    var impactMs: Int
        get() = sp.getInt("impact_ms", 8); set(v) = sp.edit().putInt("impact_ms", v).apply()
    var impactAmp: Int
        get() = sp.getInt("impact_amp", 140); set(v) = sp.edit().putInt("impact_amp", v).apply()

    // ---- szuflada (jak „App drawer” w POCO)

    /** po otwarciu wyszukiwania pokazuj najczęściej używane aplikacje */
    var appSuggestions: Boolean
        get() = b("app_suggestions", true); set(v) = putB("app_suggestions", v)

    /** animacje przy zmianie koloru */
    var colorAnimations: Boolean
        get() = b("color_anim", true); set(v) = putB("color_anim", v)

    /** nowo zainstalowane aplikacje trafiają na pulpit */
    /** ekran konfiguracji pokazany przy pierwszym uruchomieniu */
    /** użytkownik odłożył opcjonalne gesty Gravity w liście konfiguracji */
    var gesturesSkipped: Boolean
        get() = b("gestures_skipped", false); set(v) = putB("gestures_skipped", v)

    var setupShown: Boolean
        get() = b("setup_shown", false); set(v) = putB("setup_shown", v)

    var newAppsToHome: Boolean
        get() = b("new_apps_home", false); set(v) = putB("new_apps_home", v)

    /** aplikacje już widziane (do wykrywania nowych instalacji) */
    var knownApps: Set<String>
        get() = sp.getStringSet("known_apps", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("known_apps", HashSet(v)).apply()

    /** wynik użycia aplikacji (z wygaszaniem) – do sugestii w wyszukiwaniu */
    fun usageScores(): Map<String, Float> {
        val s = sp.getString("usage", "") ?: ""
        if (s.isEmpty()) return emptyMap()
        return try {
            val o = org.json.JSONObject(s)
            o.keys().asSequence().associateWith { o.getDouble(it).toFloat() }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun recordLaunch(key: String) {
        val m = HashMap(usageScores())
        for (k in m.keys.toList()) {
            val v = m[k]!! * 0.93f
            if (v < 0.05f) m.remove(k) else m[k] = v
        }
        m[key] = (m[key] ?: 0f) + 1f
        val o = org.json.JSONObject()
        for ((k, v) in m) o.put(k, v.toDouble())
        sp.edit().putString("usage", o.toString()).apply()
    }

    fun topApps(n: Int): List<String> =
        usageScores().entries.sortedByDescending { it.value }.take(n).map { it.key }

    companion object {
        const val RECENTS_GRID = 0
        const val RECENTS_JELLY = 1
        const val RECENTS_SPIRAL = 2
    }
}
