package dev.kyungmin.watchcoach.updates

import android.content.Context
import org.json.JSONObject

/** The two answers of "install" that mean nothing was started. */
object OtaMessages {
    fun checkFirst(context: Context): String = OtaLocale.wrap(context).getString(R.string.ota_check_first)
    fun nothingToInstall(context: Context): String = OtaLocale.wrap(context).getString(R.string.ota_nothing_to_install)
    fun isRefusal(context: Context, message: String?): Boolean =
        message != null && (message == checkFirst(context) || message == nothingToInstall(context))
}

enum class OtaRole { PHONE, WATCH }
enum class OtaPhase { QUEUED, CHECKING, DOWNLOADING, READY, UP_TO_DATE, USER_ACTION_REQUIRED, INSTALLING, INSTALLED, FAILED }
enum class OtaOperation { CHECK, INSTALL, STATUS }

data class OtaCommand(val id: String, val senderInstance: String, val sequence: Long,
    val operation: OtaOperation, val targetInstance: String = "", val versionCode: Long = 0L, val sha256: String = "") {
    init {
        require(id.matches(OTA_ID) && senderInstance.matches(OTA_ID) && sequence > 0)
        require(targetInstance.isEmpty() || targetInstance.matches(OTA_ID))
        if (operation == OtaOperation.INSTALL) require(targetInstance.isNotEmpty() && versionCode > 0 && sha256.matches(OTA_HASH))
    }
    fun encode() = JSONObject().put("format", 1).put("id", id).put("sender", senderInstance).put("sequence", sequence)
        .put("operation", operation.name).put("target", targetInstance).put("versionCode", versionCode).put("sha256", sha256).toString()
    companion object {
        fun decode(text: String): OtaCommand {
            require(text.length <= 4096)
            val j = JSONObject(text); require(j.getInt("format") == 1)
            return OtaCommand(j.getString("id"), j.getString("sender"), j.getLong("sequence"),
                OtaOperation.valueOf(j.getString("operation")), j.optString("target"), j.optLong("versionCode"), j.optString("sha256"))
        }
    }
}

data class OtaDeviceState(val id: String, val instance: String, val revision: Long, val commandSequence: Long,
    val phase: OtaPhase, val installedCode: Long, val installedName: String, val targetCode: Long = 0,
    val targetName: String = "", val sha256: String = "", val progress: Int = 0, val message: String = "") {
    init {
        require(id.matches(OTA_ID) && instance.matches(OTA_ID) && revision > 0 && commandSequence > 0)
        require(installedCode >= 0 && targetCode >= 0 && progress in 0..100)
        require(installedName.length <= 100 && targetName.length <= 100 && message.length <= 500)
        require(sha256.isEmpty() || sha256.matches(OTA_HASH))
        if (phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED, OtaPhase.INSTALLING, OtaPhase.INSTALLED)) {
            require(targetCode > 0 && sha256.matches(OTA_HASH))
        }
        if (phase == OtaPhase.INSTALLED) require(installedCode >= targetCode)
        if (phase == OtaPhase.UP_TO_DATE) require(targetCode > 0 && installedCode >= targetCode)
    }
    fun encode() = JSONObject().put("format", 1).put("id", id).put("instance", instance).put("revision", revision)
        .put("commandSequence", commandSequence).put("phase", phase.name).put("installedCode", installedCode)
        .put("installedName", installedName).put("targetCode", targetCode).put("targetName", targetName)
        .put("sha256", sha256).put("progress", progress).put("message", message).toString()
    companion object {
        fun decode(text: String): OtaDeviceState {
            require(text.length <= 8192)
            val j = JSONObject(text); require(j.getInt("format") == 1)
            return OtaDeviceState(j.getString("id"), j.getString("instance"), j.getLong("revision"), j.getLong("commandSequence"),
                OtaPhase.valueOf(j.getString("phase")), j.getLong("installedCode"), j.getString("installedName"),
                j.optLong("targetCode"), j.optString("targetName"), j.optString("sha256"), j.optInt("progress"), j.optString("message"))
        }
    }
}

/** The install stages after a tap, local to one device. */
object OtaStage {
    const val NONE = ""
    /** Waiting for the watch to take the install request before this phone is replaced. */
    const val PEER = "PEER"
    /** The staged session is being committed. */
    const val COMMIT = "COMMIT"
    /** The operating system is asking the user to confirm. */
    const val OS = "OS"
    /** Committed; the system is verifying and replacing the app. */
    const val RUN = "RUN"
}

