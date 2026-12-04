package com.q43b.tgflip

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import org.json.JSONObject
import java.io.File

// A theme (docs/themes-plan.md): data only, never code. theme.json fills in colors and sizes
// and picks among the shapes the app knows how to draw (Themer paints the screens from it).
// Format 1 only ever grows: unknown keys are ignored, missing ones come from `base` (for
// downloaded themes, the built-in themes), so a theme made for a newer app still works.
class Theme(
    val id: String,
    val name: String,
    val version: String,
    val light: Palette,
    val dark: Palette,
    val shapes: Shapes,
    val sizes: Sizes,
    val frameFont: Typeface?,  // titles, bars, menus, lists; null = the phone's font
    val textFont: Typeface?,  // message text and the message box; null = the phone's font
) {
    class Palette(
        val background: Int, val text: Int, val textSecondary: Int,
        val bar: Int, val barText: Int,
        val focus: Int, val focusOutline: Int, val divider: Int, val accent: Int,
        val connecting: Int, val connected: Int, val offline: Int,
        val media: Int = text,  // the bar and text of media rows in chats; a theme without it uses the text color
    )

    class Shapes(
        val focus: String,  // fill, frame, marker
        val corners: String,  // square, round, notch
        val outlineDp: Float,
        val divider: String,  // solid, dashed, none
        val dividerDp: Float,
        val activeTab: String,  // bar: the open tab is plain bar, the other boxed; box: the open one boxed
    )

    class Sizes(val textSp: Float, val smallSp: Float, val titleSp: Float, val rowPaddingDp: Float)

    fun palette(context: Context): Palette = if (isNight(context)) dark else light

    // The same theme with the owner's own colors laid over its palettes (ThemeColors): the same
    // keys and "#RRGGBB" values as theme.json; keys left out keep the theme's color
    fun withColors(lightColors: JSONObject?, darkColors: JSONObject?): Theme =
        if (lightColors == null && darkColors == null) this
        else Theme(id, name, version, palette(lightColors, light, ownMedia = true), palette(darkColors, dark, ownMedia = true),
            shapes, sizes, frameFont, textFont)

    companion object {
        const val FORMAT = 1

        fun isNight(context: Context) =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

        // fontFile opens a font named in theme.json (inside the theme's folder), or gives null
        fun parse(json: JSONObject, base: Theme?, fontFile: (String) -> Typeface?): Theme {
            val palettes = json.optJSONObject("palettes")
            val shapes = json.optJSONObject("shapes") ?: JSONObject()
            val sizes = json.optJSONObject("sizes") ?: JSONObject()
            val fonts = json.optJSONObject("fonts") ?: JSONObject()
            return Theme(
                id = json.optString("id", base?.id ?: "theme"),
                name = json.optString("name", base?.name ?: "Theme"),
                version = json.optString("version", base?.version ?: "1.0.0"),
                light = palette(palettes?.optJSONObject("light"), base?.light ?: DEFAULT_PALETTE),
                dark = palette(palettes?.optJSONObject("dark"), base?.dark ?: DEFAULT_PALETTE),
                shapes = Shapes(
                    focus = shapes.optString("focus", base?.shapes?.focus ?: "fill"),
                    corners = shapes.optString("corners", base?.shapes?.corners ?: "square"),
                    outlineDp = shapes.optDouble("outline_dp", (base?.shapes?.outlineDp ?: 2f).toDouble()).toFloat(),
                    divider = shapes.optString("divider", base?.shapes?.divider ?: "solid"),
                    dividerDp = shapes.optDouble("divider_dp", (base?.shapes?.dividerDp ?: 1f).toDouble()).toFloat(),
                    activeTab = shapes.optString("active_tab", base?.shapes?.activeTab ?: "bar"),
                ),
                sizes = Sizes(
                    textSp = size(sizes, "text_sp", base?.sizes?.textSp ?: 16f),
                    smallSp = size(sizes, "small_sp", base?.sizes?.smallSp ?: 13f),
                    titleSp = size(sizes, "title_sp", base?.sizes?.titleSp ?: 18f),
                    rowPaddingDp = size(sizes, "row_padding_dp", base?.sizes?.rowPaddingDp ?: 6f),
                ),
                frameFont = font(fonts, "frame", fontFile, base?.frameFont),
                textFont = font(fonts, "text", fontFile, base?.textFont),
            )
        }

        // ownMedia: a missing media color stays base's (color edits) instead of following the text (theme.json)
        private fun palette(json: JSONObject?, base: Palette, ownMedia: Boolean = false): Palette {
            fun color(key: String, fallback: Int): Int = try {
                json?.optString(key)?.takeIf { it.isNotEmpty() }?.let(Color::parseColor) ?: fallback
            } catch (e: IllegalArgumentException) {
                fallback  // not a color: keep the base theme's
            }
            val text = color("text", base.text)
            return Palette(
                background = color("background", base.background), text = text,
                media = color("media", if (ownMedia) base.media else text),
                textSecondary = color("text_secondary", base.textSecondary),
                bar = color("bar", base.bar), barText = color("bar_text", base.barText),
                focus = color("focus", base.focus), focusOutline = color("focus_outline", base.focusOutline),
                divider = color("divider", base.divider), accent = color("accent", base.accent),
                connecting = color("connecting", base.connecting), connected = color("connected", base.connected),
                offline = color("offline", base.offline),
            )
        }

        // Sizes are kept within reason, so a theme can't make the app unusable
        private fun size(json: JSONObject, key: String, fallback: Float): Float =
            json.optDouble(key, fallback.toDouble()).toFloat().takeIf { it in 0f..48f } ?: fallback

        // A key set to null means the phone's own font; a font without the Russian alphabet
        // (the owner's chats are in Russian) is refused and the phone's font used instead
        private fun font(json: JSONObject, key: String, fontFile: (String) -> Typeface?, fallback: Typeface?): Typeface? {
            if (!json.has(key)) return fallback
            if (json.isNull(key)) return null
            val typeface = fontFile(json.getString(key)) ?: return fallback
            val paint = Paint().apply { this.typeface = typeface }
            return if ("АБЖЯабжя".all { paint.hasGlyph(it.toString()) }) typeface else {
                Log.i("TGFlip", "Theme font ${json.getString(key)} has no Russian letters: using the phone's")
                null
            }
        }

        // Only for keys even the built-in theme leaves out: plain black on white
        private val DEFAULT_PALETTE = Palette(
            background = Color.WHITE, text = Color.BLACK, textSecondary = Color.DKGRAY,
            bar = Color.DKGRAY, barText = Color.WHITE, focus = Color.LTGRAY, focusOutline = Color.BLACK,
            divider = Color.LTGRAY, accent = Color.RED,
            connecting = Color.GRAY, connected = Color.rgb(0x2E, 0x7D, 0x32), offline = Color.rgb(0xC6, 0x28, 0x28),
        )
    }
}

