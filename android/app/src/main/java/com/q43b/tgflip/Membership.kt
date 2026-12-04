package com.q43b.tgflip

import androidx.appcompat.app.AlertDialog
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Joining by an invite link, leaving a group or channel, blocking a person (2.0). Each asks first.
object Membership {
    // t.me/+HASH, t.me/joinchat/HASH, tg://join?invite=HASH
    fun inviteHash(url: String): String? {
        val text = url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        if (text.startsWith("tg://join") || text.startsWith("tg:join")) {
            return text.substringAfter("invite=", "").substringBefore('&').takeIf { it.isNotEmpty() }
        }
        val path = listOf("t.me/", "telegram.me/", "telegram.dog/").firstOrNull { text.startsWith(it, ignoreCase = true) }
            ?.let { text.substring(it.length) } ?: return null
        val hash = when {
            path.startsWith("+") -> path.substring(1)
            path.startsWith("joinchat/") -> path.substring("joinchat/".length)
            else -> return null
        }
        return hash.substringBefore('/').substringBefore('?').takeIf { it.isNotEmpty() }
    }

    fun openInvite(activity: AppCompatActivity, backend: Backend, hash: String) {
        toast(activity, activity.getString(R.string.invite_looking))
        activity.lifecycleScope.launch {
            val invite = try {
                withContext(Dispatchers.IO) { backend.checkInvite(hash) }
            } catch (e: IOException) {
                return@launch toast(activity, activity.getString(R.string.invite_failed))
            }
            when {
                invite == null -> toast(activity, activity.getString(R.string.invite_dead))
                invite.chat != null -> openChat(activity, invite.chat)
                else -> askJoin(activity, backend, hash, invite)
            }
        }
    }

    private fun askJoin(activity: AppCompatActivity, backend: Backend, hash: String, invite: Invite) {
        val kind = activity.getString(if (invite.channel) R.string.invite_channel else R.string.invite_group)
        AlertDialog.Builder(activity)
            .setTitle(invite.title)
            .setMessage(activity.getString(R.string.invite_about, kind, invite.members))
            .setPositiveButton(if (invite.requestNeeded) R.string.invite_ask else R.string.invite_join) { _, _ ->
                activity.lifecycleScope.launch {
                    val chat = try {
                        withContext(Dispatchers.IO) { backend.joinInvite(hash) }
                    } catch (e: IOException) {
                        return@launch toast(activity, activity.getString(R.string.invite_failed))
                    }
                    if (chat == null) toast(activity, activity.getString(R.string.invite_requested)) else openChat(activity, chat)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }

    fun openChat(activity: AppCompatActivity, chat: Chat) {
        if (chat.forum) TopicsActivity.start(activity, chat) else ChatActivity.start(activity, chat)
    }

    // A group or channel: leave it (it goes from the chat list)
    fun askLeave(activity: AppCompatActivity, backend: Backend, chat: Chat, done: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.leave_title, chat.name))
            .setMessage(R.string.leave_about)
            .setPositiveButton(R.string.leave_yes) { _, _ ->
                run(activity, R.string.left) { backend.leaveChat(chat.id) }.also { activity.lifecycleScope.launch { it.join(); done() } }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }

    // A person: block or unblock, whichever they are now (asked first when not known)
    fun askBlock(activity: AppCompatActivity, backend: Backend, userId: Long, name: String, blocked: Boolean?, done: () -> Unit) {
        if (blocked == null) {
            activity.lifecycleScope.launch {
                val now = try {
                    withContext(Dispatchers.IO) { backend.getProfile(userId).blocked }
                } catch (e: IOException) {
                    return@launch toast(activity, activity.getString(R.string.mute_failed))
                }
                askBlock(activity, backend, userId, name, now, done)
            }
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(if (blocked) R.string.unblock_title else R.string.block_title, name))
            .setMessage(if (blocked) R.string.unblock_about else R.string.block_about)
            .setPositiveButton(if (blocked) R.string.unblock_yes else R.string.block_yes) { _, _ ->
                run(activity, if (blocked) R.string.unblocked else R.string.blocked) { backend.setBlocked(userId, !blocked) }
                    .also { activity.lifecycleScope.launch { it.join(); done() } }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { Themer.apply(it) }
    }

    private fun run(activity: AppCompatActivity, doneText: Int, work: () -> Unit) = activity.lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) { work() }
            toast(activity, activity.getString(doneText))
        } catch (e: IOException) {
            toast(activity, activity.getString(R.string.mute_failed))
        }
    }

    private fun toast(activity: AppCompatActivity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
