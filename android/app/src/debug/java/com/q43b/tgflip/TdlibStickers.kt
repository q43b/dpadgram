package com.q43b.tgflip

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

// Direct mode's stickers (2.0 step 6), what server/tgflip/routes/stickers.py does for Server mode.
// Every sticker the app is shown is remembered by its id (like the server's sticker_documents), so its
// picture and sending need no second look-up; custom emoji are remembered by their custom emoji id too.
// Pictures are stills only: static stickers as they are, animated and video ones as Telegram's preview.
// (Server mode animates them with the PC's Animated stickers module; the phone has no converter yet.)
object TdlibStickers {
    val known = ConcurrentHashMap<Long, TdApi.Sticker>()

    fun remember(s: TdApi.Sticker): TdApi.Sticker {
        known[s.id] = s
        (s.fullType as? TdApi.StickerFullTypeCustomEmoji)?.let { known[it.customEmojiId] = s }
        return s
    }

    fun json(s: TdApi.Sticker): JSONObject = TdlibJson.stickerJson(remember(s))

    // A still picture at most size × size, as PNG (transparency kept); null when there is none
    fun still(s: TdApi.Sticker, size: Int): ByteArray? {
        val thumb = s.thumbnail
        val file = when {
            s.format is TdApi.StickerFormatWebp -> s.sticker
            thumb != null && thumb.format.let {
                it is TdApi.ThumbnailFormatWebp || it is TdApi.ThumbnailFormatPng || it is TdApi.ThumbnailFormatJpeg
            } -> thumb.file
            else -> return null
        }
        val data = TdlibMedia.bytes(file)
        val picture = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        val scale = minOf(1f, size.toFloat() / picture.width, size.toFloat() / picture.height)
        val fitted = if (scale < 1f) Bitmap.createScaledBitmap(picture, (picture.width * scale).toInt().coerceAtLeast(1),
            (picture.height * scale).toInt().coerceAtLeast(1), true) else picture
        return ByteArrayOutputStream().use { out ->
            fitted.compress(Bitmap.CompressFormat.PNG, 100, out)
            if (fitted !== picture) fitted.recycle()
            picture.recycle()
            out.toByteArray()
        }
    }

    // ---- local favourites: the app's own list (no limit, never sent to Telegram). Server mode keeps it
    // on the server; Direct mode keeps it on the phone, per account (DirectSettings), newest first, as
    // {id, set_id} so each sticker can be found again in its pack ----

    fun localList(settings: DirectSettings): List<Pair<Long, Long>> = try {
        val json = JSONArray(settings.localStickers)
        List(json.length()) { i -> json.getJSONObject(i).let { it.getLong("id") to it.getLong("set_id") } }
    } catch (e: Exception) {
        emptyList()
    }

    fun saveLocal(settings: DirectSettings, list: List<Pair<Long, Long>>) {
        settings.localStickers = JSONArray(list.map { JSONObject().put("id", it.first).put("set_id", it.second) }).toString()
    }

    // Stickers in no pack can't be found again later, so they can't be kept (as with the server)
    fun noPack(): Nothing = throw IOException("This sticker isn't in a pack, so it can't be kept")
}
