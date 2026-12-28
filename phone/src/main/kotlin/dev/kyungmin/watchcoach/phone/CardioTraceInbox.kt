package dev.kyungmin.watchcoach.phone

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.CardioIntervals
import dev.kyungmin.watchcoach.core.CardioMachine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Cardio motion traces from the watch and what the interval estimate made of them. */
internal object CardioTraceInbox {
    private fun folder(context: Context) = File(context.filesDir, "cardio-traces")

    /** Blocks on the data layer: call off the main thread. */
    fun receive(context: Context, item: DataItem) {
        if (BuildConfig.STORE_BUILD) return
        val id = item.uri.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) } ?: return
        val asset = DataMapItem.fromDataItem(item).dataMap.getAsset("trace") ?: return
        val client = Wearable.getDataClient(context)
        val bytes = Tasks.await(client.getFdForAsset(asset), 60, TimeUnit.SECONDS).inputStream.use { it.readBytes() }
        folder(context).mkdirs()
        File(folder(context), "$id.csv.gz").writeBytes(bytes)
        Tasks.await(client.deleteDataItems(item.uri), 30, TimeUnit.SECONDS)
    }

    /** Recalculate at export. Older traces only have the saved settings. */
    private fun estimate(context: Context, id: String): JSONObject {
        val record = CardioHistory(context).load().firstOrNull { it.id == id }
        val trace = GZIPInputStream(File(folder(context), "$id.csv.gz").inputStream()).bufferedReader()
            .useLines { CardioIntervals.parse(it) }
        val start = trace.settings.firstOrNull()?.second ?: record?.settings
        val segments = JSONArray()
        if (start?.machine == CardioMachine.STAIRS) {
            val startLevel = trace.settings.firstOrNull()?.takeIf { it.first == 0L }?.second?.level
            CardioIntervals.analyzeStairs(trace, startLevel).forEach {
                segments.put(JSONObject().put("fromSeconds", it.startMs / 1000).put("toSeconds", it.endMs / 1000)
                    .put("stepsPerMinute", it.cadence ?: JSONObject.NULL)
                    .put("unverifiedLevelCandidate", it.unverifiedLevelCandidate ?: JSONObject.NULL))
            }
        }
        if (start?.treadmill != false) CardioIntervals.analyze(trace, start?.let { it.speedTenths / 10.0 }).forEach {
            segments.put(JSONObject().put("fromSeconds", it.startMs / 1000).put("toSeconds", it.endMs / 1000)
                .put("gait", it.gait.name).put("stepsPerMinute", it.cadence).put("intensity", it.intensity)
                .put("estimatedKmh", it.speedKmh ?: JSONObject.NULL).put("rawKmh", it.rawKmh ?: JSONObject.NULL).put("averageBpm", it.averageBpm ?: JSONObject.NULL))
        }
        return JSONObject().put("id", id).put("record", record?.encode() ?: JSONObject.NULL)
            // What the user set and when: the answers the segments are compared with.
            .put("settings", JSONArray(trace.settings.map { (at, set) -> JSONObject().put("atSeconds", at / 1000).put("values", set.encode()) }))
            .put("samples", trace.times.size).put("segments", segments)
    }

    /** Adds every trace with its interval estimate, made now with the current engine. Returns how many. */
    fun export(context: Context, zip: ZipOutputStream, attempts: Set<String>? = null): Int {
        if (BuildConfig.STORE_BUILD) return 0
        val files = folder(context).listFiles()?.filter { it.name.endsWith(".csv.gz") && (attempts == null || it.name.removeSuffix(".csv.gz") in attempts) }?.sortedBy { it.lastModified() }.orEmpty()
        files.forEach { file ->
            val id = file.name.removeSuffix(".csv.gz")
            val name = "cardio/${java.time.Instant.ofEpochMilli(file.lastModified()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()}_${id.takeLast(8)}"
            zip.putNextEntry(ZipEntry("$name/trace.csv.gz")); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            val report = runCatching { estimate(context, id) }.getOrElse { JSONObject().put("error", it.message) }
            zip.putNextEntry(ZipEntry("$name/intervals.json")); zip.write(report.toString(2).toByteArray()); zip.closeEntry()
        }
        return files.size
    }

}
