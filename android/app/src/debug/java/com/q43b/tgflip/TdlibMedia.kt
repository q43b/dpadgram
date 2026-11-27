package com.q43b.tgflip

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import org.drinkless.tdlib.TdApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

// Direct mode's media (2.0 step 5), what server/tgflip/routes/media.py does for Server mode. TDLib
// downloads a file into its own files folder (SD card or phone, DirectSettings); the backend hands its
// bytes (or a copy) to the screens, which keep them in the app's media cache like anything from the
// server, and then TDLib's copy is deleted, so nothing is stored twice and the cache limits in Settings
// still decide what stays. Files to send are copied into TDLib's folder first and deleted once sent.
object TdlibMedia {
    const val MAX_BYTES = 100L * 1024 * 1024  // the server's limit for videos and files

    // TDLib reports download and upload progress as UpdateFile (TdlibLive): who wants to hear about which file
    val watchers = ConcurrentHashMap<Int, (TdApi.File) -> Unit>()

    fun size(f: TdApi.File) = if (f.size > 0) f.size else f.expectedSize

    // The whole file on the phone (TDLib's own copy); onProgress(done, total) while it comes.
    // A cancelled download (CancelDownloadFile from another thread) ends with an IOException.
    fun fetch(file: TdApi.File, onProgress: ((Long, Long) -> Unit)? = null): File {
        if (size(file) > MAX_BYTES) throw TooBigException()
        if (file.local?.isDownloadingCompleted == true) return File(file.local.path)
        if (onProgress != null) watchers[file.id] = { f -> onProgress(f.local.downloadedSize, size(f)) }
        try {
            val done = Tdlib.callBlocking(TdApi.DownloadFile(file.id, 1, 0, 0, true), seconds = 1800) as TdApi.File
            if (done.local?.isDownloadingCompleted != true) throw IOException("The download stopped")
            return File(done.local.path)
        } finally {
            watchers.remove(file.id)
        }
    }

    // TDLib's copy is no longer needed: the app keeps its own
    fun forget(file: TdApi.File) = Tdlib.sendRaw(TdApi.DeleteFile(file.id)) {}

    fun bytes(file: TdApi.File): ByteArray = fetch(file).readBytes().also { forget(file) }

    // ---- what each kind of message carries ----

    fun photoOf(m: TdApi.Message) = (m.content as? TdApi.MessagePhoto)?.photo ?: throw IOException("Not a photo")

    fun voiceOf(m: TdApi.Message) = (m.content as? TdApi.MessageVoiceNote)?.voiceNote?.voice ?: throw IOException("Not a voice message")

    // Plain videos, round videos and GIFs (the server's /video serves all three)
    fun videoOf(m: TdApi.Message): TdApi.File = when (val c = m.content) {
        is TdApi.MessageVideo -> c.video.video
        is TdApi.MessageVideoNote -> c.videoNote.video
        is TdApi.MessageAnimation -> c.animation.animation
        else -> throw IOException("Not a video")
    }

    fun documentOf(m: TdApi.Message): TdApi.File = when (val c = m.content) {
        is TdApi.MessageDocument -> c.document.document
        is TdApi.MessageAudio -> c.audio.audio
        else -> throw IOException("Not a file")
    }

    fun thumbnailOf(m: TdApi.Message): TdApi.Thumbnail? = when (val c = m.content) {
        is TdApi.MessageVideo -> c.video.thumbnail
        is TdApi.MessageAnimation -> c.animation.thumbnail
        is TdApi.MessageVideoNote -> c.videoNote.thumbnail
        else -> null
    }

    // ---- pictures, as routes/media.py makes them ----

    // A video's first frame as JPEG (for a GIF whose preview is a video); TDLib's copy is deleted after
    fun firstFrame(file: TdApi.File): ByteArray? {
        val path = fetch(file).path
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val frame = retriever.getFrameAtTime(0) ?: return null
            ByteArrayOutputStream().use { out ->
                frame.compress(Bitmap.CompressFormat.JPEG, 90, out)
                frame.recycle()
                out.toByteArray()
            }
        } catch (e: RuntimeException) {
            null  // not a video this phone can read
        } finally {
            retriever.release()
            forget(file)
        }
    }

    // The smallest of Telegram's sizes that still fills the phone's screen (else the biggest)
    fun screenSize(photo: TdApi.Photo): TdApi.PhotoSize {
        val sizes = photo.sizes.sortedBy { it.width.toLong() * it.height }
        return sizes.firstOrNull { it.width >= SCREEN_W || it.height >= SCREEN_H } ?: sizes.last()
    }

    // Shrunk to fit width × height, as JPEG (quality 80, like the server's)
    fun fitJpeg(data: ByteArray, width: Int, height: Int, quality: Int = 80): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0) throw IOException("Not a picture")
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("Not a picture")
        val scale = minOf(1f, width.toFloat() / decoded.width, height.toFloat() / decoded.height)
        val fitted = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
        return ByteArrayOutputStream().use { out ->
            fitted.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (fitted !== decoded) fitted.recycle()
            decoded.recycle()
            out.toByteArray()
        }
    }

    // ---- sending ----

    // A folder for files on their way to Telegram, next to TDLib's own files (so on the SD card when chosen)
    private fun sendingDir(): File {
        val base = Tdlib.filesDir ?: throw IOException("Direct mode isn't connected")
        return File(base, "sending").apply { mkdirs() }
    }

    fun tempFile(name: String): File {
        val dir = File(sendingDir(), System.nanoTime().toString()).apply { mkdirs() }
        // Telegram shows a document's own name, so it keeps it (without anything that makes a path)
        return File(dir, name.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifEmpty { "file" })
    }

    fun copyTo(input: InputStream, target: File): File {
        input.use { src -> target.outputStream().use { src.copyTo(it, 64 * 1024) } }
        return target
    }

    fun drop(temp: File) {
        temp.delete()
        temp.parentFile?.delete()
    }

    // The file inside a just-sent message whose upload progress is wanted
    fun uploadOf(content: TdApi.MessageContent): TdApi.File? = when (content) {
        is TdApi.MessageDocument -> content.document.document
        is TdApi.MessageVideo -> content.video.video
        is TdApi.MessagePhoto -> content.photo.sizes.lastOrNull()?.photo
        is TdApi.MessageVoiceNote -> content.voiceNote.voice
        else -> null
    }

    // Width and height of a picture file, 0 × 0 when it isn't one
    fun pictureSize(file: File): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return bounds.outWidth.coerceAtLeast(0) to bounds.outHeight.coerceAtLeast(0)
    }

    private const val SCREEN_W = 480
    private const val SCREEN_H = 854
}

// A video or file on its way to the phone (Backend.Download): TDLib fetches it, then it is copied where
// the screen wants it and TDLib's copy goes
class TdlibDownload(private val file: TdApi.File) : Download {
    @Volatile private var cancelled = false

    override fun saveTo(file: File, onProgress: (Long, Long) -> Unit) {
        val local = TdlibMedia.fetch(this.file, onProgress)
        if (cancelled) throw IOException("Cancelled")
        local.copyTo(file, overwrite = true)
        TdlibMedia.forget(this.file)
    }

    override fun cancel() {
        cancelled = true
        Tdlib.sendRaw(TdApi.CancelDownloadFile(file.id, false)) {}
    }
}
