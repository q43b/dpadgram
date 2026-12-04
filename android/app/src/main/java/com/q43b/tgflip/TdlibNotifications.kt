package com.q43b.tgflip

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import org.drinkless.tdlib.TdApi

// Notifications, step 2 (docs/notifications-plan.md): TDLib's own notification system made into Android
// notifications, while ConnectionService runs. TDLib decides what deserves one (it follows the mute
// settings, Telegram's and the chat's) and keeps "groups", one per chat (plus one for mentions and one
// for calls); it also removes notifications that were read on another device. Here each group is one
// Android notification with its last few messages. Updates come on TDLib's thread.
object TdlibNotifications {
    private const val TAG = "Notifications"
    private const val GROUPS_MAX = 10  // TDLib's notification_group_count_max
    private const val LINES_MAX = 5  // notification_group_size_max: the lines one notification shows
    private const val ID_BASE = 1000  // Android ids = ID_BASE + TDLib's group id (1 is ConnectionService's)
    private const val LINE_LENGTH = 80
    private const val SENDER_LENGTH = 20

    private class Group(val chatId: Long, val type: TdApi.NotificationGroupType) {
        val notifications = mutableListOf<TdApi.Notification>()  // oldest first
        var total = 0
    }

    private val groups = mutableMapOf<Int, Group>()
    @Volatile private var context: Context? = null

    // ConnectionService: notifications on (TDLib is asked once it is logged in) or off
    @Synchronized
    fun start(context: Context) {
        this.context = context.applicationContext
        makeChannels(context)
    }

    @Synchronized
    fun stop() {
        Tdlib.send(TdApi.SetOption("notification_group_count_max", TdApi.OptionValueInteger(0)))
        clear()
        context = null
    }

    // Logged in: TDLib starts sending notification updates (and the ones still active, at once)
    fun enable() {
        if (context == null) return
        Tdlib.send(TdApi.SetOption("notification_group_size_max", TdApi.OptionValueInteger(LINES_MAX.toLong())))
        Tdlib.send(TdApi.SetOption("notification_group_count_max", TdApi.OptionValueInteger(GROUPS_MAX.toLong())))
    }

    // Another client (another account, or TDLib started again): its groups are not ours any more
    @Synchronized
    fun clear() {
        val c = context ?: return
        val manager = c.getSystemService(NotificationManager::class.java)
        groups.keys.forEach { manager.cancel(ID_BASE + it) }
        groups.clear()
        ringingIds.forEach { manager.cancel(RINGING_BASE + it % 1000) }
        ringingIds.clear()
    }

    @Synchronized
    fun onUpdate(update: TdApi.Object) {
        if (context == null) return
        when (update) {
            // All of them, when notifications are turned on: shown without a sound
            // TDLib's own call groups only say "a call" while it rings, which ringing() shows better
            is TdApi.UpdateActiveNotifications -> update.groups.filter { it.type !is TdApi.NotificationGroupTypeCalls }.forEach { g ->
                val group = Group(g.chatId, g.type)
                group.notifications += g.notifications
                group.total = g.totalCount
                groups[g.id] = group
                show(g.id, alert = false)
            }
            is TdApi.UpdateNotificationGroup -> if (update.type !is TdApi.NotificationGroupTypeCalls) {
                val group = groups.getOrPut(update.notificationGroupId) { Group(update.chatId, update.type) }
                group.notifications.removeAll { it.id in update.removedNotificationIds }
                group.notifications += update.addedNotifications
                while (group.notifications.size > LINES_MAX) group.notifications.removeAt(0)
                group.total = update.totalCount
                // A sound only for something new that isn't sent silently
                show(update.notificationGroupId, alert = update.addedNotifications.any { !it.isSilent })
            }
            is TdApi.UpdateCall -> ringing(update.call)
            // An edited message in a notification
            is TdApi.UpdateNotification -> groups[update.notificationGroupId]?.let { group ->
                val i = group.notifications.indexOfFirst { it.id == update.notification.id }
                if (i >= 0) {
                    group.notifications[i] = update.notification
                    show(update.notificationGroupId, alert = false)
                }
            }
        }
    }

    private fun show(groupId: Int, alert: Boolean) {
        val c = context ?: return
        val manager = c.getSystemService(NotificationManager::class.java)
        val group = groups[groupId] ?: return
        if (group.total == 0 || group.notifications.isEmpty()) {
            groups.remove(groupId)
            manager.cancel(ID_BASE + groupId)
            return
        }
        val chat = TdlibJson.chats[group.chatId]
        val title = chat?.title?.takeIf { it.isNotEmpty() } ?: c.getString(R.string.app_name)
        val lines = group.notifications.map { line(c, it) }
        val builder = NotificationCompat.Builder(c, channelFor(chat, group.type))
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(lines.last())
            .setNumber(group.total)
            .setWhen(group.notifications.last().date * 1000L)
            .setShowWhen(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openChat(c, groupId, group.chatId, title, chat))
        if (lines.size > 1 || group.total > lines.size) {
            val style = NotificationCompat.InboxStyle()
            lines.forEach(style::addLine)
            if (group.total > lines.size) style.setSummaryText(c.getString(R.string.notifications_more, group.total))
            builder.setStyle(style)
        }
        runCatching { manager.notify(ID_BASE + groupId, builder.build()) }
            .onFailure { Log.i(TAG, "Couldn't show a notification: ${it.message}") }
        if (alert) Log.i(TAG, "New in chat ${group.chatId}: ${group.total} unread")
    }

