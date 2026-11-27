package com.q43b.tgflip

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.view.TextureView
import android.widget.TextView
import java.io.File

// The chat screen's rows. A message with media has two: its message row and, under it, a media row
// that is drawn as part of the same message: indented behind a bar in the theme's media color, with
// no padding or divider between the two (the divider comes after the pair). When one row of a pair has
// the focus, the other gets a faint tint of the focus color, so both read as one message while the
// focused one (drawn by the list's selector) stays the clear target of OK. rows is the adapter's own list.
class MessageRowAdapter(
    context: Context,
    rows: MutableList<CharSequence>,
    private val gifPlayer: GifPlayer,
    private val infoAt: (Int) -> Info,
) : ArrayAdapter<CharSequence>(context, R.layout.message_row, R.id.text, rows) {

    // media: this is a media row. partnerBelow: the next row belongs to the same message.
    // partnerAbove: the previous row does. partnerFocused: the other row of this message has the
    // focus (and the list has it). sticker: a picture for a sticker's media row.
    class Info(
        val media: Boolean = false,
        val partnerBelow: Boolean = false,
        val partnerAbove: Boolean = false,
        val partnerFocused: Boolean = false,
        val sticker: Drawable? = null,
        val gifPlaying: File? = null,  // a GIF to play in this row (its message has the focus)
        val gifWidth: Int = 0,
        val gifHeight: Int = 0,
        val bubble: Bubble = Bubble.NONE,  // the Bubbles chat style: the message in a box, left or right
        val time: String? = null,  // the time column of a message row
        val oneLine: Boolean = false,  // Inbox style: one line, cut with …
        val mine: Boolean = false,  // my message: indented, with a bar in the accent color
        val day: Boolean = false,  // a day separator: centered, small, not selectable
        val write: Boolean = false,  // "✎ Write a message…": in the secondary color
    )

    enum class Bubble { NONE, THEIRS, MINE }

    // Day separators can't be highlighted: the d-pad steps over them
    override fun areAllItemsEnabled() = false

    override fun isEnabled(position: Int) = !infoAt(position).day

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = super.getView(position, convertView, parent) as MessageRowLayout
        val info = infoAt(position)
        val theme = Themes.current(context)
        val palette = theme.palette(context)
        val playing = info.gifPlaying
        val gifView = row.findViewById<TextureView>(R.id.gif)
        if (playing == null) {
            gifPlayer.releaseIfOn(gifView)
            gifView.visibility = View.GONE
        } else {
            // As wide as a sticker (times the UI size), as tall as the GIF's shape asks
            val width = scaled(GIF_WIDTH_DP)
            val height = if (info.gifWidth > 0) width * info.gifHeight / info.gifWidth else width
            if (gifView.layoutParams.width != width || gifView.layoutParams.height != height) {
                gifView.layoutParams = gifView.layoutParams.apply { this.width = width; this.height = height }
            }
            gifView.visibility = View.VISIBLE
            gifPlayer.show(gifView, playing)
        }
        row.findViewById<ImageView>(R.id.sticker).apply {
            // 96dp times the UI size, so a small UI doesn't leave huge pictures
            val side = scaled(StickerLoader.CHAT_SIZE_DP)
            if (layoutParams.width != side) layoutParams = layoutParams.apply { width = side; height = side }
            setImageDrawable(info.sticker)
            visibility = if (info.sticker == null || playing != null) View.GONE else View.VISIBLE
        }
        row.findViewById<View>(R.id.bar).apply {
            visibility = if (info.media || info.mine) View.VISIBLE else View.GONE
            setBackgroundColor(if (info.media) palette.media else palette.accent)
            // My messages sit further in (their media rows too), so they read apart from others'
            (layoutParams as ViewGroup.MarginLayoutParams).let { lp ->
                val start = dp(if (info.mine) MINE_INDENT_DP + if (info.media) MEDIA_INDENT_DP else 0 else MEDIA_INDENT_DP)
                if (lp.marginStart != start) layoutParams = lp.apply { marginStart = start }
            }
        }
        row.findViewById<TextView>(R.id.time).apply {
            text = info.time
            visibility = if (info.time == null) View.GONE else View.VISIBLE
            setTextColor(palette.textSecondary)
            // The theme's small size (the list styles every text in a row like the message itself)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, theme.sizes.smallSp * Themes.scale(context))
        }
        row.findViewById<TextView>(R.id.text).apply {
            setTextColor(when {
                info.media -> palette.media
                info.day || info.write -> palette.textSecondary
                else -> palette.text
            })
            gravity = if (info.day) android.view.Gravity.CENTER_HORIZONTAL else android.view.Gravity.START
            maxLines = if (info.oneLine) 1 else Int.MAX_VALUE
            ellipsize = if (info.oneLine) android.text.TextUtils.TruncateAt.END else null
            // Smaller than a message (the theme's small size times the UI size), and back for other rows
            val original = getTag(R.id.theme_original_size) as? Float ?: textSize.also { setTag(R.id.theme_original_size, it) }
            if (info.day) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Themes.current(context).sizes.smallSp * Themes.scale(context))
            else if (textSize != original) setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, original)
        }
        // The two rows of a message sit close together: no padding where they meet
        val pad = Themer.rowPaddingPx(context)
        row.setPaddingRelative(row.paddingStart, if (info.partnerAbove) 0 else pad, row.paddingEnd, if (info.partnerBelow) 0 else pad)
        // Bubbles: the row's content becomes a box as wide as it needs, on its side; the text no longer
        // stretches (so the box hugs it), and the far side keeps a gap so the sides read apart
        val content = row.findViewById<ViewGroup>(R.id.content)
        val text = row.findViewById<TextView>(R.id.text)
        val boxed = info.bubble != Bubble.NONE
        content.background = if (boxed) Themer.bubble(context, info.bubble == Bubble.MINE) else null
        val boxPad = if (boxed) dp(BOX_PAD_DP) else 0
        content.setPadding(boxPad, if (boxed) dp(2) else 0, boxPad, if (boxed) dp(2) else 0)
        (content.layoutParams as LinearLayout.LayoutParams).let { lp ->
            val width = if (boxed) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            val far = if (boxed) dp(BOX_GAP_DP) else 0
            val start = if (info.bubble == Bubble.MINE) far else 0
            val end = if (info.bubble == Bubble.THEIRS) far else 0
            if (lp.width != width || lp.marginStart != start || lp.marginEnd != end) {
                content.layoutParams = lp.apply { this.width = width; marginStart = start; marginEnd = end }
            }
        }
        row.gravity = (if (info.bubble == Bubble.MINE) android.view.Gravity.END else android.view.Gravity.START) or android.view.Gravity.CENTER_VERTICAL
        (text.layoutParams as LinearLayout.LayoutParams).let { lp ->
            val width = if (boxed) ViewGroup.LayoutParams.WRAP_CONTENT else 0
            val weight = if (boxed) 0f else 1f
            if (lp.width != width || lp.weight != weight) text.layoutParams = lp.apply { this.width = width; this.weight = weight }
        }
        // The divider after the message (or the pair), not between its rows; boxes need none
        val divider = if (info.partnerBelow || boxed) null else Themer.newDivider(context)
        row.divider = divider?.first
        row.dividerHeight = divider?.second ?: 0
        // Faint tint behind the partner of the focused row
        if (info.partnerFocused) row.setBackgroundColor(Color.argb(TINT_ALPHA, Color.red(palette.focus), Color.green(palette.focus), Color.blue(palette.focus)))
        else row.background = null
        return row
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun scaled(valueDp: Int) = (valueDp * Themes.scale(context) * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val MINE_INDENT_DP = 20
        const val GIF_WIDTH_DP = 128  // as in message_row.xml
        const val BOX_PAD_DP = 6
        const val BOX_GAP_DP = 40  // the far side of a box stays free
        const val MEDIA_INDENT_DP = 12  // as the bar's marginStart in message_row.xml
        const val TINT_ALPHA = 64  // about 25% of the focus color: visible, but clearly weaker than the focus itself
    }
}
