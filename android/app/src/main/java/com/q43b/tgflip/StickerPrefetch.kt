package com.q43b.tgflip

import android.content.Context
import android.os.Process
import android.util.Log
import androidx.core.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

// Settings > Media and Cache > "Get stickers ready in advance" (2.0): while the app is open, a
// background thread fetches the pictures of my sticker packs (all of them, or only the chosen ones;
// Recent and Favorites always) into the sticker cache, so they show at once later. With Animated
// stickers on, animated and video ones are made to move (by the server's module, or in Direct mode by
// the phone itself: that is the slow part this is for). Files are the same StickerLoader saves, at
// the chat's size (the pack screen uses that size too), so whatever is ready is simply found there.
// Works the same in Server and Direct mode (it only uses Backend). It steps aside while a screen is
// loading stickers (onScreen), stops before the sticker cache's limit, and skips what is there already.
object StickerPrefetch {
    enum class Mode(val key: String, val label: Int) {
        OFF("off", R.string.prefetch_off),
        ALL("all", R.string.prefetch_all),
        CHOSEN("chosen", R.string.prefetch_chosen),
    }

    enum class State { IDLE, RUNNING, DONE, FULL, FAILED }

    private const val KEY_MODE = "sticker_prefetch"
    private const val KEY_PACKS = "sticker_prefetch_packs"
    private const val USE_OF_LIMIT = 0.8  // leaves room under the cache limit for everything else

    fun mode(context: Context): Mode =
        Mode.entries.firstOrNull { it.key == prefs(context).getString(KEY_MODE, null) } ?: Mode.OFF

    fun saveMode(context: Context, mode: Mode) {
        prefs(context).edit().putString(KEY_MODE, mode.key).apply()
        restart(context)
    }

    fun chosen(context: Context): Set<String> = prefs(context).getStringSet(KEY_PACKS, null).orEmpty()

    fun saveChosen(context: Context, packs: Set<String>) {
        prefs(context).edit().putStringSet(KEY_PACKS, packs).apply()
        restart(context)
    }

    // Progress, for the settings row
    @Volatile var state = State.IDLE
        private set
    @Volatile var ready = 0
        private set
    @Volatile var total = 0
        private set

    // Screens loading stickers right now (StickerLoader); the background work waits for them
    val onScreen = AtomicInteger()

    private val generation = AtomicInteger()
    private var running: Thread? = null
    private var runningFor: String? = null  // the account it works for

    // From the chat list: starts unless it already runs for this account
    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        val account = Profiles.currentId(app)
        if (running?.isAlive == true && runningFor == account) return
        if (running?.isAlive != true && (state == State.DONE || state == State.FULL) && runningFor == account) return  // done for this run of the app (a failure is tried again)
        launch(app, account)
    }

    // After a setting changed
    @Synchronized
    fun restart(context: Context) {
        val app = context.applicationContext
        launch(app, Profiles.currentId(app))
    }

    private fun launch(app: Context, account: String) {
        val mine = generation.incrementAndGet()
        state = State.IDLE
        ready = 0
        total = 0
        runningFor = account
        if (mode(app) == Mode.OFF || !StickerSetting.showsPictures(app)) {
            running = null
            return
        }
        running = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                work(app, mine)
            } catch (e: Exception) {
                if (generation.get() == mine) state = State.FAILED
                Log.i("StickerPrefetch", "Stopped: $e")
            }
        }, "StickerPrefetch").also { it.start() }
    }

    private fun work(app: Context, mine: Int) {
        val current = { generation.get() == mine }
        val api = Backends.create(app)
        if (!api.hasServer) return
        state = State.RUNNING
        val plays = StickerSetting.plays(app)
        val px = StickerLoader.chatPx(app)
        val packs = listOf("recent", "faved") + when (mode(app)) {
            Mode.ALL -> api.getStickerPacks().map { it.id }
            else -> chosen(app).toList()
        }
        // Each sticker once, in the packs' order (Recent and Favorites first)
        val stickers = LinkedHashMap<Long, StickerInfo>()
        for (pack in packs) {
            if (!current()) return
            try {
                api.getStickerPack(pack).forEach { stickers.putIfAbsent(it.id, it) }
            } catch (e: IOException) {
                // A pack that is gone, or no connection for now: the others still get ready
            }
        }
        total = stickers.size
        val dir = MediaCache.folder(app, "stickers")
        val limit = (if (MediaCache.separateStickers(app)) MediaCache.stickerMaxMb(app) else MediaCache.maxMb(app)) * 1024L * 1024
        var used = if (MediaCache.separateStickers(app)) MediaCache.stickerBytes(app) else MediaCache.sizeBytes(app)
        var made = 0
        val started = System.currentTimeMillis()
        for (s in stickers.values) {
            if (!current()) return
            val moving = plays && (s.kind == "animated" || s.kind == "video")
            val anim = File(dir, "${s.id}_${px}_anim.webp")
            val still = File(dir, "${s.id}_$px.png")
            if ((moving && anim.exists()) || (!moving && still.exists())) {
                ready++
                continue
            }
            if (limit > 0 && used > limit * USE_OF_LIMIT) {
                state = State.FULL
                return
            }
            // A screen showing stickers goes first
            while (onScreen.get() > 0 && current()) Thread.sleep(300)
            val bytes = try {
                api.getSticker(s.id, px, null, null, animated = moving)
            } catch (e: IOException) {
                null
            } ?: continue
            // A still answer to an animated question (no module on the server) is the still picture
            val file = if (moving && isWebp(bytes)) anim else still
            if (file === still && still.exists()) {
                ready++
                continue
            }
            save(file, bytes)
            used += bytes.size
            made++
            ready++
        }
        if (current()) {
            state = State.DONE
            if (made > 0) Log.i("StickerPrefetch", "Got $made stickers ready in ${(System.currentTimeMillis() - started) / 1000} s")
        }
    }

    private fun isWebp(bytes: ByteArray) = bytes.size > 12 &&
        String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"

    private fun save(file: File, bytes: ByteArray) {
        try {
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try {
                out.write(bytes)
                atomic.finishWrite(out)
            } catch (e: IOException) {
                atomic.failWrite(out)
            }
        } catch (e: IOException) {
            // Not saved: it is fetched when shown, as before
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