/** "This app was replaced by [to]" for the first screen after an update. */
data class OtaNotice(val from: String, val to: String, val atMs: Long)

internal val OTA_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,159}")
internal val OTA_HASH = Regex("[a-f0-9]{64}")

data class OtaUi(val message: String, val busy: Boolean, val readyToInstall: Boolean, val card: OtaCard? = null)

enum class OtaRowKind { IDLE, WORKING, READY, DONE, FAIL }
/** One device's line of the update card: "폰" or "워치", its status, and a 0..1 [progress] when one is known. */
data class OtaRow(
    val device: String,
    val text: String,
    val kind: OtaRowKind,
    val progress: Float? = null,
    val installing: Boolean = false,
    val installed: Boolean = false,
)
enum class OtaAction { CHECK, INSTALL, WORKING, RETRY }
/**
 * What the menu's update card shows. The card always has the same two rows and one button, so nothing moves while the
 * state changes; [watch] is null only when no watch is expected.
 */
data class OtaCard(val headline: String, val phone: OtaRow, val watch: OtaRow?, val action: OtaAction, val actionLabel: String)

object OtaPresentation {
    private fun phaseRow(ctx: Context, device: String, s: OtaDeviceState?): OtaRow = when (s?.phase) {
        null -> OtaRow(device, ctx.getString(R.string.ota_row_waiting_reply), OtaRowKind.IDLE)
        OtaPhase.QUEUED -> OtaRow(device, ctx.getString(R.string.ota_row_queued), OtaRowKind.WORKING)
        OtaPhase.CHECKING -> OtaRow(device, ctx.getString(R.string.ota_row_checking), OtaRowKind.WORKING)
        OtaPhase.DOWNLOADING -> OtaRow(device, ctx.getString(R.string.ota_row_downloading, s.progress), OtaRowKind.WORKING, s.progress / 100f)
        OtaPhase.READY -> OtaRow(device, ctx.getString(R.string.ota_row_ready, s.targetName), OtaRowKind.READY)
        OtaPhase.UP_TO_DATE -> OtaRow(device, ctx.getString(R.string.ota_row_up_to_date, s.installedName), OtaRowKind.DONE)
        OtaPhase.USER_ACTION_REQUIRED -> OtaRow(device, ctx.getString(R.string.ota_row_ready, s.targetName), OtaRowKind.READY)
        OtaPhase.INSTALLING -> OtaRow(device, ctx.getString(R.string.ota_row_installing), OtaRowKind.WORKING, installing = true)
        OtaPhase.INSTALLED -> OtaRow(device, ctx.getString(R.string.ota_row_installed, s.installedName), OtaRowKind.DONE, installed = true)
        OtaPhase.FAILED -> OtaRow(device, ctx.getString(R.string.ota_row_failed, s.message.take(40)), OtaRowKind.FAIL)
    }

