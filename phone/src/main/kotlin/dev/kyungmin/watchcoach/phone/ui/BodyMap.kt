package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.phone.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/**
 * A still picture of the app's own body (viewer3d/human_v5/base.json) with the worked muscles in aqua, drawn in plain
 * Kotlin: no WebView or 3D view is started and the statistics body is left alone, and the picture can go into a shared
 * image. Muscle faces, pose, camera and lights are the ones of viewer3d/human_stats.html, so both bodies look the same.
 */
internal object BodyMap {
    private class Mesh(val xyz: FloatArray, val muscle: Array<String?>)

    private var mesh: Mesh? = null
    private var last: Pair<Map<String, Double>, Bitmap>? = null

    private const val WIDTH = 960
    private const val HEIGHT = 816
    private const val SAMPLES = 2

    /** Null when the bundle has no body model. */
    @Synchronized
    fun picture(context: Context, levels: Map<String, Double>): Bitmap? {
        last?.takeIf { it.first == levels }?.let { return it.second }
        val body = mesh ?: runCatching { load(context) }.getOrNull()?.also { mesh = it } ?: return null
        return draw(body, levels).also { last = levels to it }
    }

    private fun load(context: Context): Mesh {
        fun read(path: String) = context.assets.open("viewer3d/$path").bufferedReader().use { it.readText() }
        val base = JSONObject(read("human_v5/base.json"))
        val rest = base.getJSONArray("rest")
        val points = DoubleArray(rest.length()) { rest.getDouble(it) }
        val triangles = base.getJSONArray("triangles")
        val tri = IntArray(triangles.length()) { triangles.getInt(it) }
        val page = read("human_stats.html")
        val data = JSONObject(page.substringAfter("id=\"muscle-faces\">").substringBefore("</script>"))
        val faces = tri.size / 3
        fun at(x: Double, y: Double, z: Double) = "${(x * 1e4).roundToLong()},${(y * 1e4).roundToLong()},${(z * 1e4).roundToLong()}"
        val vertexAt = HashMap<String, Int>()
        for (v in 0 until points.size / 3) vertexAt[at(points[v * 3], points[v * 3 + 1], points[v * 3 + 2])] = v
        fun key(a: Int, b: Int, c: Int) = intArrayOf(a, b, c).apply { sort() }.joinToString(",")
        val faceOf = HashMap<String, Int>()
        for (f in 0 until faces) faceOf[key(tri[f * 3], tri[f * 3 + 1], tri[f * 3 + 2])] = f
        /** The same face on the other side of the body. */
        fun twin(f: Int): Int? {
            val m = IntArray(3) { k -> val v = tri[f * 3 + k]; vertexAt[at(-points[v * 3], points[v * 3 + 1], points[v * 3 + 2])] ?: return null }
            return faceOf[key(m[0], m[1], m[2])]
        }
        val centres = DoubleArray(faces * 3)
        for (f in 0 until faces) for (k in 0 until 3) for (i in 0 until 3) centres[f * 3 + i] += points[tri[f * 3 + k] * 3 + i] / 3
        fun facesAt(p: JSONArray): List<Int> {
            val x = p.getDouble(0); val y = p.getDouble(1); val z = p.getDouble(2)
            var best = -1; var distance = 0.002 * 0.002
            for (f in 0 until faces) {
                val dx = centres[f * 3] - x; val dy = centres[f * 3 + 1] - y; val dz = centres[f * 3 + 2] - z
                val d = dx * dx + dy * dy + dz * dz
                if (d <= distance) { distance = d; best = f }
            }
            return if (best < 0) emptyList() else listOfNotNull(best, twin(best))
        }
        val part = arrayOfNulls<String>(faces)
        val muscles = data.getJSONObject("muscles")
        muscles.keys().forEach { name ->
            val list = muscles.getJSONArray(name)
            for (i in 0 until list.length()) for (f in facesAt(list.getJSONArray(i))) part[f] = name
        }
        val cutOf = HashMap<Int, JSONObject>()
        val cuts = data.getJSONArray("cuts")
        for (c in 0 until cuts.length()) {
            val cut = cuts.getJSONObject(c); val list = cut.getJSONArray("faces")
            for (i in 0 until list.length()) for (f in facesAt(list.getJSONArray(i))) cutOf[f] = cut
        }
        val xyz = ArrayList<Float>(faces * 10)
        val names = ArrayList<String?>(faces + 200)
        fun emit(poly: List<DoubleArray>, name: String?) {
            for (i in 1 until poly.size - 1) {
                for (p in listOf(poly[0], poly[i], poly[i + 1])) for (c in p) xyz += c.toFloat()
                names += name?.ifEmpty { null }
            }
        }
        for (f in 0 until faces) {
            var rest3 = List(3) { k -> val v = tri[f * 3 + k]; doubleArrayOf(points[v * 3], points[v * 3 + 1], points[v * 3 + 2]) }
            val cut = cutOf[f]
            if (cut == null) { emit(rest3, part[f]); continue }
            // A face split along straight lines, each piece belonging to its own muscle (see "cuts" in the page).
            val lines = cut.getJSONArray("lines"); val bands = cut.getJSONArray("bands")
            for (band in 0 until lines.length()) {
                val a = lines.getJSONArray(band).getJSONArray(0); val b = lines.getJSONArray(band).getJSONArray(1)
                val x1 = a.getDouble(0); val z1 = a.getDouble(1); val x2 = b.getDouble(0); val z2 = b.getDouble(1)
                fun side(p: DoubleArray) = (x2 - x1) * (p[2] - z1) - (z2 - z1) * (abs(p[0]) - x1)
                val above = ArrayList<DoubleArray>(); val below = ArrayList<DoubleArray>()
                rest3.forEachIndexed { i, p ->
                    val q = rest3[(i + 1) % rest3.size]; val sp = side(p); val sq = side(q)
                    if (sp >= 0) above += p
                    if (sp <= 0) below += p
                    if ((sp > 0 && sq < 0) || (sp < 0 && sq > 0)) {
                        val t = sp / (sp - sq); val m = DoubleArray(3) { p[it] + (q[it] - p[it]) * t }
                        above += m; below += m
                    }
                }
                if (above.size >= 3) emit(above, bands.getString(band))
                rest3 = below
            }
            if (rest3.size >= 3) emit(rest3, bands.getString(lines.length()))
        }
        return Mesh(xyz.toFloatArray(), names.toTypedArray())
    }

