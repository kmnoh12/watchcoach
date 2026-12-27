package dev.kyungmin.watchcoach.phone

import android.app.Application
import dev.kyungmin.watchcoach.updates.*

class WatchCoachApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ExerciseDefaults.poundSteps = WorkoutUnitStore(this).defaultUnitIsPounds()
        // Before anything reads app data: a restore the process did not survive is undone.
        runCatching { UserBackup(this).recoverInterrupted() }
            .onFailure { android.util.Log.e("WatchCoach", "Interrupted restore not undone yet", it) }
        // First, while a new install still has no data of its own.
        runCatching { StarterRoutines.seedIfFreshInstall(this) }
            .onFailure { android.util.Log.e("WatchCoach", "Starter routines were not written", it) }
        AppTheme.install(this)
        LocalExitDiagnostics.install(this)
        WorkoutLaunchRecovery(this).recover().onFailure {
            android.util.Log.e("WatchCoachEvent", "Workout launch cleanup deferred", it)
        }
        val profiles = UserProfileStore(this)
        runCatching { profiles.migrate() }.onFailure {
            android.util.Log.e("WatchCoach", "Local profile migration failed; original personal facts retained", it)
        }
        runCatching { profiles.removeRetiredConnectionData() }.onFailure {
            android.util.Log.e("WatchCoach", "Retired connection cleanup will retry on next launch", it)
        }
        OtaLocale.wrapper = { AppLanguage.wrap(it) }
        tellWatchNewLanguage()
        // The watch listener does this too, but it never runs on a phone without a watch.
        kotlin.concurrent.thread(isDaemon = true, name = "watchcoach-record-recovery") {
            runCatching { FinishedWorkoutStore(this).let { if (it.hasInterrupted()) it.replay() } }
                .onFailure { android.util.Log.e("WatchCoachEvent", "workout recording recovery failed", it) }
            runCatching { DeletedWorkoutData(this).removePending() }
                .onFailure { android.util.Log.w("WatchCoachEvent", "deleted workout data kept until the next start", it) }
        }
        kotlin.concurrent.thread(isDaemon = true, name = "watchcoach-heart-rate-migration") {
            runCatching { WorkoutVitalsStore(this).migrate() }
                .onFailure { android.util.Log.w("WatchCoachEvent", "Heart-rate migration deferred", it) }
        }
        OtaCoordinator.initialize(this, OtaConfig(OtaRole.PHONE, BuildConfig.UPDATE_MANIFEST_URL))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppTheme.onSystemChanged(this, newConfig)
        tellWatchNewLanguage()
    }

    /** A language changed in Android settings reaches the watch without waiting for a workout heartbeat. */
    private fun tellWatchNewLanguage() {
        if (AppLanguage.languageChangedSinceLastCheck(this)) runCatching { PhoneWearBridge(this).sendHeartbeat() }
    }
}
