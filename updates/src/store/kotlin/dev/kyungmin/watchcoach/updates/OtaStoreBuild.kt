package dev.kyungmin.watchcoach.updates

import android.app.Activity
import android.content.Context
import com.google.android.gms.wearable.DataEventBuffer

// Store build (-PstoreBuild=true): the store updates the app, so there is no self-update at all. These are the names the
// phone and watch apps still call, doing nothing: no download, no install, no worker, no update messages.

object OtaBuild {
    const val SELF_UPDATE = false
}

data class OtaConfig(val role: OtaRole, val manifestUrl: String)

class OtaStore {
    fun local(): OtaDeviceState? = null
    fun notice(): OtaNotice? = null
    fun clearNotice() {}
}

class OtaCoordinator private constructor() {
    val store = OtaStore()
    fun ui() = OtaUi("", false, false)
    fun observe(observer: (OtaUi) -> Unit): () -> Unit = {}
    fun attach(activity: Activity) {}
    fun detach(activity: Activity) {}
    fun recover() {}
    fun checkBoth() {}
    fun installBoth(activity: Activity): String? = null
    fun confirmInstall(activity: Activity) {}

    companion object {
        private val instance = OtaCoordinator()
        fun initialize(context: Context, config: OtaConfig) = instance
        fun get(context: Context) = instance
    }
}

object OtaDataLayer {
    fun receive(context: Context, path: String, text: String, node: String) = false
    fun receive(context: Context, events: DataEventBuffer) {}
}