    private fun linear(c: Int): Float = (c / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
    private fun encoded(c: Float): Int = c.coerceIn(0f, 1f).let { if (it <= 0.0031308f) it * 12.92f else 1.055f * it.pow(1 / 2.4f) - 0.055f }
        .let { (it * 255).roundToInt() }

    /** Front on the left and back on the right, each turned 30 degrees, on a transparent ground. */
    private fun draw(body: Mesh, levels: Map<String, Double>): Bitmap {
        val w = WIDTH * SAMPLES; val h = HEIGHT * SAMPLES
        val pixels = IntArray(w * h)
        val depth = FloatArray(w * h) { Float.MAX_VALUE }
        val aspect = w.toFloat() / h
        val halfH = max(0.98f, 1.38f / aspect)
        val scale = h / (2 * halfH)
        val grey = floatArrayOf(linear(0xEC), linear(0xEE), linear(0xF0))
        val mint = floatArrayOf(linear(0x12), linear(0xB9), linear(0xC8))
        val ground = linear(0xB0)
        val sunLength = sqrt(4f + 9f + 25f)
        val xyz = body.xyz
        val sx = FloatArray(3); val sy = FloatArray(3); val sz = FloatArray(3)
        val px = FloatArray(3); val py = FloatArray(3); val pz = FloatArray(3)
        for ((figure, yaw) in listOf(-PI / 6, PI - PI / 6).withIndex()) {
            val cos = cos(yaw).toFloat(); val sin = sin(yaw).toFloat()
            val offset = (if (figure == 0) -1 else 1) * halfH * aspect / 2
            for (t in body.muscle.indices) {
                for (k in 0 until 3) {
                    val i = t * 9 + k * 3
                    px[k] = xyz[i] * cos - xyz[i + 1] * sin
                    py[k] = xyz[i] * sin + xyz[i + 1] * cos
                    pz[k] = xyz[i + 2]
                    sx[k] = w / 2f + (px[k] + offset) * scale
                    sy[k] = h / 2f - (pz[k] - 0.9f) * scale
                    sz[k] = py[k]
                }
                val ux = px[1] - px[0]; val uy = py[1] - py[0]; val uz = pz[1] - pz[0]
                val vx = px[2] - px[0]; val vy = py[2] - py[0]; val vz = pz[2] - pz[0]
                var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
                val length = sqrt(nx * nx + ny * ny + nz * nz)
                if (length == 0f) continue
                nx /= length; ny /= length; nz /= length
                if (ny > 0) { nx = -nx; ny = -ny; nz = -nz } // flat shading lights the side that is seen
                val up = 0.5f * ny + 0.5f
                val sky = (ground + (1f - ground) * up) * 3f
                val sun = max(0f, (nx * 2f - ny * 3f + nz * 5f) / sunLength) * 1.2f
                val light = (sky + sun) / PI.toFloat()
                val level = body.muscle[t]?.let { levels[it] } ?: 0.0
                val mix = if (level > 0) level.toFloat().coerceIn(0.2f, 1f) else 0f
                val color = (0xFF shl 24) or
                    (encoded((grey[0] + (mint[0] - grey[0]) * mix) * light) shl 16) or
                    (encoded((grey[1] + (mint[1] - grey[1]) * mix) * light) shl 8) or
                    encoded((grey[2] + (mint[2] - grey[2]) * mix) * light)
                val area = (sx[1] - sx[0]) * (sy[2] - sy[0]) - (sy[1] - sy[0]) * (sx[2] - sx[0])
                if (area == 0f) continue
                val left = max(0, floor(minOf(sx[0], sx[1], sx[2])).toInt()); val right = min(w - 1, ceil(maxOf(sx[0], sx[1], sx[2])).toInt())
                val top = max(0, floor(minOf(sy[0], sy[1], sy[2])).toInt()); val bottom = min(h - 1, ceil(maxOf(sy[0], sy[1], sy[2])).toInt())
                for (y in top..bottom) {
                    val cy = y + 0.5f
                    for (x in left..right) {
                        val cx = x + 0.5f
                        val a = ((sx[1] - cx) * (sy[2] - cy) - (sy[1] - cy) * (sx[2] - cx)) / area
                        val b = ((sx[2] - cx) * (sy[0] - cy) - (sy[2] - cy) * (sx[0] - cx)) / area
                        val c = 1f - a - b
                        if (a < -1e-4f || b < -1e-4f || c < -1e-4f) continue
                        val z = a * sz[0] + b * sz[1] + c * sz[2]
                        val at = y * w + x
                        if (z < depth[at]) { depth[at] = z; pixels[at] = color }
                    }
                }
            }
        }
        val out = IntArray(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            var covered = 0; var r = 0; var g = 0; var b = 0
            for (j in 0 until SAMPLES) for (i in 0 until SAMPLES) {
                val p = pixels[(y * SAMPLES + j) * w + x * SAMPLES + i]
                if (p != 0) { covered++; r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255 }
            }
            if (covered > 0) out[y * WIDTH + x] = ((covered * 255 / (SAMPLES * SAMPLES)) shl 24) or
                ((r / covered) shl 16) or ((g / covered) shl 8) or (b / covered)
        }
        return Bitmap.createBitmap(out, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }
}

/** The body card of the result screen and of the shared picture; nothing is shown if the bundle has no body model. */
@Composable
internal fun BodyMapCard(levels: Map<String, Double>, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val picture by produceState<Bitmap?>(null, levels) {
        value = withContext(Dispatchers.Default) { BodyMap.picture(context, levels) }
    }
    val description = stringResource(R.string.result_body_picture)
    picture?.let { bitmap ->
        BoxWithConstraints(modifier.fillMaxWidth()) {
            Image(bitmap.asImageBitmap(), null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(minOf(maxWidth / 1.18f, 360.dp))
                    .clip(KShape.Panel).background(KColors.Viewer)
                    .testTag("bodyMap").semantics { contentDescription = description })
        }
    }
}
