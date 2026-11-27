package com.q43b.tgflip

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

// A 3×3 menu shaped like the keypad (since 2.0, docs/menus-v2-mockups.html): the number keys 1-9 pick a
// cell at once, or the d-pad and OK. It opens on the middle cell (5), so every cell is one step away.
// Every action has a fixed place: one that doesn't apply stays where it is, greyed out, so the others
// never shift. For menus you act in; lists stay where a value or a chat is chosen.
object KeyGrid {
    // icon: an emoji or symbol; label: a word or two; null = an empty cell; marked: framed (e.g. my reaction)
    class Item(
        val icon: String,
        val label: String,
        val enabled: Boolean = true,
        val marked: Boolean = false,
        val action: () -> Unit,
    )

    private const val CENTER = 4
    private const val CELL_DP = 58

    fun show(context: Context, title: String, items: List<Item?>) {
        require(items.size <= 9)
        val theme = Themes.current(context)
        val p = theme.palette(context)
        val scale = Themes.scale(context)
        fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.resources.displayMetrics).toInt()
        lateinit var dialog: AlertDialog
        val cells = ArrayList<View>()
        val pick = { index: Int ->
            val item = items.getOrNull(index)
            if (item != null && item.enabled) {
                dialog.dismiss()
                item.action()
            }
        }
        val table = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4f), px(4f), px(4f), px(4f))
        }
        for (rowIndex in 0 until 3) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (column in 0 until 3) {
                val index = rowIndex * 3 + column
                val item = items.getOrNull(index)
                val cell = FrameLayout(context).apply {
                    isFocusable = true
                    isClickable = true
                    background = Themer.focusFrame(context)
                    setOnClickListener { pick(index) }
                    alpha = if (item == null || !item.enabled) 0.35f else 1f
                }
                // The key's number in the corner
                cell.addView(TextView(context).apply {
                    tag = "theme:overlay"  // Themer keeps these colors and scales the size itself
                    text = (index + 1).toString()
                    setTextColor(if (item?.marked == true) p.accent else p.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.sizes.smallSp * 0.85f)
                    typeface = theme.frameFont
                    setPadding(px(5f), px(2f), 0, 0)
                }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
                if (item != null) {
                    cell.addView(TextView(context).apply {
                        tag = "theme:overlay"
                        gravity = Gravity.CENTER
                        val icon = android.text.SpannableString(item.icon)
                        icon.setSpan(android.text.style.RelativeSizeSpan(1.6f), 0, icon.length, 0)
                        text = if (item.label.isEmpty()) icon else android.text.SpannableStringBuilder(icon).append("\n").append(item.label)
                        setTextColor(if (item.marked) p.accent else p.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, theme.sizes.smallSp)
                        typeface = theme.frameFont
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                }
                row.addView(cell, LinearLayout.LayoutParams(0, px(CELL_DP * scale), 1f).apply { setMargins(px(2f), px(2f), px(2f), px(2f)) })
                cells += cell
            }
            table.addView(row)
        }
        dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(table)
            .setOnKeyListener { _, keyCode, event ->
                if (keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9) {
                    if (event.action == KeyEvent.ACTION_UP) pick(keyCode - KeyEvent.KEYCODE_1)
                    true
                } else false
            }
            .show()
        Themer.apply(dialog)
        cells[CENTER].requestFocus()
    }

    // "🖼 View photo" (the app's action strings start with their icon) -> icon and words
    fun split(text: String): Pair<String, String> {
        val space = text.indexOf(' ')
        return if (space in 1..4) text.substring(0, space) to text.substring(space + 1).trimEnd('…', '.') else "•" to text
    }
}
