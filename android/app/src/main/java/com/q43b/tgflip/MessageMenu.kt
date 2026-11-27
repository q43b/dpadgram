package com.q43b.tgflip

import android.content.Context
import android.text.InputType
import android.widget.EditText
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog

// One entry in the menu that OK on a message opens.
// To add a feature (forward, reaction, delete, edit), add one more MessageAction
// to the list in ChatActivity. isAvailable hides it where it does not apply,
// e.g. edit: isAvailable = { it.out } for own messages only.
class MessageAction(
    @StringRes val label: Int,
    val isAvailable: (Message) -> Boolean = { true },
    val perform: (Message) -> Unit,
)

object MessageMenu {
    fun show(context: Context, title: String, message: Message, actions: List<MessageAction>) {
        val available = actions.filter { it.isAvailable(message) }
        if (available.isEmpty()) return
        choose(context, title, available.map { context.getString(it.label) }) { which ->
            available[which].perform(message)
        }
    }

    // A plain list dialog: Up/Down to choose (wrapping around at the ends, like every
    // list in the app), OK to pick, Back to close without picking. Also used for
    // follow-up choices, like where to forward or how to delete. New pop-up lists should
    // use this, or call wrapAround() on their dialog's listView after show().
    fun choose(context: Context, title: String, items: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(context)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, which -> onPick(which) }
            .show()
            .also { Themer.apply(it) }
            .listView.wrapAround()
    }

    // A one-field text dialog (a phrase, a folder name, a number, ...); blank text is ignored
    fun askText(
        context: Context,
        title: String,
        initial: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        onDone: (String) -> Unit,
    ) {
        val input = EditText(context)
        input.inputType = inputType
        input.setText(initial)
        input.setSelection(input.text.length)
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) onDone(text)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }
}

// The message menu (since 2.0, docs/chat-screen-v2-plan.md): a row of reactions on top (Left/Right
// picks, OK sets one or takes mine back, ＋ opens the full list), then a short list of actions. The
// reactions may arrive after it opens (setReactions); without any (not loaded, none allowed, or the
// message can't have them) there is no row. Up on the list's first entry goes to the row.
class ReactionMenu(
    private val context: Context,
    title: String,
    entries: List<String>,
    private val mine: Set<String>,
    private val onReact: (String) -> Unit,
    private val onAllReactions: () -> Unit,
    onPick: (Int) -> Unit,
) {
    private val strip = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_HORIZONTAL
        visibility = android.view.View.GONE
    }
    private val list = WrapListView(context).apply {
        adapter = android.widget.ArrayAdapter(context, android.R.layout.simple_list_item_1, entries)
        wrapsDown = true
        onUpFromTop = { if (strip.childCount > 0) strip.getChildAt(0).requestFocus() else setSelection(count - 1) }
    }
    private val dialog: AlertDialog = AlertDialog.Builder(context)
        .setTitle(title)
        .setView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(strip)
            addView(list)
        })
        .show()
        .also { Themer.apply(it) }

    init {
        list.setOnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            onPick(position)
        }
        list.requestFocus()
    }

    // The chat's reactions, my most used first: the first few, then ＋ for all of them
    fun setReactions(reactions: List<String>) {
        if (!dialog.isShowing || reactions.isEmpty()) return
        strip.removeAllViews()
        val shown = (mine.filter { it in reactions } + reactions).distinct().take(SHOWN)
        for (emoji in shown + PLUS) {
            strip.addView(android.widget.TextView(context).apply {
                text = emoji
                textSize = 20f
                setPadding(PAD, PAD / 2, PAD, PAD / 2)
                isFocusable = true
                isClickable = true
                // Mine are underlined, so taking one back is clear
                if (emoji in mine) paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                setOnClickListener {
                    dialog.dismiss()
                    if (emoji == PLUS) onAllReactions() else onReact(emoji)
                }
                // Down goes into the list; Left/Right move along the row
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN && event.action == android.view.KeyEvent.ACTION_DOWN) {
                        list.requestFocus()
                        list.setSelection(0)
                        true
                    } else false
                }
            })
        }
        strip.visibility = android.view.View.VISIBLE
        Themer.apply(dialog)  // the new reactions get the focus frame
    }

    private companion object {
        const val SHOWN = 5
        const val PLUS = "＋"
        const val PAD = 24
    }
}
