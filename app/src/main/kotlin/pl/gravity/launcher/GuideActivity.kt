package pl.gravity.launcher

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Szybka instrukcja: pokazywana przy pierwszym uruchomieniu, potem z przycisku na dole ustawień.
 * Mówi wprost, co jest wymagane (tylko domyślny ekran główny), a co opcjonalne (gesty na Xiaomi).
 */
class GuideActivity : Activity() {

    private lateinit var col: LinearLayout      // bieżąca karta
    private lateinit var outer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OwnScreens.opened(this)
        Glass.setupWindow(this)
        val scroll = ScrollView(this)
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
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        outer.removeAllViews()
        col = outer
        title(tr("Quick guide", "Szybka instrukcja"))

        header(tr("Start", "Na początek"))
        val home = isDefaultHome()
        text(
            (if (home) "✓  " else "") +
                tr("Set Gravity as the default home screen – the only required step. No other permissions are needed.",
                    "Ustaw Gravity jako domyślny ekran główny – to jedyny wymagany krok. Inne uprawnienia nie są potrzebne."),
        )
        if (!home) button(tr("Set as default home screen", "Ustaw jako domyślny ekran główny")) { requestHome() }

        header(tr("Home screen", "Pulpit"))
        text(tr(
            "• Swipe up – app drawer (a basket with gravity). Colors and search at the bottom.\n" +
                "• Swipe down on the left – notifications, on the right – control center. Sideways – next page.\n" +
                "• Long-press an empty spot – add apps, widget, new page, wallpaper.\n" +
                "• Long-press an icon and move – rearrange. Long-press and release – menu.\n" +
                "• Arrow button – gravity mode: icons fall with the phone's tilt; tap again – they go back.\n" +
                "• Settings – the gear at the top of the app drawer.",
            "• Przesuń w górę – szuflada aplikacji (kosz z grawitacją). Na dole kolory i lupa.\n" +
                "• Przesuń w dół z lewej – powiadomienia, z prawej – centrum sterowania. W bok – kolejny pulpit.\n" +
                "• Przytrzymaj puste miejsce – dodaj aplikacje, widżet, nowy pulpit, tapeta.\n" +
                "• Przytrzymaj ikonę i przesuń – przenieś. Przytrzymaj i puść – menu.\n" +
                "• Przycisk ze strzałką – tryb grawitacji: ikony spadają zgodnie z pochyleniem telefonu; drugi raz – wracają.\n" +
                "• Ustawienia – zębatka u góry szuflady aplikacji.",
        ))

        header(tr("Navigation gestures", "Gesty nawigacji"))
        if (!GestureService.needsOwnGestures(this)) {
            text(tr(
                "Your phone's own navigation gestures (back, home, recent apps) work with Gravity – nothing to set up.",
                "Systemowe gesty Twojego telefonu (wstecz, ekran główny, ostatnie aplikacje) działają z Gravity – nic nie trzeba ustawiać.",
            ))
        } else {
            val on = GestureService.isOn(this)
            text(tr(
                "Xiaomi/POCO/Redmi turn off their own gestures and show 3 buttons with any launcher other than their own. " +
                    "This is a system restriction – other launchers have it too.\n\n" +
                    "Optional: Gravity can bring gestures back – from the left/right edge = back, swipe up = home, swipe up and hold = recent apps. " +
                    "Android allows this only through an accessibility service, so it shows a warning that such a service could read the screen. " +
                    "Gravity does not read anything: it only places thin touch strips along the edges.\n\n" +
                    "Without it the launcher works fully, just with the 3 buttons. You can switch back to buttons at any time " +
                    "(also with the \"Gestures\" tile in quick settings).",
                "Xiaomi/POCO/Redmi przy innym launcherze niż własny wyłączają swoje gesty i pokazują 3 przyciski. " +
                    "To ograniczenie systemu – inne launchery też je mają.\n\n" +
                    "Opcjonalnie: Gravity może przywrócić gesty – od lewej/prawej krawędzi = wstecz, w górę = ekran główny, w górę i przytrzymaj = ostatnie aplikacje. " +
                    "Android pozwala na to tylko przez usługę ułatwień dostępu, dlatego pokazuje ostrzeżenie, że taka usługa mogłaby czytać ekran. " +
                    "Gravity niczego nie czyta: kładzie tylko cienkie paski dotyku przy krawędziach.\n\n" +
                    "Bez tego launcher działa w pełni, tylko z 3 przyciskami. Do przycisków można wrócić w każdej chwili " +
                    "(także kafelkiem „Gesty” w szybkich ustawieniach).",
            ))
            if (on) text("✓  " + tr("Gravity gestures are on.", "Gesty Gravity są włączone."))
            else button(tr("Set up gestures (optional)", "Skonfiguruj gesty (opcjonalnie)")) {
                Prefs(this).gesturesSkipped = false
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        }

        button(tr("Got it", "Rozumiem")) { finish() }
    }

    private fun isDefaultHome(): Boolean {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.resolveActivity(i, 0)?.activityInfo?.packageName == packageName
    }

    private fun requestHome() {
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                @Suppress("DEPRECATION")
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME)
                return
            }
        }
        openHomeSettings()
    }

    private fun openHomeSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_HOME && resultCode != RESULT_OK && !isDefaultHome()) openHomeSettings()
    }

    private fun title(t: String) = outer.addView(Glass.title(TextView(this)).apply {
        text = t
        setPadding(dp(6), dp(20), 0, dp(4))
    })

    /** nagłówek nad nową szklaną kartą; tekst i przyciski trafiają do tej karty */
    private fun header(t: String) {
        outer.addView(Glass.header(TextView(this)).apply {
            text = t
            setPadding(dp(8), dp(22), 0, dp(8))
        })
        col = Glass.card(this).also { outer.addView(it) }
    }

    private fun text(t: String) = col.addView(Glass.body(TextView(this), dim = true).apply {
        text = t
        textSize = 14f
        setLineSpacing(0f, 1.25f)
        setPadding(0, dp(8), 0, dp(8))
    })

    private fun button(label: String, onClick: () -> Unit) {
        col.addView(Glass.button(Button(this)).apply {
            text = label
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
            bottomMargin = dp(4)
        })
    }

    companion object {
        private const val REQ_HOME = 8
    }

    override fun onDestroy() {
        OwnScreens.closed(this)
        super.onDestroy()
    }
}
