package pl.gravity.launcher

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Kafelek w szybkich ustawieniach: przełącznik „gesty / 3 przyciski”.
 * Pasek z góry działa zawsze, nawet bez nawigacji – samo otwarcie panelu budzi Gravity, a ta przywraca
 * przyciski, jeśli usługa gestów nie działa. Dotknięcie przy wyłączonych gestach włącza je z powrotem.
 * Przytrzymanie otwiera ustawienia Gravity.
 */
class SafetyTile : TileService() {
    private fun gesturesOn() = GestureService.instance != null && Prefs(this).gestureNav

    override fun onStartListening() {
        super.onStartListening()
        val t = qsTile ?: return
        val on = gesturesOn()
        val state = if (on) tr("On", "Włączone") else tr("Buttons", "Przyciski")
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            t.label = tr("Gestures", "Gesty")
            t.subtitle = state
        } else {
            t.label = tr("Gestures: ", "Gesty: ") + state
        }
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }

    override fun onClick() {
        super.onClick()
        // MIUI potrafi dostarczyć jedno dotknięcie dwa razy – bez tego kafelek przełączałby się tam i z powrotem
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastClick < 700) return
        lastClick = now
        val p = Prefs(this)
        if (gesturesOn()) {
            // gesty -> 3 przyciski
            p.gestureNav = false
            GestureService.instance?.refresh()
        } else {
            // przyciski (albo awaria) -> gesty
            p.gestureNav = true
            GestureService.safetyCheck(this)
            GestureService.rebindIfDead(this, enableIfMissing = true)
            GestureService.instance?.refresh()
        }
        onStartListening()
    }

    companion object {
        private var lastClick = 0L
    }
}
