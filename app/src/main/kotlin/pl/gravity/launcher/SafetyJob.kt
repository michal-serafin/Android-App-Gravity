package pl.gravity.launcher

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Ostatnia linia obrony: co ~15 min system budzi proces Gravity. Jeśli usługa gestów nie działa,
 * a przyciski są schowane, przywróć je (i animacje okien). Uruchomienie procesu samo w sobie
 * odpala też bezpiecznik w LauncherApp.onCreate.
 */
class SafetyJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        GestureService.rebindIfDead(this)
        // zadanie trwa, aż bezpiecznik naprawdę sprawdzi ustawienie (2,5 s) – inaczej system mógłby
        // zamrozić/ubić proces wcześniej i przyciski nie wróciłyby
        GestureService.safetyCheck(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters?) = false

    companion object {
        private const val ID = 4242

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(
                JobInfo.Builder(ID, ComponentName(ctx, SafetyJob::class.java))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(false)
                    .build()
            )
        }
    }
}
