package dev.kyungmin.watchcoach.updates

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

class OtaInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val coordinator = OtaCoordinator.get(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) { coordinator.afterReplaced(); coordinator.recover(); return }
        val state = coordinator.store.local()?.takeIf { it.id == intent.getStringExtra("id") } ?: return
        val ctx = OtaLocale.wrap(context)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirmation = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirmation == null) {
                    coordinator.change(state.id) { it.copy(phase = OtaPhase.FAILED, message = ctx.getString(R.string.ota_err_no_confirm_screen)) }; return
                }
                coordinator.store.setStage(OtaStage.OS)
                coordinator.change(state.id) { it.copy(phase = OtaPhase.USER_ACTION_REQUIRED, message = ctx.getString(R.string.ota_msg_os_confirm_needed)) }
                if (!coordinator.showConfirmation(state.id, confirmation))
                    OtaNotifications.offer(context, confirmation, ctx.getString(R.string.ota_notif_offer_confirm))
            }
            PackageInstaller.STATUS_SUCCESS -> {
                coordinator.afterReplaced()
                val (code, _) = coordinator.installed()
                if (code >= state.targetCode) {
                    coordinator.change(state.id) { it.copy(phase = OtaPhase.INSTALLED, installedCode = code, message = ctx.getString(R.string.ota_msg_verified_installed)) }
                    coordinator.store.setSessionId(-1); OtaNotifications.clear(context)
                } else coordinator.change(state.id) { it.copy(phase = OtaPhase.INSTALLING, message = ctx.getString(R.string.ota_msg_version_reply_waiting)) }
            }
            else -> {
                coordinator.store.setSessionId(-1)
                coordinator.change(state.id) { it.copy(phase = OtaPhase.FAILED,
                    message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(300).ifBlank { ctx.getString(R.string.ota_err_cancelled_or_failed) }) }
            }
        }
    }
}
