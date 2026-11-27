package com.q43b.tgflip

import android.util.Log
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

// Direct mode's animated stickers: what the server's Animated stickers module does on the PC, done on
// the phone by libtgflipanim (android/stickeranim: rlottie for Lottie, libvpx for video stickers,
// libwebp for the result). The answer is the same animated WebP the server sends, so the chat, the
// sticker pack screen and the viewer play it as they do in Server mode (and keep their own copy).
object StickerAnimator {
    private const val LOTTIE = 1
    private const val VIDEO = 2

    private val loaded = try {
        System.loadLibrary("tgflipanim")
        true
    } catch (e: Throwable) {
        Log.i("StickerAnimator", "Not available: $e")
        false
    }

    // Stickers that couldn't be animated, until the app restarts (as the server's animation_failed)
    private val failed = ConcurrentHashMap.newKeySet<Long>()

    val available get() = loaded

    // An animated WebP at most size × size, or null: a still sticker, no library, or it failed
    fun animated(s: TdApi.Sticker, size: Int): ByteArray? {
        val kind = when (s.format) {
            is TdApi.StickerFormatTgs -> LOTTIE
            is TdApi.StickerFormatWebm -> VIDEO
            else -> return null
        }
        if (!loaded || s.id in failed) return null
        val started = System.currentTimeMillis()
        val webp = animate(TdlibMedia.bytes(s.sticker), kind, size)
        if (webp == null) {
            failed += s.id
            return null
        }
        Log.i("StickerAnimator", "${if (kind == LOTTIE) "Lottie" else "Video"} sticker at $size px: " +
            "${webp.size / 1024} KB in ${System.currentTimeMillis() - started} ms")
        return webp
    }

    @JvmStatic
    private external fun animate(data: ByteArray, kind: Int, size: Int): ByteArray?
}
