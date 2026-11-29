package com.q43b.tgflip

import android.content.Context
import android.graphics.Color
import androidx.annotation.StringRes
import org.json.JSONException
import org.json.JSONObject

// The owner's own colors for a theme (Settings > Look > Theme colors), kept per theme and per
// light/dark in the settings prefs as `theme_colors_<id>` = {"light": {key: "#RRGGBB"}, "dark": {...}}:
// the same keys and values as a theme.json's palettes, laid over the theme's own when it loads
// (Theme.withColors). Reset forgets them. A theme's own file is never changed, so updating a theme
// keeps the edits.
object ThemeColors {
    // Every color a palette has, in the editor's order, with the name the editor shows
    class Key(val json: String, @StringRes val label: Int, val of: (Theme.Palette) -> Int)

    val KEYS = listOf(
        Key("background", R.string.color_background) { it.background },
        Key("text", R.string.color_text) { it.text },
        Key("text_secondary", R.string.color_text_secondary) { it.textSecondary },
        Key("bar", R.string.color_bar) { it.bar },
        Key("bar_text", R.string.color_bar_text) { it.barText },
        Key("focus", R.string.color_focus) { it.focus },
        Key("focus_outline", R.string.color_focus_outline) { it.focusOutline },
        Key("divider", R.string.color_divider) { it.divider },
        Key("accent", R.string.color_accent) { it.accent },
        Key("media", R.string.color_media) { it.media },
        Key("connecting", R.string.color_connecting) { it.connecting },
        Key("connected", R.string.color_connected) { it.connected },
        Key("offline", R.string.color_offline) { it.offline },
    )

    // Ready colors for the picker: a name and the color
    val SWATCHES = listOf(
        R.string.swatch_white to 0xFFFFFF, R.string.swatch_light_grey to 0xCCCCCC, R.string.swatch_grey to 0x888888,
        R.string.swatch_dark_grey to 0x333333, R.string.swatch_black to 0x000000,
        R.string.swatch_pink to 0xFF8AB8, R.string.swatch_sakura to 0xF8BBD0, R.string.swatch_red to 0xE53935,
        R.string.swatch_orange to 0xFB8C00, R.string.swatch_yellow to 0xFDD835, R.string.swatch_green to 0x43A047,
        R.string.swatch_terminal_green to 0x33FF33, R.string.swatch_cyan to 0x00ACC1, R.string.swatch_blue to 0x1E88E5,
        R.string.swatch_navy to 0x1A237E, R.string.swatch_purple to 0x8E24AA, R.string.swatch_lavender to 0xC9B6F2,
        R.string.swatch_brown to 0x6D4C41, R.string.swatch_cream to 0xFFF9F2,
    )

    private fun prefsKey(themeId: String) = "theme_colors_$themeId"
    private fun mode(night: Boolean) = if (night) "dark" else "light"

    private fun all(context: Context, themeId: String): JSONObject = try {
        JSONObject(prefs(context).getString(prefsKey(themeId), null) ?: "{}")
    } catch (e: JSONException) {
        JSONObject()
    }

    // The theme with its edits, for Themes.current
    fun applyTo(context: Context, theme: Theme): Theme {
        val edits = all(context, theme.id)
        return theme.withColors(edits.optJSONObject("light"), edits.optJSONObject("dark"))
    }

    // The edited color for a key in one set, or null when it is the theme's own
    fun edited(context: Context, themeId: String, night: Boolean, key: String): Int? =
        all(context, themeId).optJSONObject(mode(night))?.optString(key)?.takeIf { it.isNotEmpty() }?.let {
            try { Color.parseColor(it) } catch (e: IllegalArgumentException) { null }
        }

    fun hasEdits(context: Context, themeId: String) =
        listOf("light", "dark").any { (all(context, themeId).optJSONObject(it)?.length() ?: 0) > 0 }

    // color null = back to the theme's own
    fun set(context: Context, themeId: String, night: Boolean, key: String, color: Int?) {
        val edits = all(context, themeId)
        val set = edits.optJSONObject(mode(night)) ?: JSONObject()
        if (color == null) set.remove(key) else set.put(key, hex(color))
        edits.put(mode(night), set)
        prefs(context).edit().putString(prefsKey(themeId), edits.toString()).apply()
        Themes.reload()
    }

    // Forgets every edit of the theme, light and dark
    fun reset(context: Context, themeId: String) {
        prefs(context).edit().remove(prefsKey(themeId)).apply()
        Themes.reload()
    }

    fun hex(color: Int) = String.format("#%06X", color and 0xFFFFFF)

    // "#RRGGBB" or "RRGGBB" (any case); anything else is null
    fun parse(text: String): Int? {
        val clean = text.trim().removePrefix("#")
        if (!Regex("[0-9a-fA-F]{6}").matches(clean)) return null
        return Color.parseColor("#$clean")
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
