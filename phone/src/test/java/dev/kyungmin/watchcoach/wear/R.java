package dev.kyungmin.watchcoach.wear;

/**
 * The watch service runs inside phone tests (TwoDeviceSimulationTest) without the watch's resources: its real R
 * carries ids that mean something else in the phone's table. The stand-ins point to resources available in phone tests.
 */
public final class R {
    private R() {}

    public static final class drawable {
        public static final int ic_workout_notification =
                dev.kyungmin.watchcoach.phone.R.drawable.ic_workout_notification;
    }

    public static final class string {
        public static final int app_name = android.R.string.ok;
        public static final int watch_notif_channel = android.R.string.ok;
        public static final int watch_notif_working = android.R.string.ok;
        public static final int watch_ongoing_status = android.R.string.ok;
        public static final int watch_tempo_muted = android.R.string.ok;
        public static final int watch_tempo_rep = android.R.string.ok;
        public static final int watch_tempo_concentric = android.R.string.ok;
        public static final int watch_tempo_eccentric = android.R.string.ok;
        public static final int watch_tempo_slower = android.R.string.ok;
        public static final int watch_tempo_faster = android.R.string.ok;
        public static final int watch_tempo_alert = android.R.string.ok;
    }
}
