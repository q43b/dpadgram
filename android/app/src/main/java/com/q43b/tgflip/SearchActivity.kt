package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Search (2.0). From the chat list (F1): chats whose name matches (mine, then public groups, channels and
// people) and messages in all chats; OK opens the chat, or the chat at that message. From a chat (its F2
// grid): messages in that chat (or topic) only; OK goes back to the chat at that message. It searches a
// moment after typing stops. Down goes from the box to the results, Up from the first result back.
// Starting a chat (2.0): with nothing typed it lists my contacts, and "@name" finds exactly that person or
// chat, so anyone can be written to from here.
class SearchActivity : AppCompatActivity() {
    private sealed class Row {
        class Header(val text: String) : Row()
        class ChatRow(val chat: Chat) : Row()
        class HitRow(val hit: SearchHit) : Row()
    }

    private lateinit var api: Backend
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var list: OkListView
    private lateinit var adapter: RowAdapter
    private lateinit var photos: PhotoLoader
    private var rows: List<Row> = emptyList()
    private var previewColor = 0
    private var searching: Job? = null
    private var shownQuery = ""
    private var contacts: List<Chat>? = null

    // In one chat: its id, topic and name; null = everywhere
    private val chatId: Long? get() = if (intent.hasExtra(EXTRA_CHAT_ID)) intent.getLongExtra(EXTRA_CHAT_ID, 0) else null
    private val topicId: Long? get() = if (intent.hasExtra(EXTRA_TOPIC_ID)) intent.getLongExtra(EXTRA_TOPIC_ID, 0) else null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_search)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        api = Backends.create(this)
        previewColor = Themes.current(this).palette(this).textSecondary
        findViewById<TextView>(R.id.search_title).text = intent.getStringExtra(EXTRA_CHAT_NAME)
            ?.let { getString(R.string.search_in, it) } ?: getString(R.string.search_title)
        input = findViewById(R.id.search_input)
        status = findViewById(R.id.status)
        list = findViewById(R.id.result_list)
        photos = PhotoLoader(this, lifecycleScope) { adapter.notifyDataSetChanged() }.also { it.api = api }
        adapter = RowAdapter()
        list.adapter = adapter
        list.onUpFromTop = { input.requestFocus() }
        // OK through onOk: the keyboard app swallows it on a screen with a text box; taps as usual
        list.onOk = { position -> open(rows.getOrNull(position)) }
        list.setOnItemClickListener { _, _, position, _ -> open(rows.getOrNull(position)) }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = searchSoon(WAIT_MS)
        })
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) searchSoon(0)
            action == EditorInfo.IME_ACTION_SEARCH
        }
        // Down from the box: the first result (the box is one line, so Down has nothing else to do there)
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN || rows.isEmpty()) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN) {
                list.requestFocus()
                list.setSelection(rows.indexOfFirst { it !is Row.Header }.coerceAtLeast(0))
            }
            true
        }
        input.requestFocus()
        if (chatId == null) loadContacts()
    }

    private fun loadContacts() {
        lifecycleScope.launch {
            val found = try {
                withContext(Dispatchers.IO) { api.getContacts() }
            } catch (e: IOException) {
                return@launch
            }
            contacts = found
            if (input.text.toString().trim().isEmpty()) show(contactRows())
        }
    }

    private fun contactRows(): List<Row> =
        section(getString(R.string.search_contacts, contacts?.size ?: 0), contacts.orEmpty().map { Row.ChatRow(it) })

    private fun searchSoon(waitMs: Long) {
        val query = input.text.toString().trim()
        if (query == shownQuery && waitMs > 0) return
        searching?.cancel()
        if (query.length < MIN_LENGTH) {
            shownQuery = ""
            show(if (query.isEmpty() && chatId == null) contactRows() else emptyList())
            showStatus(if (query.isEmpty()) null else getString(R.string.search_type_more))
            return
        }
        searching = lifecycleScope.launch {
            delay(waitMs)
            showStatus(getString(R.string.searching))
            try {
                val found = withContext(Dispatchers.IO) {
                    val chatId = chatId
                    if (chatId != null) {
                        api.searchMessages(query, chatId, topicId, IN_CHAT_LIMIT).map { Row.HitRow(it) }
                    } else {
                        val chats = async { api.searchChats(query, CHAT_LIMIT) }
                        val hits = async { api.searchMessages(query, limit = MESSAGE_LIMIT) }
                        // "@name": that exact person or chat first, if someone has the username
                        val exact = async {
                            val name = query.removePrefix("@")
                            if (query.startsWith("@") && USERNAME.matches(name)) runCatching { api.resolveUsername(name)?.chat }.getOrNull() else null
                        }
                        val chatList = chats.await().let { found ->
                            val one = exact.await()
                            if (one == null || found.any { it.id == one.id }) found else listOf(one) + found
                        }
                        section(getString(R.string.search_chats), chatList.map { Row.ChatRow(it) }) +
                            section(getString(R.string.search_messages), hits.await().map { Row.HitRow(it) })
                    }
                }
                shownQuery = query
                show(found)
                showStatus(if (found.isEmpty()) getString(R.string.search_nothing) else null)
            } catch (e: NoServerException) {
                showStatus(getString(R.string.server_not_set_short))
            } catch (e: IOException) {
                showStatus(getString(R.string.search_failed))
            }
        }
    }

    private fun section(title: String, found: List<Row>) = if (found.isEmpty()) emptyList() else listOf(Row.Header(title)) + found

    private fun show(found: List<Row>) {
        rows = found
        adapter.clear()
        adapter.addAll(found.map(::text))
    }

    private fun showStatus(text: String?) {
        status.text = text
        status.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun text(row: Row): CharSequence = when (row) {
        is Row.Header -> small(row.text)
        is Row.ChatRow -> {
            val name = if (row.chat.forum) "${row.chat.name} ›" else row.chat.name
            if (row.chat.public) TextUtils.concat(name, "\n", small(getString(R.string.search_not_joined))) else name
        }
        is Row.HitRow -> {
            val line = hitLine(row.hit.message)
            if (chatId != null) line else TextUtils.concat(row.hit.chat.name, "\n", small(line))
        }
    }

    // "Mon 14:05 Anna: …the words found…": the found words stay in view in a long message
    private fun hitLine(m: Message): String {
        val who = if (m.out) getString(R.string.local_cache_me) else m.sender.orEmpty()
        val body = MessageFormat.body(this, m).replace('\n', ' ')
        val first = shownQueryWords().map { body.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
        val from = if (first > LEAD) first - LEAD / 2 else 0
        val shown = (if (from > 0) "…" else "") + MessageFormat.snippet(body.substring(from), SNIPPET_LENGTH)
        return "${MessageFormat.time(m.date)} ${if (who.isEmpty()) "" else "$who: "}$shown"
    }

    private fun shownQueryWords() = input.text.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun small(text: String): CharSequence = SpannableString(text).apply {
        setSpan(RelativeSizeSpan(0.8f), 0, length, 0)
        setSpan(ForegroundColorSpan(previewColor), 0, length, 0)
    }

    private fun open(row: Row?) {
        when (row) {
            is Row.ChatRow -> if (row.chat.forum) TopicsActivity.start(this, row.chat) else ChatActivity.start(this, row.chat)
            is Row.HitRow -> if (chatId != null) {
                setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_MESSAGE_ID, row.hit.message.id))
                finish()
            } else {
                ChatActivity.start(this, row.hit.chat, goTo = row.hit.message.id)
            }
            else -> {}
        }
    }

    // Rows with the chat's photo (chats, and messages found everywhere); section headers can't be chosen
    private inner class RowAdapter : ArrayAdapter<CharSequence>(this, R.layout.chat_row, R.id.text, mutableListOf()) {
        override fun isEnabled(position: Int) = rows.getOrNull(position) !is Row.Header
        override fun areAllItemsEnabled() = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = super.getView(position, convertView, parent)
            val photo = when (val r = rows.getOrNull(position)) {
                is Row.ChatRow -> photos.drawable(r.chat)
                is Row.HitRow -> if (chatId == null) photos.drawable(r.hit.chat) else null
                else -> null
            }
            row.findViewById<ImageView>(R.id.photo).apply {
                setImageDrawable(photo)
                visibility = if (photo == null) View.GONE else View.VISIBLE
            }
            return row
        }
    }

    // From a chat: search there; the result is the chosen message's id
    data class InChat(val chatId: Long, val topicId: Long?, val chatName: String)

    class PickMessage : ActivityResultContract<InChat, Long?>() {
        override fun createIntent(context: Context, input: InChat) = Intent(context, SearchActivity::class.java)
            .putExtra(EXTRA_CHAT_ID, input.chatId)
            .putExtra(EXTRA_CHAT_NAME, input.chatName)
            .apply { input.topicId?.let { putExtra(EXTRA_TOPIC_ID, it) } }

        override fun parseResult(resultCode: Int, intent: Intent?): Long? =
            intent?.takeIf { resultCode == Activity.RESULT_OK && it.hasExtra(EXTRA_MESSAGE_ID) }?.getLongExtra(EXTRA_MESSAGE_ID, 0)
    }

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"
        private const val EXTRA_TOPIC_ID = "topic_id"
        private const val EXTRA_CHAT_NAME = "chat_name"
        private const val EXTRA_MESSAGE_ID = "message_id"
        private const val WAIT_MS = 600L  // after the last key press
        private const val MIN_LENGTH = 2
        private const val CHAT_LIMIT = 10
        private const val MESSAGE_LIMIT = 30
        private const val IN_CHAT_LIMIT = 50
        private const val SNIPPET_LENGTH = 90
        private val USERNAME = Regex("[A-Za-z][A-Za-z0-9_]{3,31}")
        private const val LEAD = 30  // a found word further in than this: the line starts nearer to it

        fun start(context: Context) = context.startActivity(Intent(context, SearchActivity::class.java))
    }
}
