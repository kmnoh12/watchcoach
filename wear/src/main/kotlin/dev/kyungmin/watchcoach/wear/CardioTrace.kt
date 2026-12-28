package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.CardioIntervals
import dev.kyungmin.watchcoach.core.CardioSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Raw wrist motion of a cardio exercise (development build only), kept until the session is closed and then sent
 * to the phone. Times are milliseconds of running time, so pauses are not in it. The machine values
 * in force are written too, at the start and at every change: they are the answers an estimate is checked against.
 */
internal class CardioTrace(context: Context, id: String) {
    private val writer = file(context, id).also { it.parentFile?.mkdirs() }.let { java.io.FileOutputStream(it, true).bufferedWriter() }

    fun motion(atMs: Long, values: FloatArray) = line("a,$atMs,${values[0]},${values[1]},${values[2]}")
    fun rotation(atMs: Long, values: FloatArray) = line("g,$atMs,${values[0]},${values[1]},${values[2]}")
    fun settings(atMs: Long, settings: CardioSettings) = line("c,$atMs,${settings.encode()}")
    fun heart(atMs: Long, bpm: Int) = line("h,$atMs,$bpm")
    fun step(atMs: Long) = line("s,$atMs")
    fun pressure(atMs: Long, hPa: Float) = line("p,$atMs,$hPa")
    fun flush() { runCatching { writer.flush() } }
    fun close() { runCatching { writer.close() } }

    private fun line(text: String) {
        runCatching { writer.write(text); writer.write("\n") }.onFailure { Log.w("WatchCoachCardio", "trace write failed", it) }
    }

    companion object {
        private fun folder(context: Context) = File(context.filesDir, "cardio-trace")
        private fun file(context: Context, id: String) = File(folder(context), "$id.csv")

        /** Sends every trace whose session is saved; the file goes once the data layer has it. */
        fun send(context: Context, closed: (String) -> Boolean) {
            folder(context).listFiles()?.filter { closed(it.nameWithoutExtension) }?.forEach { file ->
                runCatching {
                    val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { zip -> file.inputStream().use { it.copyTo(zip) } } }
                    val request = PutDataMapRequest.create("${CardioIntervals.PATH_TRACE}/${file.nameWithoutExtension}")
                    request.dataMap.putAsset("trace", Asset.createFromBytes(packed.toByteArray()))
                    Wearable.getDataClient(context).putDataItem(request.asPutDataRequest().setUrgent())
                        .addOnSuccessListener { file.delete() }
                }.onFailure { Log.w("WatchCoachCardio", "trace kept for a later send", it) }
            }
        }
    }
}
