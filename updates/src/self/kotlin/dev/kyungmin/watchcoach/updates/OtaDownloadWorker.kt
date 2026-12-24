package dev.kyungmin.watchcoach.updates

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class OtaDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun getForegroundInfo(): ForegroundInfo = OtaNotifications.foreground(applicationContext)
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = OtaLocale.wrap(applicationContext)
        val coordinator = OtaCoordinator.get(applicationContext)
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        if (coordinator.store.local()?.id != id) return@withContext Result.success()
        try {
            setForeground(getForegroundInfo())
            coordinator.change(id) { it.copy(phase = OtaPhase.CHECKING, message = ctx.getString(R.string.ota_sum_checking)) }
            val manifestConnection = connect(ctx, coordinator.config.manifestUrl)
            val json = try { manifestConnection.inputStream.bufferedReader().use {
                val text = it.readText(); require(text.length <= 16_384); JSONObject(text)
            } } finally { manifestConnection.disconnect() }
            val target = json.getLong("versionCode"); require(target > 0)
            val name = json.getString("versionName"); require(name.length in 1..100)
            val hash = json.getString("sha256").lowercase(); require(hash.matches(OTA_HASH))
            val location = json.getString("apkUrl")
            val source = URI(coordinator.config.manifestUrl); val asset = URI(location)
            require(asset.scheme == "https" && source.host.equals(asset.host, true) && source.port == asset.port)
            // Releases keep the kcoach-* asset names: apps installed before the WatchCoach rename only accept those.
            val expectedAssets = if (coordinator.config.role == OtaRole.PHONE) listOf("kcoach-phone.apk", "watchcoach-phone.apk") else listOf("kcoach-watch.apk", "watchcoach-watch.apk")
            require(expectedAssets.any { asset.path.endsWith("/$it") }) { ctx.getString(R.string.ota_err_wrong_device_url) }
            val (installed, _) = coordinator.installed()
            if (installed >= target) {
                coordinator.change(id) { it.copy(phase = OtaPhase.UP_TO_DATE, targetCode = target, targetName = name, sha256 = hash, message = ctx.getString(R.string.ota_msg_up_to_date_checked)) }
                return@withContext Result.success()
            }
            coordinator.change(id) { it.copy(phase = OtaPhase.DOWNLOADING, targetCode = target, targetName = name, sha256 = hash, progress = 0, message = ctx.getString(R.string.ota_msg_downloading)) }
            val apk = coordinator.store.apk(id); apk.parentFile!!.mkdirs()
            val part = java.io.File(apk.parentFile, "download.part")
            val connection = connect(ctx, location)
            try {
                val total = connection.contentLengthLong
                val digest = MessageDigest.getInstance("SHA-256")
                connection.inputStream.use { input -> part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024); var received = 0L; var reported = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        if (coordinator.store.local()?.id != id) return@withContext Result.success()
                        val count = input.read(buffer); if (count < 0) break
                        output.write(buffer, 0, count); digest.update(buffer, 0, count); received += count
                        require(received <= 250L * 1024 * 1024) { ctx.getString(R.string.ota_err_file_too_large) }
                        val progress = if (total > 0) ((received * 100 / total).coerceIn(0, 99)).toInt() else 0
                        if (progress / 5 != reported) {
                            reported = progress / 5
                            coordinator.change(id) { it.copy(progress = progress) }
                        }
                    }
                } }
                require(digest.digest().joinToString("") { "%02x".format(it) } == hash) { ctx.getString(R.string.ota_err_apk_verify) }
                @Suppress("DEPRECATION") val archive = applicationContext.packageManager.getPackageArchiveInfo(part.path, android.content.pm.PackageManager.GET_META_DATA)
                require(archive?.packageName == applicationContext.packageName && archive.longVersionCode == target &&
                    archive.applicationInfo?.metaData?.let { it.getString("dev.kyungmin.watchcoach.OTA_ROLE") ?: it.getString("dev.kyungmin.kcoach.OTA_ROLE") } == coordinator.config.role.name) { ctx.getString(R.string.ota_err_wrong_app_version) }
                check(part.renameTo(apk)) { ctx.getString(R.string.ota_err_save_failed) }
            } finally { connection.disconnect() }
            // Write the verified file into an install session now, so that the tap only has to commit it.
            coordinator.change(id) { it.copy(progress = 100, message = ctx.getString(R.string.ota_msg_preparing_install)) }
            coordinator.store.local()?.takeIf { it.id == id }?.let { OtaInstaller.stage(applicationContext, coordinator.store, it.copy(phase = OtaPhase.READY), alreadyVerified = true) }
            coordinator.change(id) { it.copy(phase = OtaPhase.READY, progress = 100, message = ctx.getString(R.string.ota_msg_download_verified)) }
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled // WorkManager retains/reschedules the interrupted work; no fake failure/success.
        } catch (error: Exception) {
            coordinator.change(id) { it.copy(phase = OtaPhase.FAILED, message = error.message.orEmpty().take(300)) }
            Result.failure()
        }
    }
    private fun connect(ctx: Context, location: String): HttpURLConnection {
        require(URI(location).scheme == "https")
        return (URL(location).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 30_000; instanceFollowRedirects = true
            connect(); check(responseCode == 200) { ctx.getString(R.string.ota_err_server_status, responseCode) }
        }
    }
}
