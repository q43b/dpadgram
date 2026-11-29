package com.q43b.tgflip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

// Settings > Look > Theme colors: the chosen theme's colors, each one changeable (ThemeColors).
// Only the set the phone shows now (light or dark): to edit the other, switch the phone's mode.
// A row per color ("■ Text · #33FF33 ✎", ✎ = changed), OK: the theme's own, a custom #RRGGBB,
// or a ready color. The last row resets them all. A change repaints this screen at once; on
// leaving, the app starts over (screens read some colors once) and comes back to Look.
class ThemeColorsActivity : AppCompatActivity() {
    private lateinit var adapter: ArrayAdapter<CharSequence>
    private lateinit var list: ListView
    private var changed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings_group)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        list = findViewById(R.id.group_list)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val key = ThemeColors.KEYS.getOrNull(position)
            if (key != null) pick(key) else confirmReset()
        }
        list.requestFocus()
        showRows()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // With changes, leaving starts the app over so every screen takes the new colors
    override fun finish() {
        if (!changed) return super.finish()
        changed = false
        ThemeMenu.restart(this, listOf(Intent(this, SettingsActivity::class.java),
            SettingsGroupActivity.intentFor(this, SettingsGroupActivity.Group.LOOK)))
    }

    private val night get() = Theme.isNight(this)
    private val themeId get() = Themes.current(this).id

    private fun showRows() {
        val theme = Themes.current(this)
        val mode = getString(if (night) R.string.colors_dark else R.string.colors_light)
        findViewById<TextView>(R.id.group_title).text = getString(R.string.colors_title, theme.name, mode)
        val selected = list.selectedItemPosition
        val palette = theme.palette(this)
        adapter.clear()
        ThemeColors.KEYS.forEach { key ->
            val mark = if (ThemeColors.edited(this, themeId, night, key.json) != null) " ✎" else ""
            adapter.add(swatchLine(key.of(palette), getString(key.label) + " · " + ThemeColors.hex(key.of(palette)) + mark))
        }
        adapter.add(getString(R.string.colors_reset))
        if (selected in 0 until adapter.count) list.setSelection(selected)
    }

    // The theme's own color first, then typing one, then the ready ones
    private fun pick(key: ThemeColors.Key) {
        val own = key.of(Themes.currentPlain(this).palette(this))
        val items = mutableListOf<CharSequence>(
            swatchLine(own, getString(R.string.colors_own, ThemeColors.hex(own))),
            getString(R.string.colors_custom),
        )
        ThemeColors.SWATCHES.forEach { (name, rgb) -> items.add(swatchLine(rgb, getString(name) + " · " + ThemeColors.hex(rgb))) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(key.label)
            .setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, items)) { _, which ->
                when (which) {
                    0 -> save(key, null)
                    1 -> askHex(key)
                    else -> save(key, ThemeColors.SWATCHES[which - 2].second or OPAQUE)
                }
            }
            .show()
        Themer.apply(dialog)
        dialog.listView.wrapAround()
    }

    private fun askHex(key: ThemeColors.Key) {
        val now = key.of(Themes.current(this).palette(this))
        MessageMenu.askText(this, getString(R.string.colors_custom_title, getString(key.label)), ThemeColors.hex(now),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) { text ->
            val color = ThemeColors.parse(text)
            if (color == null) {
                Toast.makeText(this, R.string.colors_custom_invalid, Toast.LENGTH_LONG).show()
            } else {
                save(key, color)
            }
        }
    }

    // null = back to the theme's own
    private fun save(key: ThemeColors.Key, color: Int?) {
        ThemeColors.set(this, themeId, night, key.json, color)
        changed = true
        Themer.apply(this)
        showRows()
    }

    private fun confirmReset() {
        if (!ThemeColors.hasEdits(this, themeId)) {
            Toast.makeText(this, R.string.colors_nothing_to_reset, Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setMessage(getString(R.string.colors_reset_question, Themes.current(this).name))
            .setPositiveButton(R.string.colors_reset_yes) { _, _ ->
                ThemeColors.reset(this, themeId)
                changed = true
                Themer.apply(this)
                showRows()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        Themer.apply(dialog)
    }

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()

        // "■ name": the square in the color itself (spans stay over Themer's text color)
        fun swatchLine(color: Int, text: String): CharSequence = SpannableStringBuilder("■ ").apply {
            setSpan(ForegroundColorSpan(color or OPAQUE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(text)
        }

        fun open(context: Context) = context.startActivity(Intent(context, ThemeColorsActivity::class.java))
    }
}