// The theme in use, and the UI size. The built-in themes live in assets/themes/<id>/: Slate, the
// default since 2.0 (neutral, the phone's own font), Pixel (the default before), and since 2.0 also the
// themes that were only on servers before (Classic, Terminal, Sketchbook; owner: all themes so far come
// with the app). Installed themes
// (ThemeInstaller: from a file, or from a server's themes_host module) in filesDir/themes/<id>/, the
// same folder format. A theme never chosen, or a chosen one that's gone or broken, is Slate.
object Themes {
    private val BUILT_INS = listOf("slate", "pixel", "classic", "terminal", "sketchbook", "moe")  // the first is the default, and every theme's base
    private const val KEY_THEME = "theme_id"
    private const val KEY_UI_SIZE = "ui_size"
    const val DEFAULT_UI_SIZE = 70  // since 2.0 (owner): fits more on the small screen
    val UI_SIZES = listOf(50, 60, 70, 80, 90, 100, 115, 130)  // percent (50-70 since 2.0); Custom… takes any in UI_SIZE_RANGE
    val UI_SIZE_RANGE = 50..200

    @Volatile private var builtIns: List<Theme>? = null
    @Volatile private var chosen: Theme? = null  // with the owner's color edits
    @Volatile private var chosenPlain: Theme? = null  // as the theme itself has it

