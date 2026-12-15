package pl.gravity.launcher

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var col: LinearLayout      // bieżąca karta sekcji
    private lateinit var outer: LinearLayout    // kolumna strony (tytuł, nagłówki, karty)
    private lateinit var scrollV: ScrollView
    private lateinit var setupBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OwnScreens.opened(this)
        prefs = Prefs(this)
        Glass.setupWindow(this)

        val scroll = ScrollView(this)
        scrollV = scroll
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(36))
        }
        outer = col
        scroll.addView(col)
        setContentView(scroll)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val b = Compat.bars(insets)
            v.setPadding(b[0], b[1], b[2], b[3])
            insets
        }

        title(tr("Gravity Launcher", "Gravity Launcher"))
        setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(setupBox)

        header("Language / Język")
        switch("Polski interfejs (Polish)", Lang.isPolish(this)) {
            Lang.set(this, if (it) "pl" else "en")
            recreate()
        }

        header(tr("Physics", "Fizyka"))
        // suwak logarytmiczny: środek = 0 (nieważkość), w prawo 0,2% … 100% ziemskiej, w lewo to samo odwrócone
        seek(tr("Gravity (home screen)", "Grawitacja (pulpit)"), -1f, 1f, gravityToSlider(prefs.gravity), { s ->
            val g = sliderToGravity(s)
            val pctV = abs(g) * 100f
            val num = when {
                pctV < 1f -> String.format(Locale.ROOT, "%.2f", pctV)
                pctV < 10f -> String.format(Locale.ROOT, "%.1f", pctV)
                else -> String.format(Locale.ROOT, "%.0f", pctV)
            }
            when {
                g == 0f -> tr("0% (weightless)", "0% (nieważkość)")
                g < 0f -> "−$num%" + tr(" (reversed)", " (odwrócona)")
                else -> "$num%"
            }
        }) { prefs.gravity = sliderToGravity(it) }
        // reakcja na ruch: lewy koniec = wył., dalej logarytmicznie 1% … 100% pełnej fizyki
        seek(tr("Reaction to phone movement (home)", "Reakcja na ruch telefonu (pulpit)"), 0f, 1f, motionToSlider(prefs.motion), { s ->
            val m = sliderToMotion(s)
            if (m == 0f) tr("off", "wył.") else {
                val v = m * 100f
                if (v < 10f) String.format(Locale.ROOT, "%.1f%%", v) else String.format(Locale.ROOT, "%.0f%%", v)
            }
        }) { prefs.motion = sliderToMotion(it) }
        seek(tr("Bounciness on home (edges)", "Sprężystość na pulpicie (krawędzie)"), 0f, 0.95f, prefs.bounce, ::pct) { prefs.bounce = it }
        seek(tr("Bounciness on home (between icons)", "Sprężystość na pulpicie (między ikonami)"), 0f, 0.95f, prefs.bodyBounce, ::pct) { prefs.bodyBounce = it }
        seek(tr("Friction", "Tarcie"), 0f, 1f, prefs.friction, ::pct) { prefs.friction = it }
        seek(tr("Squishiness (jelly icons)", "Squishiness (ikony jak żelki)"), 0f, 1f, prefs.squish, ::pct) { prefs.squish = it }
        seek(tr("Squishiness (jelly widgets)", "Squishiness widżetów (żelowe widżety)"), 0f, 1f, prefs.widgetSquish, ::pct) { prefs.widgetSquish = it }
        hint(tr(
            "Icons and widgets squash when they hit something; icons also stretch in fast flight. From 50% you can stretch them with two fingers. 0% = rigid.",
            "Ikony i widżety spłaszczają się przy uderzeniu, a ikony wydłużają się też w szybkim locie. Od 50% można je rozciągnąć dwoma palcami. 0% = sztywne.",
        ))
        switch(tr("Ultra-gel (icons flow like water)", "Ultra-żel (ikony płyną jak woda)"), prefs.ultraGel) { prefs.ultraGel = it }
        switch(tr("Water without a core (soft drops)", "Woda bez rdzenia (miękkie krople)"), prefs.softWater) { prefs.softWater = it }
        // TEST: suwak do strojenia ultra-żelu (do usunięcia po wyborze wartości)
        seek(tr("Shape fluidity (test)", "Płynność kształtu (test)"), 0f, 1.5f, prefs.wateriness, ::pct) { prefs.wateriness = it }
        seek(tr("Drop consistency (thick ↔ runny)", "Konsystencja kropli (gęsta ↔ rzadka)"), 0f, 1f, 1f - prefs.blobConsistency, ::pct) { prefs.blobConsistency = 1f - it }
        seek(tr("Mass cohesion (test)", "Spójność masy (test)"), 0f, 1f, prefs.cohesion, ::pct) { prefs.cohesion = it }
        hint(tr(
            "Home screen: icons become slime drops that spread when lying, wobble and flow over each other. Touch and collisions follow the drop shape. Fluidity: how far a drop spreads (above 100% into a flat puddle). Consistency: left thick like gel (changes shape slowly), right runny (wobbles fast).",
            "Pulpit: ikony stają się kroplami slime'u, które leżąc rozlewają się, falują i spływają po sobie. Dotyk i zderzenia liczą kształt kropli. Płynność: jak bardzo kropla się rozlewa (powyżej 100% – w płaską kałużę). Konsystencja: w lewo gęsta jak żel (kształt zmienia powoli), w prawo rzadka (szybko faluje).",
        ))
        switch(tr("Icons rotate", "Obracanie się ikon"), prefs.rotation) { prefs.rotation = it }
        switch(tr("Gravity button on home screen", "Przycisk grawitacji na pulpicie"), prefs.showGravityButton) { prefs.showGravityButton = it }
        switch(tr("Reset icon positions when the screen locks", "Reset ułożenia ikon przy zablokowaniu ekranu"), prefs.autoGravity) { prefs.autoGravity = it }
        switch(
            tr("Double-tap empty home space to lock", "Podwójne dotknięcie pustego pulpitu blokuje telefon") +
                (if (GestureService.isOn(this)) "" else tr(" (needs Gravity gestures)", " (wymaga gestów Gravity)")),
            prefs.doubleTapLock,
        ) { prefs.doubleTapLock = it }

        header(tr("Haptic feedback", "Wibracje"))
        val msFmt: (Float) -> String = { if (it.roundToInt() == 0) tr("Off", "Wył.") else "${it.roundToInt()} ms" }
        switch(tr("Icon impacts (gravity mode and drawer)", "Uderzenia ikon (tryb grawitacji i szuflada)"), prefs.hapticImpacts) { prefs.hapticImpacts = it }
        seek(tr("Impact strength", "Siła uderzeń"), 0f, Haptics.MAX_MS.toFloat(), prefs.impactMs.toFloat(), msFmt,
            onStop = { Haptics.impact(this, 1f) }) { prefs.impactMs = it.roundToInt() }
        hint(tr(
            "Harder hits vibrate longer, up to this value.",
            "Mocniejsze uderzenia wibrują dłużej – maksymalnie tyle.",
        ))
        switch(tr("Navigation gestures", "Gesty nawigacji"), prefs.hapticGestures) { prefs.hapticGestures = it }
        switch(tr("Touch (long-press, color bar)", "Dotyk (przytrzymanie, pasek kolorów)"), prefs.hapticTouch) { prefs.hapticTouch = it }
        seek(tr("Gestures & touch strength", "Siła gestów i dotyku"), 0f, Haptics.MAX_MS.toFloat(), prefs.hapticMs.toFloat(), msFmt,
            onStop = { Haptics.gesture(this) }) { prefs.hapticMs = it.roundToInt() }
        hint(tr("Strength in ms, like in system settings. 0 ms = off.", "Siła w ms, jak w ustawieniach systemu. 0 ms = wyłączone."))

        header(tr("Look", "Wygląd"))
        seek(tr("Icon size", "Rozmiar ikon"), 40f, 76f, prefs.iconSizeDp, { "${it.roundToInt()} dp" }) { prefs.iconSizeDp = it }
        switch(tr("Labels under icons", "Nazwy pod ikonami"), prefs.labels) { prefs.labels = it }
        hint(tr(
            "In the app drawer, with many icons the launcher shrinks them (and hides labels) – pick a color at the bottom to see fewer.",
            "W szufladzie, gdy ikon jest dużo, launcher sam je zmniejsza (i chowa podpisy) – wybierz kolor na dole, żeby było ich mniej.",
        ))

        header(tr("App drawer", "Szuflada aplikacji"))
        seek(tr("Icon size in the drawer", "Rozmiar ikon w szufladzie"), 0.6f, 1.5f, prefs.drawerScale, { "${(it * 100).roundToInt()}%" }) { prefs.drawerScale = it }
        switch(tr("App suggestions (most used, after tapping search)", "Sugestie aplikacji (najczęściej używane po dotknięciu lupy)"), prefs.appSuggestions) { prefs.appSuggestions = it }
        switch(tr("Place new apps on the home screen", "Nowe aplikacje na pulpit"), prefs.newAppsToHome) { prefs.newAppsToHome = it }
        switch(tr("Animations in color categories", "Animacje w kategoriach kolorów"), prefs.colorAnimations) { prefs.colorAnimations = it }

        header(tr("Navigation gestures", "Gesty nawigacji"))
        if (!GestureService.needsOwnGestures(this)) hint(tr(
            "Your phone's own navigation gestures already work with Gravity – this section is optional and not needed.",
            "Systemowe gesty Twojego telefonu działają z Gravity – ta sekcja jest opcjonalna i niepotrzebna.",
        ))
        else if (prefs.gesturesSkipped && !GestureService.isOn(this)) button(tr("Set up gestures", "Skonfiguruj gesty")) {
            prefs.gesturesSkipped = false
            buildSetup()
            scrollV.smoothScrollTo(0, 0)
        }
        switch(tr("Gestures instead of 3 buttons", "Gesty zamiast 3 przycisków"), prefs.gestureNav) {
            prefs.gestureNav = it
            GestureService.instance?.refresh()
        }
        switch(tr("Gravity recent apps screen (instead of POCO)", "Ekran ostatnich aplikacji Gravity (zamiast POCO)"), prefs.ownRecents) { prefs.ownRecents = it }
        switch(tr("Instant recent apps (no window animations while open)", "Natychmiastowe ostatnie aplikacje (bez animacji okien, gdy są otwarte)"), prefs.instantRecents) { prefs.instantRecents = it }
        choice(
            tr("Recent apps cards", "Karty ostatnich aplikacji"),
            arrayOf(tr("Grid (POCO)", "Siatka (POCO)"), tr("Jelly", "Żelki"), tr("Spiral staircase 3D", "Spiralne schody 3D")),
            prefs.recentsStyle,
        ) { prefs.recentsStyle = it }
        val on = GestureService.isOn(this)
        val hide = GestureService.canHideButtons(this)
        hint(tr(
            "With a third-party launcher HyperOS forces 3 buttons, and its own gestures only work with the Xiaomi launcher. " +
                "Gravity has its own HyperOS-style gestures: from the left/right edge – back, up from the bottom – home, " +
                "up and hold – recent apps.\nStatus: " + (if (on) "on" else "off") +
                (if (hide) " · buttons hidden automatically" else " · buttons stay (no adb permission)") +
                "\nThe service does not read screen content – only thin strips along the edges.",
            "HyperOS przy innym launcherze wymusza 3 przyciski, a jego gesty działają tylko z launcherem Xiaomi. " +
                "Gravity ma własne gesty jak w HyperOS: od lewej/prawej krawędzi – wstecz, od dołu w górę – ekran główny, " +
                "w górę i przytrzymaj – ostatnie aplikacje.\nStan: " + (if (on) "włączone" else "wyłączone") +
                (if (hide) " · przyciski chowane automatycznie" else " · przyciski zostają (brak uprawnienia z adb)") +
                "\nUsługa nie odczytuje zawartości ekranu – tylko paski przy krawędziach.",
        ))
        button(tr("Turn gestures on/off (Accessibility → Gravity gestures)", "Włącz/wyłącz gesty (Ułatwienia dostępu → Gravity – gesty)")) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        header(tr("System", "System"))
        button(tr("Set as default home screen", "Ustaw jako domyślny ekran główny")) { requestHome() }
        button(tr("Change wallpaper", "Zmień tapetę")) { AppActions.changeWallpaper(this) }
        hint(tr(
            "Battery: sensors and physics run only while gravity mode or the drawer is visible. " +
                "When everything rests – only the accelerometer at ~15 Hz, no gyroscope, no drawing. " +
                "On the normal home screen, lock screen and in apps – no sensors at all.",
            "Oszczędzanie energii: czujniki i fizyka działają tylko, gdy widać tryb grawitacji albo szufladę. " +
                "Gdy wszystko leży – tylko akcelerometr ~15 Hz, bez żyroskopu i bez rysowania. " +
                "Na zwykłym pulpicie, na blokadzie i w aplikacjach – żadnych czujników.",
        ))

        button(tr("Quick guide", "Szybka instrukcja")) { startActivity(Intent(this, GuideActivity::class.java)) }
    }

    override fun onResume() {
        super.onResume()
        buildSetup()
    }

    // ------------------------------------------------------------------ pierwsze uruchomienie

    private fun isDefaultHome(): Boolean {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(i, 0)?.activityInfo?.packageName == packageName
    }

    /** lista kroków konfiguracji z aktualnym stanem; znika, gdy wszystko gotowe */
    private fun buildSetup() {
        setupBox.removeAllViews()
        val home = isDefaultHome()
        val gestures = GestureService.isOn(this)
        val buttons = GestureService.canHideButtons(this)
        // gesty Gravity (usługa ułatwień dostępu) są opcjonalne i proponowane tylko tam, gdzie telefon wymusza 3 przyciski
        val offerGestures = GestureService.needsOwnGestures(this) && !prefs.gesturesSkipped
        val gesturesDone = gestures && buttons
        if (home && (!offerGestures || gesturesDone)) return
        val main = col
        val mainOuter = outer
        col = setupBox
        outer = setupBox
        try {
            header(tr("Setup", "Konfiguracja"))
            fun step(done: Boolean, label: String, action: (() -> Unit)?) {
                if (done || action == null) hint((if (done) "✓  " else "•  ") + label)
                else button((if (done) "✓  " else "→  ") + label, action)
            }
            step(home, tr("Set Gravity as the default home screen", "Ustaw Gravity jako domyślny ekran główny")) { requestHome() }
            if (!offerGestures) return
            hint(tr(
                "Optional: gestures instead of the 3 buttons. This phone (Xiaomi/POCO/Redmi) shows only 3 buttons with any launcher " +
                    "other than its own. Gravity can bring gestures back with an accessibility service. Android warns about every such service " +
                    "because it could read the screen – Gravity does not: it only places thin touch strips along the edges and never reads content. " +
                    "Without it the launcher works fully, just with the 3 buttons.",
                "Opcjonalnie: gesty zamiast 3 przycisków. Ten telefon (Xiaomi/POCO/Redmi) przy innym launcherze niż własny pokazuje tylko 3 przyciski. " +
                    "Gravity może przywrócić gesty usługą ułatwień dostępu. Android ostrzega przy każdej takiej usłudze, bo mogłaby czytać ekran – " +
                    "Gravity tego nie robi: kładzie tylko cienkie paski dotyku przy krawędziach i nie odczytuje zawartości. " +
                    "Bez tego launcher działa w pełni, tylko z 3 przyciskami.",
            ))
            if (android.os.Build.VERSION.SDK_INT >= 33 && !gestures) hint(tr(
                "Android 13+: if the switch is greyed out, open App info → ⋮ → Allow restricted settings first.",
                "Android 13+: jeśli przełącznik jest wyszarzony, najpierw Informacje o aplikacji → ⋮ → Zezwól na ustawienia z ograniczeniami.",
            ))
            step(gestures, tr("Turn on gestures (Accessibility → Gravity gestures)", "Włącz gesty (Ułatwienia dostępu → Gravity – gesty)")) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            if (!buttons) {
                val cmd = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
                hint(tr(
                    "Hide the 3 buttons while gestures are on – run once from a computer (USB debugging):\n$cmd",
                    "Chowanie 3 przycisków, gdy gesty działają – uruchom raz z komputera (debugowanie USB):\n$cmd",
                ))
                button(tr("Copy the command", "Skopiuj polecenie")) {
                    getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd))
                    Toast.makeText(this, tr("Copied", "Skopiowano"), Toast.LENGTH_SHORT).show()
                }
            }
            if (!gesturesDone) button(tr("Not now – keep the 3 buttons", "Nie teraz – zostaw 3 przyciski")) {
                prefs.gesturesSkipped = true
                buildSetup()
            }
        } finally {
            col = main
            outer = mainOuter
        }
    }

    private fun pct(v: Float) = "${(v * 100).roundToInt()}%"

    private fun title(text: String) {
        outer.addView(Glass.title(TextView(this)).apply {
            this.text = text
            setPadding(dp(6), dp(20), 0, dp(4))
        })
    }

    /** nagłówek sekcji nad nową szklaną kartą; kolejne elementy trafiają do tej karty */
    private fun header(text: String) {
        outer.addView(Glass.header(TextView(this)).apply {
            this.text = text
            setPadding(dp(8), dp(22), 0, dp(8))
        })
        val card = Glass.card(this)
        outer.addView(card)
        col = card
    }

    /** wiersz z wyborem jednej z opcji (szklane menu) */
    private fun choice(label: String, options: Array<String>, value: Int, set: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = Glass.body(TextView(this)).apply { text = label; textSize = 15.5f }
        val valueTv = Glass.body(TextView(this)).apply {
            text = options.getOrElse(value) { options[0] }
            textSize = 14.5f
            setTextColor(Glass.ACCENT)
        }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueTv)
        row.setPadding(0, dp(14), 0, dp(14))
        row.setOnClickListener {
            GlassMenu(this).setTitle(label).setItems(options) { _, w ->
                valueTv.text = options[w]
                set(w)
            }.show()
        }
        col.addView(row)
    }

    private fun hint(text: String) {
        col.addView(Glass.body(TextView(this), dim = true).apply {
            this.text = text
            textSize = 13f
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(8), 0, dp(8))
        })
    }

    private val gMin = 0.002f   // 0,2% ziemskiej
    private val gMax = 1f       // 100%
    private val dead = 0.04f    // martwa strefa przy środku = 0

    private fun sliderToGravity(s: Float): Float {
        val a = abs(s)
        if (a < dead) return 0f
        val t = ((a - dead) / (1f - dead)).coerceIn(0f, 1f)
        val g = gMin * Math.pow((gMax / gMin).toDouble(), t.toDouble()).toFloat()
        return if (s < 0f) -g else g
    }

    private fun sliderToMotion(s: Float): Float {
        if (s < 0.03f) return 0f
        val t = ((s - 0.03f) / 0.97f).coerceIn(0f, 1f)
        return 0.01f * Math.pow(100.0, t.toDouble()).toFloat()
    }

    private fun motionToSlider(m: Float): Float {
        if (m < 0.005f) return 0f
        val t = (Math.log((m.coerceIn(0.01f, 1f) / 0.01f).toDouble()) / Math.log(100.0)).toFloat()
        return 0.03f + t * 0.97f
    }

    private fun gravityToSlider(g: Float): Float {
        val a = abs(g)
        if (a < gMin * 0.5f) return 0f
        val t = (Math.log((a.coerceIn(gMin, gMax) / gMin).toDouble()) / Math.log((gMax / gMin).toDouble())).toFloat()
        val s = dead + t * (1f - dead)
        return if (g < 0f) -s else s
    }

    private fun seek(
        label: String, min: Float, max: Float, value: Float, fmt: (Float) -> String,
        onStop: (() -> Unit)? = null, set: (Float) -> Unit,
    ) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val name = Glass.body(TextView(this)).apply { text = label; textSize = 15.5f }
        val valueTv = Glass.body(TextView(this), dim = true).apply { textSize = 14f; gravity = Gravity.END }
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueTv)
        row.setPadding(0, dp(10), 0, 0)
        col.addView(row)
        val start = (((value - min) / (max - min)) * 1000).roundToInt().coerceIn(0, 1000)
        val sb = Glass.seek(SeekBar(this))
        sb.max = 1000
        sb.progress = start
        valueTv.text = fmt(value)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = min + (max - min) * progress / 1000f
                valueTv.text = fmt(v)
                if (fromUser) set(v)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                onStop?.invoke()
            }
        })
        col.addView(sb)
    }

    private fun switch(label: String, value: Boolean, set: (Boolean) -> Unit) {
        col.addView(Glass.switch(Switch(this)).apply {
            text = label
            textSize = 15.5f
            isChecked = value
            setPadding(0, dp(12), 0, dp(12))
            setOnCheckedChangeListener { _, c -> set(c) }
        })
    }

    private fun button(label: String, onClick: () -> Unit) {
        col.addView(Glass.button(Button(this)).apply {
            text = label
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
            bottomMargin = dp(4)
        })
    }

    private fun requestHome() {
        if (android.os.Build.VERSION.SDK_INT >= 29) try {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                @Suppress("DEPRECATION")
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME)
                return
            }
            if (rm != null && rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                Toast.makeText(this, tr("Gravity Launcher is already the default home screen", "Gravity Launcher już jest domyślnym ekranem głównym"), Toast.LENGTH_SHORT).show()
                return
            }
        } catch (_: Throwable) {
        }
        openHomeSettings()
    }

    private fun openHomeSettings() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_HOME && resultCode != RESULT_OK) openHomeSettings()
    }

    companion object {
        private const val REQ_HOME = 7
    }

    override fun onDestroy() {
        OwnScreens.closed(this)
        super.onDestroy()
    }
}
