package com.q43b.tgflip

import android.content.Intent
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

// The accounts saved on this phone (Profiles), as Settings > 1 Accounts shows them (since 2.0, the
// Settings rework): one row per account (OK on another one switches to it, OK on the current one opens
// its own screen: SettingsGroupActivity's account screen for a Server account, DirectSetupActivity for
// a Direct one), then "+ Add an account…". Switching starts the app over at the chat list, since
// screens hold the old account's chats, photos and live connection in memory.
object AccountMenu {
    // "● main · Direct" / "○ Home PC · Server (Wi-Fi)"
    fun rows(activity: AppCompatActivity, onChanged: () -> Unit): List<SettingRow> {
        val current = Profiles.currentId(activity)
        val accounts = Profiles.list(activity).map { p ->
            val how = if (p.direct) activity.getString(R.string.account_kind_direct_short)
            else activity.getString(R.string.account_kind_server_short,
                activity.getString(ServerSettings(activity).getMode().shortLabel))
            val mark = if (p.id == current) "● " else "○ "
            SettingRow("$mark${p.name} · $how") {
                if (p.id == current) openCurrent(activity) else switchTo(activity, p.id)
            }
        }
        return accounts + SettingRow(activity.getString(R.string.account_add)) { add(activity) }
    }

    // The current account's own settings
    fun openCurrent(activity: AppCompatActivity) {
        if (Profiles.current(activity).direct) DirectModes.available?.openSetup(activity)
        else SettingsGroupActivity.startAccount(activity)
    }

    // A name, then how it reaches Telegram; the new account then sets itself up (Direct: its setup
    // screen opens; Server: the chat list asks for the server's address and token)
    private fun add(activity: AppCompatActivity) {
        askName(activity, R.string.account_add_title, "") { name ->
            val kinds = listOf(activity.getString(R.string.account_kind_direct), activity.getString(R.string.account_kind_server))
            MessageMenu.choose(activity, activity.getString(R.string.account_kind_title), kinds) { which ->
                switchTo(activity, Profiles.add(activity, name, direct = which == 0).id)
            }
        }
    }

    fun rename(activity: AppCompatActivity, onChanged: () -> Unit) {
        askName(activity, R.string.account_rename_title, Profiles.current(activity).name) { name ->
            Profiles.rename(activity, Profiles.currentId(activity), name)
            onChanged()
        }
    }

    fun switchTo(activity: AppCompatActivity, id: String) {
        Profiles.switchTo(activity, id)
        BackgroundConnection.apply(activity)  // follows the new account (stops for a Server one)
        activity.startActivity(
            Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    // The current account, never main (there is always one account)
    fun canRemove(activity: AppCompatActivity) = Profiles.currentId(activity) != Profiles.MAIN

    fun confirmRemove(activity: AppCompatActivity) {
        val profile = Profiles.current(activity)
        if (profile.id == Profiles.MAIN) return
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(if (profile.direct) R.string.account_remove_ask_direct else R.string.account_remove_ask,
                profile.name))
            .setPositiveButton(R.string.account_remove_yes) { _, _ ->
                Profiles.remove(activity, profile.id)
                switchTo(activity, Profiles.MAIN)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }

    private fun askName(activity: AppCompatActivity, title: Int, initial: String, onName: (String) -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(initial)
            setSelection(initial.length)
            filters = arrayOf(android.text.InputFilter.LengthFilter(24))
        }
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }
}
