package dev.kyungmin.watchcoach.wear

import android.content.Context
import dev.kyungmin.watchcoach.core.DetectorCompatibility
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfile
import dev.kyungmin.watchcoach.core.WearSync

/** Which detector changes the phone said it knows. Kept, because a set can start before the first heartbeat. */
internal object PhoneDetectorSupport {
    private const val KEY = "phoneDetectors"
    private fun prefs(context: Context) = context.getSharedPreferences("phone-detector-support", Context.MODE_PRIVATE)

    /** Every phone heartbeat decides again, so a phone put back to an older app withdraws what it no longer knows. */
    fun onHeartbeat(context: Context, payload: String) {
        val reads = WearSync.phoneDetectors(payload) ?: return
        if (reads != reads(context)) prefs(context).edit().putStringSet(KEY, reads).apply()
    }

    fun profile(context: Context, profile: ExerciseTrackingProfile) = DetectorCompatibility.forPhone(profile, reads(context))

    private fun reads(context: Context): Set<String> = prefs(context).getStringSet(KEY, null).orEmpty()
}
