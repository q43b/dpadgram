package com.q43b.tgflip

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Time, text and call formatting shared by the chat list and the chat screen.
// Main thread only (SimpleDateFormat is not thread-safe).
object MessageFormat {
    // The server's date format (ISO 8601 with a time zone), e.g. 2026-11-05T14:05:00+00:00
    private val serverDate = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
    // Digits only, so they don't depend on the phone's language (Locale.ROOT)
    private val timeOnly = SimpleDateFormat("HH:mm", Locale.ROOT)
    private val dayAndTime = SimpleDateFormat("dd.MM HH:mm", Locale.ROOT)

    // "Now" in the server's format, for messages shown before the server confirms them
    fun now(): String = serverDate.format(Date())

    private val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
    private val dayFormat = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    private val dayYearFormat = SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault())

    private fun parse(date: String): Date? = try {
        serverDate.parse(date.replace(Regex("\\.\\d+"), ""))
    } catch (e: ParseException) {
        null
    }

    // The moment as milliseconds (0 when it can't be read), for the gaps between messages
    fun millis(date: String): Long = parse(date)?.time ?: 0L

    // "14:05" whatever the day, for rows under a day separator
    fun clock(date: String): String = parse(date)?.let(timeOnly::format).orEmpty()

    // The day a message belongs to, to know where a new day starts (the phone's time zone)
    fun dayKey(date: String): String = parse(date)?.let(dayKeyFormat::format).orEmpty()

    // A day separator: "Today", "Yesterday", "Mon 24 Nov", "Mon 24 Nov 2025" in another year
    fun dayLabel(context: Context, date: String): String {
        val parsed = parse(date) ?: return ""
        val now = java.util.Calendar.getInstance()
        val then = java.util.Calendar.getInstance().apply { time = parsed }
        val yesterday = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
        fun same(a: java.util.Calendar, b: java.util.Calendar) =
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            same(then, now) -> context.getString(R.string.day_today)
            same(then, yesterday) -> context.getString(R.string.day_yesterday)
            then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) -> dayFormat.format(parsed)
            else -> dayYearFormat.format(parsed)
        }
    }

    // "14:05" for today, "03.11 14:05" for older days, in the phone's time zone
    fun time(date: String): String {
        return try {
            // The server may add fractions of a second; the parser does not need them
            val parsed = serverDate.parse(date.replace(Regex("\\.\\d+"), "")) ?: return ""
            if (DateUtils.isToday(parsed.time)) timeOnly.format(parsed) else dayAndTime.format(parsed)
        } catch (e: ParseException) {
            ""
        }
    }

    // A message as one line of text: its text, or what the app shows instead for media and calls
    // (Under the hood > Local cache, search results)
    fun body(context: Context, m: Message): String = when {
        m.call != null -> call(context, m.call, m.out)
        m.sticker != null -> sticker(context, m.sticker.emoji)
        m.voice != null -> voice(context, m.voice)
        m.round != null -> round(context, m.round)
        m.video != null -> video(context, m.video, m.text)
        m.image != null -> photo(context, m.text)
        m.file != null -> file(context, m.file, m.text)
        m.gif != null -> gif(context)
        m.poll != null -> poll(context, m.poll, m.poll.question)
        m.contact != null -> contact(context, m.contact.name, m.contact.phone)
        m.location != null -> location(context, m.location.title, m.location)
        m.service != null -> service(context, m.service, m.action, m.out)
        else -> m.text
    }

    // The start of a text on one line, ending in "…" if it was cut
    fun snippet(text: String, length: Int): String {
        val line = text.replace('\n', ' ')
        return if (line.length > length) line.take(length) + "…" else line
    }

    // A message as one short line, "Anna: hi…" or "You: 🖼 Photo": the chat list's preview (after its
    // time) and notifications. Texts are cut at `length`, names at `senderLength`.
    fun preview(context: Context, last: LastMessage, length: Int, senderLength: Int): String {
        val call = last.call
        val body = when {
            last.kind == "call" && call != null -> call(context, call, last.out)
            last.kind == "voice" && last.voice != null -> voice(context, last.voice)
            last.kind == "photo" -> snippet(photo(context, last.text), length)
            last.kind == "video" -> snippet(video(context, null, last.text), length)
            last.kind == "file" -> snippet(file(context, last.file, last.text, short = true), length)
            last.kind == "round" -> round(context, null)
            last.kind == "gif" -> snippet(gif(context) + if (last.text.isEmpty()) "" else ": ${last.text}", length)
            last.kind == "poll" -> snippet(poll(context, null, last.text), length)
            last.kind == "contact" -> snippet(contact(context, last.text, ""), length)
            last.kind == "location" -> snippet(location(context, last.text, null), length)
            last.service != null -> snippet(service(context, last.service, last.action, last.out), length)
            last.kind == "pin" -> pinned(context)
            last.kind == "sticker" -> sticker(context, last.text)
            last.kind == "media" -> context.getString(R.string.media)
            last.kind == "event" -> context.getString(R.string.event)
            else -> snippet(last.text, length)
        }
        // A call line already says who called ("Incoming" / "Outgoing")
        val who = when {
            last.kind == "call" || (last.service != null && last.action != null) -> ""  // the line names who
            last.out -> "${context.getString(R.string.you)}: "
            last.sender != null -> "${snippet(last.sender, senderLength)}: "
            else -> ""
        }
        return who + body
    }

    // "☎ Missed call", "☎ Outgoing video call · 2:31", ... out = I made the call
    fun call(context: Context, call: CallInfo, out: Boolean): String {
        val what = context.getString(if (call.video) R.string.call_video else R.string.call_voice)
        val duration = call.duration
        val text = when {
            duration != null && duration > 0 -> context.getString(
                if (out) R.string.call_outgoing else R.string.call_incoming, what
            ) + " · " + duration(duration)
            call.reason == "missed" ->
                context.getString(if (out) R.string.call_cancelled else R.string.call_missed, what)
            call.reason == "busy" ->
                context.getString(if (out) R.string.call_not_answered else R.string.call_declined, what)
            else -> context.getString(if (out) R.string.call_outgoing else R.string.call_incoming, what)
        }
        return "☎ $text"
    }

    // "🖼 Photo", or "🖼 Photo: caption"
    fun photo(context: Context, caption: String): String {
        val label = "🖼 ${context.getString(R.string.photo)}"
        return if (caption.isEmpty()) label else "$label: $caption"
    }

    // "🎬 Video 0:45 · 12 MB", or with ": caption"; in the chat list only "🎬 Video"
    fun video(context: Context, video: VideoInfo?, caption: String): String {
        var label = "🎬 ${context.getString(R.string.video)}"
        if (video != null) {
            label += " ${duration(video.duration)} · ${Formatter.formatShortFileSize(context, video.size)}"
        }
        return if (caption.isEmpty()) label else "$label: $caption"
    }

    // "📄 File: report.docx · 1.2 MB", or with " - caption"; in the chat list (short) "📄 File .docx"
    fun file(context: Context, file: FileInfo?, caption: String, short: Boolean = false): String {
        var label = "📄 ${context.getString(R.string.file)}"
        if (file != null) {
            if (short) {
                if (file.ext.isNotEmpty()) label += " ${file.ext}"
            } else {
                val shown = file.name.ifEmpty { file.ext }
                if (shown.isNotEmpty()) label += ": $shown"
                if (file.size > 0) label += " · ${Formatter.formatShortFileSize(context, file.size)}"
            }
        }
        return if (caption.isEmpty()) label else "$label - $caption"
    }

    // "👤 Contact: Anna · +7 912 …" (no phone: just the name)
    fun contact(context: Context, name: String, phone: String): String {
        val who = listOf(name, phone).filter { it.isNotEmpty() }.joinToString(" · ")
        return "👤 ${context.getString(R.string.contact)}" + if (who.isEmpty()) "" else ": $who"
    }

    // "📍 Location", "📍 Live location", "📍 City Library, 12 Garden Street" (a venue); without the details
    // (the chat list's preview) the venue's title or "📍 Location"
    fun location(context: Context, title: String, location: LocationInfo?): String {
        val place = listOf(title, location?.address.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
        if (place.isNotEmpty()) return "📍 $place"
        return "📍 " + context.getString(if (location?.live == true) R.string.location_live else R.string.location)
    }

    // "🎞 GIF"
    fun gif(context: Context) = "🎞 ${context.getString(R.string.gif)}"

    // "📊 Anonymous poll · multiple choice · closed · ✓: question" (✓ = I voted); without the poll's
    // details (the chat list's preview) just "📊 Poll: question"
    fun poll(context: Context, poll: PollInfo?, question: String): String {
        if (poll == null) return "📊 ${context.getString(R.string.poll)}: $question"
        val kind = context.getString(when {
            poll.quiz && poll.public -> R.string.poll_quiz_public
            poll.quiz -> R.string.poll_quiz_anonymous
            poll.public -> R.string.poll_public
            else -> R.string.poll_anonymous
        })
        var label = "📊 $kind"
        if (poll.multiple) label += " · ${context.getString(R.string.poll_multiple)}"
        if (poll.closed) label += " · ${context.getString(R.string.poll_closed)}"
        if (poll.voted) label += " · ✓"
        return "$label: $question"
    }

    // A service line, naming who did it: "Anna joined the group", "You added Leo, Mia", "Anna changed the
    // group name to «Study group»"... out = I did it. Without details (older servers): "pinned a message"
    // for a pin, else "[event]".
    fun service(context: Context, kind: String, action: ServiceAction?, out: Boolean): String {
        if (action == null) return if (kind == "pin") pinned(context) else context.getString(R.string.event)
        val by = if (out) context.getString(R.string.you) else action.by ?: context.getString(R.string.service_someone)
        val users = action.users.joinToString(", ").ifEmpty { context.getString(R.string.service_someone) }
        val title = action.title.orEmpty()
        return when (kind) {
            "pin" -> "📌 " + context.getString(R.string.service_pin, by)
            "joined" -> context.getString(R.string.service_joined, by)
            "added" -> context.getString(R.string.service_added, by, users)
            "left" -> context.getString(R.string.service_left, by)
            "removed" -> context.getString(R.string.service_removed, by, users)
            "created" -> context.getString(R.string.service_created, by, title)
            "channel_created" -> context.getString(R.string.service_channel_created, title)
            "title" -> context.getString(R.string.service_title, by, title)
            "photo" -> context.getString(R.string.service_photo, by)
            "photo_removed" -> context.getString(R.string.service_photo_removed, by)
            "migrated" -> context.getString(R.string.service_migrated)
            "topic_created" -> context.getString(R.string.service_topic_created, by, title)
            "topic_edited" -> if (title.isEmpty()) context.getString(R.string.service_topic_changed, by)
                else context.getString(R.string.service_topic_renamed, by, title)
            "screenshot" -> context.getString(R.string.service_screenshot, by)
            "signed_up" -> context.getString(R.string.service_signed_up, by)
            "video_chat" -> action.duration?.let { context.getString(R.string.service_video_chat_ended, duration(it)) }
                ?: context.getString(R.string.service_video_chat_started)
            "history_cleared" -> context.getString(R.string.service_history_cleared)
            "auto_delete" -> context.getString(R.string.service_auto_delete, by)
            "custom" -> action.text ?: context.getString(R.string.event)
            else -> context.getString(R.string.event)
        }
    }

    // "📌 pinned a message"
    fun pinned(context: Context) = "📌 ${context.getString(R.string.pinned_a_message)}"

    // "🏷 Sticker 😂" (the emoji it stands for)
    fun sticker(context: Context, emoji: String): String {
        val label = "🏷 ${context.getString(R.string.sticker)}"
        return if (emoji.isEmpty()) label else "$label $emoji"
    }

    // "⭕ Video message 0:15"; in the chat list only "⭕ Video message"
    fun round(context: Context, round: RoundInfo?): String {
        val label = "⭕ ${context.getString(R.string.round_message)}"
        return if (round == null) label else "$label ${duration(round.duration)}"
    }

    // "🎤 Voice message 0:12"
    fun voice(context: Context, voice: VoiceInfo) =
        "🎤 ${context.getString(R.string.voice_message)} ${duration(voice.duration)}"

    // While it plays: "▶ 0:05 / 0:12"
    fun voicePlaying(voice: VoiceInfo, position: Int) =
        "▶ ${duration(position)} / ${duration(voice.duration)}"

    // A call someone made to me that I didn't take: shown in red instead of blue
    fun isUnanswered(call: CallInfo, out: Boolean) =
        !out && (call.reason == "missed" || call.reason == "busy")

    // 2:31, or 1:02:31 for an hour or more
    fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
}
