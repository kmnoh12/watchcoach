package dev.kyungmin.watchcoach.updates

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import androidx.work.*
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.Executors

data class OtaConfig(val role: OtaRole, val manifestUrl: String)

/** App-scoped and backed by preferences/WorkManager/DataItems, rather than an Activity-owned thread. */
class OtaCoordinator private constructor(private val context: Context, val config: OtaConfig, private val link: OtaLink,
    private val schedule: ((String) -> Unit)?) {
    val store = OtaStore(context)
    private val main = Handler(Looper.getMainLooper())
    private val observers = linkedSetOf<(OtaUi) -> Unit>()
    private var foreground = WeakReference<Activity>(null)
    private var openingInstaller = false
    private val installExecutor = Executors.newSingleThreadExecutor()
    /** The platform reports how far the committed session is; the card's bar follows it. */
    private val sessionCallback = object : PackageInstaller.SessionCallback() {
        override fun onCreated(sessionId: Int) {}
        override fun onBadgingChanged(sessionId: Int) {}
        override fun onActiveChanged(sessionId: Int, active: Boolean) {}
        override fun onFinished(sessionId: Int, success: Boolean) {}
        override fun onProgressChanged(sessionId: Int, progress: Float) {
            if (sessionId != store.sessionId() || store.stage() == OtaStage.NONE) return
            store.setInstallProgress((progress * 100).toInt()); emit()
        }
    }
    init { runCatching { context.packageManager.packageInstaller.registerSessionCallback(sessionCallback, main) } }
    /** If the watch does not take the request within this time, the phone installs anyway; the request stays stored and is re-sent. */
    private var peerArmed = false
    private var staleChecked = false
    private fun armPeerTimeout() { main.removeCallbacks(peerTimeout); main.postDelayed(peerTimeout, PEER_WAIT_MS); peerArmed = true }
    private fun disarmPeerTimeout() { main.removeCallbacks(peerTimeout); peerArmed = false }
    private val peerTimeout = Runnable {
        peerArmed = false
        if (store.waitingForPeer() && store.stage() == OtaStage.PEER) {
            store.waitForPeer(false); store.setStage(OtaStage.COMMIT); openInstaller(); emit()
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            recover()
            synchronized(observers) { if (observers.isNotEmpty()) main.postDelayed(this, 5_000L) }
        }
    }
    fun installed(): Pair<Long, String> {
        @Suppress("DEPRECATION") val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return info.longVersionCode to info.versionName.orEmpty()
    }
    private fun str(id: Int): String = OtaLocale.wrap(context).getString(id)
    fun ui(): OtaUi {
        if (store.local() == null) return OtaUi(str(if (config.role == OtaRole.WATCH) R.string.ota_idle_watch else R.string.ota_idle_phone), false, false)
        val peerExpected = config.role == OtaRole.PHONE && store.command() != null
        val command = store.command()
        val awaitingPeer = store.waitingForPeer() || (command?.operation == OtaOperation.INSTALL &&
            (store.peer()?.commandSequence ?: 0L) < command.sequence)
        val summary = OtaPresentation.summarize(context, store.local(), store.peer(), peerExpected, awaitingPeer)
        val card = OtaPresentation.card(context, store.local(), store.peer(), peerExpected, awaitingPeer,
            store.stage(), store.installProgress())
        val installing = store.stage() != OtaStage.NONE || store.local()?.phase == OtaPhase.INSTALLING ||
            store.peer()?.phase == OtaPhase.INSTALLING
        // The phone's own staged update can always be installed, whatever the watch is doing (see OtaPresentation.card).
        val ownReady = config.role == OtaRole.PHONE && store.stage() == OtaStage.NONE &&
            (store.local()?.phase == OtaPhase.READY || store.local()?.phase == OtaPhase.USER_ACTION_REQUIRED)
        return summary.copy(busy = (summary.busy || installing) && !ownReady,
            readyToInstall = ownReady || (summary.readyToInstall && !installing), card = card)
    }
    fun observe(observer: (OtaUi) -> Unit): () -> Unit {
        synchronized(observers) { observers.add(observer) }
        main.post { observer(ui()) }
        main.removeCallbacks(poll); main.postDelayed(poll, 5_000L)
        return { synchronized(observers) { observers.remove(observer); if (observers.isEmpty()) main.removeCallbacks(poll) } }
    }
    fun attach(activity: Activity) {
        foreground = WeakReference(activity)
        recover()
        if (store.local()?.phase == OtaPhase.USER_ACTION_REQUIRED && store.sessionId() < 0 && config.role == OtaRole.WATCH) openInstaller()
    }
    fun detach(activity: Activity) { if (foreground.get() === activity) foreground.clear() }
    private fun emit() = main.post { synchronized(observers) { observers.toList() }.forEach { it(ui()) } }
    fun checkBoth() {
        require(config.role == OtaRole.PHONE)
        if (ui().busy) return
        val id = UUID.randomUUID().toString()
        val command = OtaCommand(id, store.instance(), store.nextSequence(), OtaOperation.CHECK)
        val (code, name) = installed()
        OtaInstaller.discardStaged(context, store)
        store.begin(command, OtaDeviceState(id, store.instance(), 1, command.sequence, OtaPhase.QUEUED, code, name))
        link.command(command); enqueue(id); emit()
    }
    fun installBoth(activity: Activity): String? {
        require(config.role == OtaRole.PHONE)
        foreground = WeakReference(activity)
        val peer = store.peer()
        val selfReady = store.local()?.phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED)
        if (peer?.phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED)) {
            val old = store.command() ?: return OtaMessages.checkFirst(context)
            val command = OtaCommand(old.id, store.instance(), store.nextSequence(), OtaOperation.INSTALL,
                peer!!.instance, peer.targetCode, peer.sha256)
            store.saveCommand(command); store.waitForPeer(selfReady)
            store.setStage(if (selfReady) OtaStage.PEER else OtaStage.NONE)
            link.command(command); emit()
            if (selfReady) armPeerTimeout()
            return str(R.string.ota_watch_request_saved)
        }
        if (selfReady) { store.setStage(OtaStage.COMMIT); openInstaller(); emit(); return str(R.string.ota_phone_install_started) }
        return OtaMessages.nothingToInstall(context)
    }
    fun receive(path: String, text: String, node: String) {
        if (path == OtaDataLayer.COMMAND_PATH && config.role == OtaRole.WATCH) {
            val command = OtaCommand.decode(text)
            if (command.targetInstance.isNotEmpty() && command.targetInstance != store.instance()) return
            if (!store.receiveCommand(command)) {
                store.local()?.let(link::state)
                return
            }
            when (command.operation) {
                OtaOperation.CHECK -> {
                    val (code, name) = installed()
                    OtaInstaller.discardStaged(context, store)
                    store.begin(command, OtaDeviceState(command.id, store.instance(), 1, command.sequence, OtaPhase.QUEUED, code, name))
                    link.state(requireNotNull(store.local())); enqueue(command.id)
                }
                OtaOperation.INSTALL -> {
                    val current = store.local() ?: return
                    require(current.id == command.id && current.targetCode == command.versionCode && current.sha256 == command.sha256)
                    if (current.phase == OtaPhase.INSTALLED) { link.state(current); return }
                    require(current.phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED, OtaPhase.INSTALLING))
                    store.saveCommand(command)
                    change(command.id) { it.copy(commandSequence = command.sequence, phase = OtaPhase.USER_ACTION_REQUIRED,
                        message = str(R.string.ota_msg_watch_requested)) }
                    main.post { openInstaller(allowExistingSession = true) }
                }
                OtaOperation.STATUS -> recover()
            }
            emit()
        } else if (path == OtaDataLayer.STATE_PATH && config.role == OtaRole.PHONE) {
            val state = OtaDeviceState.decode(text)
            if (!store.acceptPeer(state, node)) return
            val command = store.command()
            if (store.waitingForPeer() && command?.operation == OtaOperation.INSTALL && state.commandSequence == command.sequence &&
                state.phase in setOf(OtaPhase.USER_ACTION_REQUIRED, OtaPhase.INSTALLING, OtaPhase.INSTALLED)) {
                disarmPeerTimeout()
                store.waitForPeer(false); store.setStage(OtaStage.COMMIT); main.post { openInstaller() }
            }
            if (store.waitingForPeer() && command?.sequence == state.commandSequence && state.phase == OtaPhase.FAILED) {
                disarmPeerTimeout()
                store.waitForPeer(false); store.setStage(OtaStage.NONE)
            }
            emit()
        }
    }
    fun change(id: String, mutate: (OtaDeviceState) -> OtaDeviceState): OtaDeviceState? = synchronized(this) {
        val previous = store.local()?.takeIf { it.id == id } ?: return null
        val (code, name) = installed()
        val next = mutate(previous).copy(revision = previous.revision + 1, installedCode = code, installedName = name)
        if (!store.saveLocal(next)) return null
        // The tap's stages end with the transaction; they are never carried into the next check.
        if (next.phase in setOf(OtaPhase.INSTALLED, OtaPhase.FAILED, OtaPhase.UP_TO_DATE)) { store.setStage(OtaStage.NONE); store.setInstallProgress(0) }
        if (config.role == OtaRole.WATCH) link.state(next)
        emit(); next
    }
    fun recover() {
        val local = store.local()
        if (local != null) {
            val (code, _) = installed()
            if (local.targetCode > 0 && code >= local.targetCode && local.phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED, OtaPhase.INSTALLING)) {
                afterReplaced()
                change(local.id) { it.copy(phase = OtaPhase.INSTALLED, installedCode = code, message = str(R.string.ota_msg_verified_installed)) }
                store.waitForPeer(false)
            }
            dropStaleInstall()
            if (local.phase in setOf(OtaPhase.QUEUED, OtaPhase.CHECKING, OtaPhase.DOWNLOADING)) enqueue(local.id)
            if (config.role == OtaRole.WATCH) store.local()?.let(link::state)
        }
        if (config.role == OtaRole.PHONE) store.command()?.let(link::command)
        link.recover(::receive)
    }
    /**
     * The tap's stages and the 8 s peer timer live in memory and preferences, so a force-stop (or a killed process) leaves
     * them behind with nothing left to end them: the card would spin on "설치 중" for good. Once per process, a stage whose
     * install session no longer exists is dropped, an install that never finished goes back to "ready", and a phone that was
     * waiting for the watch's answer gets its timer again.
     */
    private fun dropStaleInstall() {
        val stage = store.stage()
        if (config.role == OtaRole.PHONE && store.waitingForPeer() && stage == OtaStage.PEER && !peerArmed) armPeerTimeout()
        if (staleChecked) return
        staleChecked = true
        if (stage == OtaStage.NONE || stage == OtaStage.PEER || openingInstaller) return
        val session = store.sessionId()
        val alive = session >= 0 && runCatching { context.packageManager.packageInstaller.getSessionInfo(session) != null }.getOrDefault(false)
        if (alive) return
        store.setStage(OtaStage.NONE); store.setInstallProgress(0); store.setSessionId(-1)
        val local = store.local() ?: return
        if (local.phase == OtaPhase.INSTALLING && installed().first < local.targetCode)
            change(local.id) { it.copy(phase = OtaPhase.READY, message = str(R.string.ota_msg_interrupted_retry)) }
        emit()
    }
    private fun enqueue(id: String) {
        if (schedule != null) { schedule.invoke(id); return }
        val request = OneTimeWorkRequestBuilder<OtaDownloadWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
        WorkManager.getInstance(context).enqueueUniqueWork("watchcoach-ota-$id", ExistingWorkPolicy.KEEP, request)
    }
    fun confirmInstall(activity: Activity) { foreground = WeakReference(activity); openInstaller(allowExistingSession = true) }
    internal fun installerClosed() { openingInstaller = false }
    internal fun openInstaller(allowExistingSession: Boolean = false) {
        val state = store.local() ?: return
        if (openingInstaller || state.phase !in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED) || (!allowExistingSession && store.sessionId() >= 0)) return
        // Fast path: with the install permission already granted, commit the staged session at once, with no screen in between.
        if (context.packageManager.canRequestPackageInstalls()) { commitNow(state); return }
        val activity = foreground.get()?.takeUnless { it.isFinishing || it.isDestroyed }
        if (activity == null) { OtaNotifications.offerInstall(context, state); return }
        openingInstaller = true
        runCatching { activity.startActivity(Intent(activity, OtaInstallActivity::class.java).putExtra("id", state.id)) }
            .onFailure { openingInstaller = false; change(state.id) { s -> s.copy(phase = OtaPhase.FAILED, message = str(R.string.ota_msg_open_screen_failed)) } }
    }
    private fun commitNow(state: OtaDeviceState) {
        openingInstaller = true
        installExecutor.execute {
            try {
                if (store.stage() == OtaStage.NONE) store.setStage(OtaStage.COMMIT)
                change(state.id) { it.copy(phase = OtaPhase.INSTALLING, message = str(R.string.ota_msg_os_confirm_waiting)) }
                store.setStage(OtaStage.RUN)
                OtaInstaller.commit(context, store, state)
                emit()
            } catch (error: Throwable) {
                store.setSessionId(-1); store.setStage(OtaStage.NONE)
                change(state.id) { it.copy(phase = OtaPhase.FAILED, message = error.message.orEmpty().take(300).ifBlank { str(R.string.ota_msg_start_failed) }) }
            } finally { openingInstaller = false }
        }
    }

    /** Shows the system's confirmation screen over whatever is open; false when there is nowhere to show it. */
    internal fun showConfirmation(id: String, confirmation: Intent): Boolean {
        if (OtaInstallActivity.showConfirmation(id, confirmation)) return true
        val activity = foreground.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return false
        return runCatching { activity.runOnUiThread { activity.startActivity(confirmation) } }.isSuccess
    }

    /** The app was just replaced by an update: leave a note for the first screen to show once. */
    internal fun afterReplaced() {
        val local = store.local() ?: return
        val (code, name) = installed()
        if (local.targetCode > 0 && code >= local.targetCode &&
            local.phase in setOf(OtaPhase.READY, OtaPhase.USER_ACTION_REQUIRED, OtaPhase.INSTALLING)) {
            store.setNotice(OtaNotice(local.installedName, name, System.currentTimeMillis()))
        }
        store.setStage(OtaStage.NONE); store.setInstallProgress(0)
        OtaNotifications.clear(context)
    }

    companion object {
        private const val PEER_WAIT_MS = 8_000L
        private val instances = WeakHashMap<Context, OtaCoordinator>()
        fun initialize(context: Context, config: OtaConfig, link: OtaLink = OtaDataLayer(context.applicationContext),
            schedule: ((String) -> Unit)? = null): OtaCoordinator = synchronized(instances) {
            val app = context.applicationContext
            check(app.getSharedPreferences("companion-ota-config", Context.MODE_PRIVATE).edit()
                .putString("role", config.role.name).putString("manifest", config.manifestUrl).commit())
            instances[app] ?: OtaCoordinator(app, config, link, schedule).also { instances[app] = it }
        }
        fun get(context: Context): OtaCoordinator = synchronized(instances) {
            val app = context.applicationContext
            instances[app] ?: run {
                // WorkManager can recover persisted jobs during provider startup, before Application.onCreate.
                val prefs = app.getSharedPreferences("companion-ota-config", Context.MODE_PRIVATE)
                initialize(app, OtaConfig(OtaRole.valueOf(requireNotNull(prefs.getString("role", null))),
                    requireNotNull(prefs.getString("manifest", null))))
            }
        }
    }
}