    // Step 4: someone calling me. The app can't answer calls (later, 2.1 maybe), so this only says so,
    // like the in-app alert (IncomingCallAlert): shown while it rings (TDLib repeats "pending" while the
    // call is set up), gone when it ends; a missed one then comes as TDLib's own calls notification.
    private val ringingIds = mutableSetOf<Int>()

    private fun ringing(call: TdApi.Call) {
        val c = context ?: return
        if (call.isOutgoing) return
        val manager = c.getSystemService(NotificationManager::class.java)
        val id = RINGING_BASE + call.id % 1000
        if (call.state !is TdApi.CallStatePending) {
            if (ringingIds.remove(call.id)) {
                manager.cancel(id)
                Log.i(TAG, "Stopped ringing: ${call.state.javaClass.simpleName} " +
                    ((call.state as? TdApi.CallStateDiscarded)?.reason?.javaClass?.simpleName ?: ""))
                // Nobody answered (not even on another device): a missed call stays in the bar
                if ((call.state as? TdApi.CallStateDiscarded)?.reason is TdApi.CallDiscardReasonMissed) missed(c, call)
            }
            return
        }
        if (!ringingIds.add(call.id)) return
        val name = TdlibJson.userName(TdlibJson.users[call.userId]).ifEmpty { c.getString(R.string.someone) }
        val notification = NotificationCompat.Builder(c, CHANNEL_RINGING)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(c.getString(if (call.isVideo) R.string.incoming_video_call else R.string.incoming_call))
            .setContentText(c.getString(R.string.incoming_call_message, name).replace('\n', ' '))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            // Dev builds: the call screen (CallFeature) over the lock screen or another app, and on a tap.
            // Release builds have no calls: a tap opens the app, which says to answer on another device.
            .apply { if (CallFeatures.available != null) setFullScreenIntent(callScreen(c, id), true) }
            .setContentIntent(callScreen(c, id))
            .build()
        runCatching { manager.notify(id, notification) }
        Log.i(TAG, "Ringing: a call from ${call.userId}")
    }

    private fun callScreen(c: Context, id: Int): PendingIntent = PendingIntent.getActivity(c, id,
        (CallFeatures.available?.screen(c) ?: Intent(c, MainActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun missed(c: Context, call: TdApi.Call) {
        val name = TdlibJson.userName(TdlibJson.users[call.userId]).ifEmpty { c.getString(R.string.someone) }
        val notification = NotificationCompat.Builder(c, CHANNEL_CALLS)
            .setSmallIcon(android.R.drawable.stat_notify_missed_call)
            .setContentTitle(name)
            .setContentText(c.getString(R.string.notifications_call))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(openChat(c, MISSED_BASE + call.id % 1000, call.userId, name, TdlibJson.chats[call.userId]))
            .build()
        runCatching { c.getSystemService(NotificationManager::class.java).notify(MISSED_BASE + call.id % 1000, notification) }
        Log.i(TAG, "Missed call from ${call.userId}")
    }

    // "Anna: hi", "🖼 Photo", in the chat list's words
    private fun line(c: Context, n: TdApi.Notification): String = when (val type = n.type) {
        is TdApi.NotificationTypeNewMessage ->
            if (!type.showPreview) c.getString(R.string.notifications_hidden)
            else MessageFormat.preview(c, LastMessage.fromJson(TdlibJson.lastMessagePreview(type.message)), LINE_LENGTH, SENDER_LENGTH)
        is TdApi.NotificationTypeNewCall -> c.getString(R.string.notifications_call)
        else -> c.getString(R.string.notifications_hidden)
    }

    // Tapping opens the chat over the chat list (Back goes there); a forum opens its topic list
    private fun openChat(c: Context, groupId: Int, chatId: Long, title: String, chat: TdApi.Chat?): PendingIntent {
        val forum = chat != null && TdlibJson.isForum(chat)
        val row = Chat(chatId, title, 0, forum)
        val list = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val open = if (forum) TopicsActivity.intent(c, row) else ChatActivity.intent(c, row)
        return PendingIntent.getActivities(c, groupId, arrayOf(list, open),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private const val CHANNEL_PRIVATE = "private"
    private const val CHANNEL_GROUPS = "groups"
    private const val CHANNEL_CHANNELS = "channels"
    private const val CHANNEL_CALLS = "calls"
    private const val CHANNEL_RINGING = "ringing"
    private const val RINGING_BASE = 3000  // Android ids of ringing calls (1000+ are message groups)
    private const val MISSED_BASE = 4000  // and of missed ones

    private fun channelFor(chat: TdApi.Chat?, type: TdApi.NotificationGroupType) = when {
        type is TdApi.NotificationGroupTypeCalls -> CHANNEL_CALLS
        TdlibJson.isPrivate(chat) -> CHANNEL_PRIVATE
        TdlibJson.isChannel(chat) -> CHANNEL_CHANNELS
        else -> CHANNEL_GROUPS
    }

    // A sound, never a vibration (owner: the Kyocera's is loud); anyone can change each in the
    // phone's settings. Android keeps a channel's first settings, so these are set once.
    private fun makeChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf(
            CHANNEL_PRIVATE to R.string.notifications_channel_private,
            CHANNEL_GROUPS to R.string.notifications_channel_groups,
            CHANNEL_CHANNELS to R.string.notifications_channel_channels,
            CHANNEL_CALLS to R.string.notifications_channel_calls,
            CHANNEL_RINGING to R.string.notifications_channel_ringing,
        ).forEach { (id, name) ->
            // A ringing call pops up over the screen (high); the rest only sit in the bar
            val importance = if (id == CHANNEL_RINGING) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
            val channel = NotificationChannel(id, context.getString(name), importance)
            channel.enableVibration(false)
            channel.vibrationPattern = null
            manager.createNotificationChannel(channel)
        }
    }
}