    fun current(context: Context): Theme = chosen ?: synchronized(this) {
        chosen ?: run {
            val app = context.applicationContext
            val id = prefs(app).getString(KEY_THEME, null)
            val plain = builtIns(app).firstOrNull { it.id == id } ?: id?.let { load(app, it) } ?: builtIn(app)
            chosenPlain = plain
            ThemeColors.applyTo(app, plain)
        }.also { chosen = it }
    }

    // The theme in use without the color edits: what "The theme's own" and Reset go back to
    fun currentPlain(context: Context): Theme {
        current(context)
        return chosenPlain ?: current(context)
    }

    // After a color edit: the next current() lays the edits over again
    fun reload() {
        chosen = null
    }

    // The default (Slate): what a theme leaves out comes from it
    fun builtIn(context: Context): Theme = builtIns(context).first()

    fun builtIns(context: Context): List<Theme> = builtIns ?: synchronized(this) {
        builtIns ?: run {
            val app = context.applicationContext
            val default = loadBuiltIn(app, BUILT_INS.first(), base = null)
            // Copies installed earlier from a server are no longer needed: the app has them now
            BUILT_INS.forEach { File(folder(app), it).deleteRecursively() }
            listOf(default) + BUILT_INS.drop(1).map { loadBuiltIn(app, it, base = default) }
        }.also { builtIns = it }
    }

    // The built-in themes first, then the installed ones by name
    fun all(context: Context): List<Theme> {
        val installed = folder(context).listFiles()?.filter { it.isDirectory && !it.name.endsWith(".new") }
            ?.mapNotNull { load(context, it.name) }.orEmpty()
        return builtIns(context) + installed.filter { theme -> builtIns(context).none { it.id == theme.id } }.sortedBy { it.name.lowercase() }
    }

    fun isBuiltIn(context: Context, theme: Theme) = isBuiltInId(context, theme.id)

    fun isBuiltInId(context: Context, id: String) = builtIns(context).any { it.id == id }

    fun choose(context: Context, id: String) {
        prefs(context).edit().putString(KEY_THEME, id).apply()
        chosen = null
    }

    fun remove(context: Context, id: String) {
        File(folder(context), id).deleteRecursively()
        ThemeColors.reset(context, id)  // its color edits go with it
        if (prefs(context).getString(KEY_THEME, null) == id) prefs(context).edit().remove(KEY_THEME).apply()
        chosen = null
    }

    // Where installed themes are kept: filesDir/themes/<id>/
    fun folder(context: Context) = File(context.filesDir, "themes")

    // An installed theme, on top of the built-in one (keys it leaves out come from Slate);
    // null when it's missing or broken
    fun load(context: Context, id: String): Theme? {
        val dir = File(folder(context), id)
        return try {
            val json = JSONObject(File(dir, "theme.json").readText())
            Theme.parse(json, builtIn(context)) { path ->
                val file = File(dir, path).canonicalFile
                if (file.path.startsWith(dir.canonicalPath + File.separator) && file.isFile) {
                    try { Typeface.createFromFile(file) } catch (e: RuntimeException) { null }
                } else {
                    null  // outside the theme's folder, or missing
                }
            }
        } catch (e: Exception) {
            Log.i("TGFlip", "Theme $id can't be loaded: $e")
            null
        }
    }

    private fun loadBuiltIn(context: Context, id: String, base: Theme?): Theme {
        val folder = "themes/$id"
        val json = context.assets.open("$folder/theme.json").bufferedReader().use { it.readText() }
        return Theme.parse(JSONObject(json), base) { path ->
            try {
                Typeface.createFromAsset(context.assets, "$folder/$path")
            } catch (e: RuntimeException) {
                null
            }
        }
    }

    // Every theme size is multiplied by this (Appearance > UI size)
    fun scale(context: Context): Float = uiSize(context) / 100f

    fun uiSize(context: Context): Int = prefs(context).getInt(KEY_UI_SIZE, DEFAULT_UI_SIZE).coerceIn(UI_SIZE_RANGE)

    fun saveUiSize(context: Context, percent: Int) = prefs(context).edit().putInt(KEY_UI_SIZE, percent).apply()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