    /** The card for the menu. [stage] and [installProgress] are this device's own, set by the tap ([OtaStage]). */
    fun card(context: Context, local: OtaDeviceState?, peer: OtaDeviceState?, peerExpected: Boolean, waitingForPeer: Boolean,
        stage: String, installProgress: Int): OtaCard {
        val ctx = OtaLocale.wrap(context)
        val phoneLabel = ctx.getString(R.string.ota_device_phone)
        val watchLabel = ctx.getString(R.string.ota_device_watch)
        val phone = when (stage) {
            OtaStage.PEER -> OtaRow(phoneLabel, ctx.getString(R.string.ota_stage_peer), OtaRowKind.WORKING, installing = true)
            OtaStage.COMMIT -> OtaRow(phoneLabel, ctx.getString(R.string.ota_stage_commit), OtaRowKind.WORKING, installing = true)
            OtaStage.OS -> OtaRow(phoneLabel, ctx.getString(R.string.ota_stage_os), OtaRowKind.WORKING, installing = true)
            OtaStage.RUN -> OtaRow(phoneLabel, ctx.getString(R.string.ota_row_installing), OtaRowKind.WORKING, installProgress.takeIf { it > 0 }?.div(100f), installing = true)
            else -> phaseRow(ctx, phoneLabel, local)
        }
        val watch = if (!peerExpected) null else when {
            waitingForPeer -> OtaRow(watchLabel, ctx.getString(R.string.ota_watch_requesting), OtaRowKind.WORKING, installing = true)
            peer?.phase == OtaPhase.USER_ACTION_REQUIRED -> OtaRow(watchLabel, ctx.getString(R.string.ota_watch_confirm_on_watch), OtaRowKind.WORKING, installing = true)
            else -> phaseRow(ctx, watchLabel, peer)
        }
        val rows = listOfNotNull(phone, watch)
        val working = rows.any { it.kind == OtaRowKind.WORKING }
        // This device's own install is never blocked by the other one: a watch waiting for its confirmation, or a request the
        // watch has not acknowledged yet, must not keep a ready phone on "installing" forever.
        val ownReady = stage == OtaStage.NONE && (local?.phase == OtaPhase.READY || local?.phase == OtaPhase.USER_ACTION_REQUIRED)
        val installing = !ownReady && (waitingForPeer || stage != OtaStage.NONE ||
            rows.any { it.kind == OtaRowKind.WORKING && it.installing })
        val ready = rows.any { it.kind == OtaRowKind.READY }
        val failed = rows.any { it.kind == OtaRowKind.FAIL }
        val target = (local?.targetName?.takeIf { it.isNotBlank() } ?: peer?.targetName).orEmpty()
        val (action, label) = when {
            working && installing -> OtaAction.WORKING to ctx.getString(R.string.ota_action_installing)
            ready -> OtaAction.INSTALL to ctx.getString(R.string.ota_action_install)
            working -> OtaAction.WORKING to ctx.getString(R.string.ota_action_checking)
            failed -> OtaAction.RETRY to ctx.getString(R.string.ota_action_retry)
            else -> OtaAction.CHECK to ctx.getString(R.string.ota_action_check)
        }
        val headline = when {
            working && installing -> ctx.getString(R.string.ota_headline_installing)
            ready -> if (target.isNotEmpty()) ctx.getString(R.string.ota_headline_ready_version, target) else ctx.getString(R.string.ota_headline_ready)
            working -> ctx.getString(R.string.ota_headline_checking)
            failed -> ctx.getString(R.string.ota_headline_failed)
            rows.all { it.kind == OtaRowKind.DONE } && rows.any { it.installed } -> ctx.getString(R.string.ota_headline_installed)
            rows.all { it.kind == OtaRowKind.DONE } -> ctx.getString(R.string.ota_headline_up_to_date)
            else -> ctx.getString(R.string.ota_headline_idle)
        }
        return OtaCard(headline, phone, watch, action, label)
    }

    fun summarize(context: Context, local: OtaDeviceState?, peer: OtaDeviceState?, peerExpected: Boolean, awaitingAcceptance: Boolean): OtaUi {
        val ctx = OtaLocale.wrap(context)
        fun label(s: OtaDeviceState?) = when (s?.phase) {
            null -> ctx.getString(R.string.ota_sum_waiting_reply)
            OtaPhase.READY -> ctx.getString(R.string.ota_row_ready, s.targetName)
            OtaPhase.UP_TO_DATE -> ctx.getString(R.string.ota_sum_up_to_date, s.installedName)
            OtaPhase.INSTALLED -> ctx.getString(R.string.ota_sum_installed, s.installedName)
            OtaPhase.USER_ACTION_REQUIRED -> ctx.getString(R.string.ota_sum_user_action)
            OtaPhase.INSTALLING -> ctx.getString(R.string.ota_sum_installing)
            OtaPhase.DOWNLOADING -> ctx.getString(R.string.ota_row_downloading, s.progress)
            OtaPhase.QUEUED -> ctx.getString(R.string.ota_sum_queued)
            OtaPhase.CHECKING -> ctx.getString(R.string.ota_sum_checking)
            OtaPhase.FAILED -> ctx.getString(R.string.ota_row_failed, s.message)
        }
        val message = if (peerExpected) ctx.getString(R.string.ota_sum_both_devices, label(local), label(peer)) else label(local)
        val working = local?.phase in setOf(OtaPhase.QUEUED, OtaPhase.CHECKING, OtaPhase.DOWNLOADING) ||
            peer?.phase in setOf(OtaPhase.QUEUED, OtaPhase.CHECKING, OtaPhase.DOWNLOADING)
        val ready = !awaitingAcceptance && (local?.phase == OtaPhase.READY || peer?.phase == OtaPhase.READY ||
            local?.phase == OtaPhase.USER_ACTION_REQUIRED || peer?.phase == OtaPhase.USER_ACTION_REQUIRED)
        return OtaUi(if (awaitingAcceptance) ctx.getString(R.string.ota_sum_awaiting_watch, message) else message, awaitingAcceptance || (working && !ready), ready)
    }
}
