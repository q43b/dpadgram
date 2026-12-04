package com.q43b.tgflip

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Opening what a message links to (2.0). @usernames and Telegram's own links (t.me/name, t.me/name/123,
// tg://resolve) open in the app: a person's profile, or the group or channel (at that post); everything
// else goes to the phone's browser or email app.
object Links {
    private val TELEGRAM_HOSTS = setOf("t.me", "telegram.me", "telegram.dog")
    private val USERNAME = Regex("[A-Za-z][A-Za-z0-9_]{3,31}")
    // t.me paths that aren't usernames (sticker packs, proxies...): left to the browser for now; join links
    // are handled first (Membership)
    private val NOT_USERNAMES = setOf("joinchat", "addstickers", "addemoji", "addlist", "c", "share", "proxy", "socks",
        "login", "invoice", "boost", "setlanguage", "addtheme", "bg", "iv", "contact", "m")

    // shown: the link's words in the message (a mention of someone without a username has only these)
    fun open(activity: AppCompatActivity, backend: Backend, link: Link, shown: String) {
        when (link.kind) {
            "mention" -> openUsername(activity, backend, link.value, null)
            "user" -> link.value.toLongOrNull()?.let {
                ProfileActivity.start(activity, it, shown.removePrefix("@"), canMessage = true)
            }
            "email" -> start(activity, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${link.value}")), R.string.link_no_mail)
            else -> openUrl(activity, backend, link.value)
        }
    }

    // A plain text that has no link marks from Telegram (a bio, a group's description): its addresses and
    // @usernames, found here; one opens at once, several are listed. False = nothing to open.
    fun openIn(activity: AppCompatActivity, backend: Backend, text: String): Boolean {
        val found = IN_TEXT.findAll(text).map { it.value.trimEnd('.', ',', '!', '?', ')') }.distinct().toList()
        fun open(item: String) =
            if (item.startsWith("@")) openUsername(activity, backend, item.substring(1), null) else openUrl(activity, backend, item)
        when (found.size) {
            0 -> return false
            1 -> open(found[0])
            else -> MessageMenu.choose(activity, activity.getString(R.string.links_title), found) { open(found[it]) }
        }
        return true
    }

    private val IN_TEXT = Regex("""https?://\S+|(?:t\.me|telegram\.me)/\S+|(?<![\w@])@[A-Za-z][A-Za-z0-9_]{3,31}""")

    fun openUrl(activity: AppCompatActivity, backend: Backend, url: String) {
        Membership.inviteHash(url)?.let { return Membership.openInvite(activity, backend, it) }
        val uri = Uri.parse(if (url.contains("://") || url.startsWith("tg:")) url else "https://$url")
        val target = telegramTarget(uri)
        if (target != null) return openUsername(activity, backend, target.first, target.second)
        start(activity, Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE), R.string.link_no_app)
    }

    // (username, post) for t.me/name, t.me/s/name, t.me/name/123 and tg://resolve?domain=name&post=123
    private fun telegramTarget(uri: Uri): Pair<String, Long?>? {
        if (uri.scheme == "tg") {
            if (uri.host != "resolve") return null
            val domain = uri.getQueryParameter("domain") ?: return null
            return domain to uri.getQueryParameter("post")?.toLongOrNull()
        }
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        if (host !in TELEGRAM_HOSTS) return null
        var segments = uri.pathSegments
        if (segments.firstOrNull() == "s") segments = segments.drop(1)
        val name = segments.firstOrNull() ?: return null
        if (name.lowercase() in NOT_USERNAMES || !USERNAME.matches(name)) return null
        return name to segments.getOrNull(1)?.toLongOrNull()
    }

    private fun openUsername(activity: AppCompatActivity, backend: Backend, username: String, post: Long?) {
        toast(activity, activity.getString(R.string.link_looking_up, username))
        activity.lifecycleScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { backend.resolveUsername(username) }
            } catch (e: IOException) {
                toast(activity, activity.getString(R.string.link_failed, username))
                return@launch
            }
            when {
                found == null -> toast(activity, activity.getString(R.string.link_nobody, username))
                found.user -> ProfileActivity.start(activity, found.chat.id, found.chat.name, canMessage = true)
                found.chat.forum -> TopicsActivity.start(activity, found.chat)
                else -> ChatActivity.start(activity, found.chat, goTo = post)
            }
        }
    }

    private fun start(activity: AppCompatActivity, intent: Intent, noApp: Int) {
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(activity, activity.getString(noApp))
        }
    }

    private fun toast(activity: AppCompatActivity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
