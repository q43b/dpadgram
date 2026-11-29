package com.q43b.tgflip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

// Moe mode's pictures (docs/moe-mode-plan.md): the owner's own, added from the phone and
// copied into filesDir/moe/ (kept by "Delete all saved data", like quick phrases).
// moe.json lists them in the order added: [{file, style}]. Each one is shrunk when added,
// just enough to cover the screen, and saved as WebP with its transparency, so the weak
// phone only ever decodes small files.
object MoePool {
    enum class Style(val key: String, @StringRes val label: Int) {
        CORNER("corner", R.string.moe_style_corner),
        BACKGROUND("background", R.string.moe_style_background),
    }

    // shown = false: kept in the pool but never picked, until shown again
    data class Picture(val file: File, val style: Style, val shown: Boolean = true)

    // The screen is 480x854; a picture is kept big enough to cover it, not more
    private const val SCREEN_W = 480
    private const val SCREEN_H = 854
    private const val MAX_PIXELS = SCREEN_W * SCREEN_H * 2  // a very wide or tall one is cut down further
    private const val QUALITY = 85
    const val MAX_PICTURES = 100

    private val lock = Any()
    private var last: String? = null  // the file shown last, so next() never repeats it right away

    private fun folder(context: Context) = File(context.filesDir, "moe").apply { mkdirs() }
    private fun index(context: Context) = File(folder(context), "moe.json")

    fun list(context: Context): List<Picture> = synchronized(lock) {
        val text = try {
            index(context).readText()
        } catch (e: IOException) {
            return emptyList()
        }
        val array = try {
            JSONArray(text)
        } catch (e: org.json.JSONException) {
            return emptyList()
        }
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val file = File(folder(context), o.optString("file"))
            val style = Style.entries.firstOrNull { it.key == o.optString("style") } ?: Style.BACKGROUND
            Picture(file, style, o.optBoolean("shown", true)).takeIf { file.isFile }
        }
    }

    fun count(context: Context) = list(context).size

    // Written whole into a new file, then swapped in, so a cut-off write never loses the list
    private fun save(context: Context, pictures: List<Picture>) {
        val array = JSONArray()
        pictures.forEach {
            array.put(JSONObject().put("file", it.file.name).put("style", it.style.key).put("shown", it.shown))
        }
        val temp = File(folder(context), "moe.json.new")
        temp.writeText(array.toString())
        if (!temp.renameTo(index(context))) {
            index(context).delete()
            temp.renameTo(index(context))
        }
    }

    // Copies one picture into the pool. Its style starts as a guess: a cut-out (a transparent
    // corner) becomes a corner mascot, anything else a faded background. Slow: not on the main thread.
    fun add(context: Context, uri: Uri): Picture {
        val bitmap = decode(context, uri)
        try {
            val style = if (hasClearCorner(bitmap)) Style.CORNER else Style.BACKGROUND
            val file = File(folder(context), "${System.currentTimeMillis()}_${(1000..9999).random()}.webp")
            file.outputStream().use { out ->
                @Suppress("DEPRECATION")
                val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                if (!bitmap.compress(format, QUALITY, out)) throw IOException("Can't save the picture")
            }
            val picture = Picture(file, style)
            synchronized(lock) {
                val pictures = list(context)
                if (pictures.size >= MAX_PICTURES) {
                    file.delete()
                    throw PoolFullException()
                }
                save(context, pictures + picture)
            }
            return picture
        } finally {
            bitmap.recycle()
        }
    }

    class PoolFullException : IOException("The pool is full")

    fun setStyle(context: Context, file: File, style: Style) = synchronized(lock) {
        save(context, list(context).map { if (it.file == file) it.copy(style = style) else it })
    }

    fun setShown(context: Context, file: File, shown: Boolean) = synchronized(lock) {
        save(context, list(context).map { if (it.file == file) it.copy(shown = shown) else it })
    }

    // How many Moe mode can pick from
    fun shownCount(context: Context) = list(context).count { it.shown }

    fun remove(context: Context, file: File) = synchronized(lock) {
        save(context, list(context).filter { it.file != file })
        file.delete()
    }

    // A random shown picture for the next screen, never the one before (unless it is the only one)
    fun next(context: Context): Picture? {
        val pictures = list(context).filter { it.shown }
        if (pictures.isEmpty()) return null
        val choices = pictures.filter { it.file.name != last }.ifEmpty { pictures }
        return choices.random().also { last = it.file.name }
    }

    // A small copy for the pool screen's rows: decoded at a power-of-two fraction of the file
    fun thumbnail(file: File, sizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    // Decoded at a fraction first (a camera photo is ~12 MP), then scaled so it just covers
    // the screen and turned the way the camera was held (EXIF), as one step
    private fun decode(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        fun open() = resolver.openInputStream(uri) ?: throw IOException("Can't read the picture")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Not a picture")
        val degrees = try {
            open().use { PhotoSender.rotationOf(ExifInterface(it)) }
        } catch (e: IOException) {
            0
        }
        // Sizes as they will stand once turned
        val (w, h) = if (degrees % 180 == 0) bounds.outWidth to bounds.outHeight else bounds.outHeight to bounds.outWidth
        val target = targetScale(w, h)
        var sample = 1
        while (target * sample * 2 <= 1f) sample *= 2
        val decoded = open().use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("Not a picture")
        val matrix = Matrix()
        val scale = target * bounds.outWidth / decoded.width  // what is left after the sampling
        if (scale < 1f) matrix.postScale(scale, scale)
        if (degrees != 0) matrix.postRotate(degrees.toFloat())
        if (matrix.isIdentity) return decoded
        val turned = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (turned !== decoded) decoded.recycle()
        return turned
    }

    // How much to shrink a w x h picture: just enough to still cover the screen, and further
    // when that would leave it over MAX_PIXELS. Never bigger than it is.
    private fun targetScale(w: Int, h: Int): Float {
        val cover = max(SCREEN_W.toFloat() / w, SCREEN_H.toFloat() / h)
        val limit = kotlin.math.sqrt(MAX_PIXELS.toFloat() / (w.toLong() * h))
        return min(1f, min(cover, limit))
    }

    // A cut-out has at least one see-through corner
    private fun hasClearCorner(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val x = bitmap.width - 1
        val y = bitmap.height - 1
        return listOf(0 to 0, x to 0, 0 to y, x to y).any { (px, py) -> Color.alpha(bitmap.getPixel(px, py)) < 128 }
    }
}
