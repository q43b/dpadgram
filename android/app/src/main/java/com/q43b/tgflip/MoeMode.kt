package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

// Moe mode (docs/moe-mode-plan.md): a picture from MoePool behind every screen, with any theme.
// Themer.apply calls attach() each time a screen starts; the screen keeps its picture while it
// lives (coming back to it shows the same one), a new screen draws the next. The picture is
// part of the window's background: lists and rows have none of their own, bars cover it.
// Pictures are decoded on a background thread (the screen shows its plain color meanwhile)
// and the last few are kept decoded, so going back is instant.
object MoeMode {
    private const val KEY = "moe_mode"
    private const val KEPT = 3  // decoded pictures kept: about 1.6 MB each at 480x854

    // Screens that keep their own look: the photo viewer and the video player (black)
    private val SKIPPED: Set<Class<*>> = setOf(ImageActivity::class.java, VideoActivity::class.java)

    private val chosen = WeakHashMap<Activity, File>()  // each open screen's picture
    private val decoded = LruCache<String, Bitmap>(KEPT)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun isOn(context: Context) = prefs(context).getBoolean(KEY, false)

    fun save(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // The window background for this screen: the theme's color, plus a picture while Moe mode is on
    fun background(activity: Activity, color: Int): Drawable? {
        if (!isOn(activity) || activity.javaClass in SKIPPED) return null
        // The screen's own picture while it is still in the pool and shown, else the next one
        val kept = chosen[activity]?.let { file -> MoePool.list(activity).firstOrNull { it.file == file && it.shown } }
        val picture = kept ?: pickFor(activity) ?: return null
        val file = picture.file
        val drawable = MoeDrawable(color, picture.style)
        followBars(activity, drawable)
        val cached = decoded.get(file.path)
        if (cached != null) {
            drawable.bitmap = cached
        } else {
            worker.execute {
                val bitmap = try {
                    BitmapFactory.decodeFile(file.path)
                } catch (e: OutOfMemoryError) {
                    null
                } ?: return@execute
                decoded.put(file.path, bitmap)
                main.post { drawable.bitmap = bitmap }
            }
        }
        return drawable
    }

    private fun pickFor(activity: Activity): MoePool.Picture? =
        MoePool.next(activity)?.also { chosen[activity] = it.file }

    // A corner mascot stands on the highest bar at the bottom (soft keys, tabs, the message box),
    // following them as they show and hide
    private fun followBars(activity: Activity, drawable: MoeDrawable) {
        val root = activity.window.decorView
        val bars = ArrayList<View>()
        fun collect(view: View) {
            if (view.tag == "theme:bar") bars.add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        collect(root)
        val where = IntArray(2)
        fun update() {
            val height = root.height
            var floor = height
            for (bar in bars) {
                if (!bar.isShown || bar.height == 0) continue
                bar.getLocationInWindow(where)
                if (where[1] > height / 2) floor = min(floor, where[1])
            }
            drawable.floor = floor
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener { update() }
        root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        drawable.onReplaced = { root.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        update()
    }

    // Corner mascot: at most this share of the screen's width and height, in the bottom-right corner
    private const val CORNER_W = 0.45f
    private const val CORNER_H = 0.40f
    // Faded background: the theme's background laid over the picture at this strength (0-255)
    private const val FADE = 191  // 75%

    class MoeDrawable(private val color: Int, private val style: MoePool.Style) : Drawable() {
        var bitmap: Bitmap? = null
            set(value) { field = value; invalidateSelf() }
        var floor = Int.MAX_VALUE  // where the bars at the bottom start, in window pixels
            set(value) { if (field != value) { field = value; invalidateSelf() } }
        var onReplaced: (() -> Unit)? = null

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val fill = Paint().apply { this.color = this@MoeDrawable.color }
        private val fade = Paint().apply {
            this.color = this@MoeDrawable.color
            alpha = FADE
        }
        private val src = Rect()
        private val dst = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            canvas.drawRect(b, fill)
            val picture = bitmap ?: return
            val w = picture.width.toFloat()
            val h = picture.height.toFloat()
            when (style) {
                MoePool.Style.BACKGROUND -> {
                    // Cut to the screen's shape around its middle, then faded
                    val scale = max(b.width() / w, b.height() / h)
                    val cutW = b.width() / scale
                    val cutH = b.height() / scale
                    val left = ((w - cutW) / 2).toInt()
                    val top = ((h - cutH) / 2).toInt()
                    src.set(left, top, left + cutW.toInt(), top + cutH.toInt())
                    dst.set(b)
                    canvas.drawBitmap(picture, src, dst, paint)
                    canvas.drawRect(b, fade)
                }
                MoePool.Style.CORNER -> {
                    val bottom = min(b.bottom, floor).toFloat()
                    val scale = min(b.width() * CORNER_W / w, b.height() * CORNER_H / h)
                    dst.set(b.right - w * scale, bottom - h * scale, b.right.toFloat(), bottom)
                    canvas.drawBitmap(picture, null, dst, paint)
                }
            }
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }
}
