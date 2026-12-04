package com.q43b.tgflip

import android.Manifest
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.format.Formatter
import android.graphics.drawable.Drawable
import android.text.Spanned
import android.text.TextUtils
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

// Shows one chat's latest messages and adds new ones live.
// Opening a chat does not mark it as read: that sends a read receipt, so it stays a deliberate action.
class ChatActivity : AppCompatActivity() {
    private lateinit var connection: TextView
    private lateinit var chatTitle: TextView
    // Typing and online status in the header (2.0, Presence.kt)
    private val typing = TypingTracker { updateHeader() }
    private var personStatus: UserStatus? = null  // private chats: the other person's
    private var presenceTicker: Job? = null
    private var typedAt = 0L  // the message box last changed
    private var sentAction: String? = null  // what Telegram was last told I'm doing
    private var sentActionAt = 0L
    private lateinit var status: TextView
    private lateinit var messageList: OkListView
    private lateinit var messageAdapter: ArrayAdapter<CharSequence>
    private val rows = mutableListOf<CharSequence>()  // the adapter's own list, for updating one row

    // What each row of the list is: the message it belongs to (an index into messages, -1 for the
    // "Load older messages" row) and whether it is that message's media row. A message with media
    // has two rows, kept together by MessageRowAdapter.
    // Rows that aren't a message have a negative messageIndex: OLDER_ROW, DAY_ROW, WRITE_ROW.
    private class RowRef(val messageIndex: Int, val media: Boolean)

    private var pinnedMessages: List<Message> = emptyList()  // newest first; the newest shows in pinnedBar
    private lateinit var pinnedBar: TextView
    private lateinit var gifs: GifLoader
    private val gifPlayer = GifPlayer()
    private val openPoll = registerForActivityResult(PollActivity.Open()) { result ->
        result?.let { (id, poll) -> messages.find { it.id == id }?.let { replaceMessage(it.copy(poll = poll)) } }
    }
    private val refs = mutableListOf<RowRef>()
    private var lastGroup = -2  // the message that had the focus when the rows were last drawn
    private lateinit var messageInput: EditText
    private lateinit var softKeys: SoftKeyBar
    private val messages = mutableListOf<Message>()
    private var loadJob: Job? = null  // the page load in flight (loadMessages)
    private var pendingGoTo: Long? = null  // opened from search: the message to go to
    private var messageLimit = PAGE_SIZE  // grows by a page with each "Load older messages"
    private var hasOlder = false  // the "Load older messages" row is shown
    private var unread = 0
    private var sending = false
    private var downloadingFile = false
    private var markingRead = false

    // Entries of the menu that OK on a message opens. New message features go here.
    private val messageActions = listOf(
        MessageAction(R.string.action_view_photo, isAvailable = { it.image != null }) {
            ImageActivity.start(this, chatId, it.id)
        },
        MessageAction(R.string.action_play_video, isAvailable = { it.video != null }) {
            VideoActivity.start(this, chatId, it.id)
        },
        MessageAction(R.string.action_play_round, isAvailable = { it.round != null }) {
            VideoActivity.start(this, chatId, it.id, round = true)
        },
        // A call line in a private chat: call them (back). Direct accounts only (Calling)
        MessageAction(R.string.action_call_back, isAvailable = { it.call != null && isPrivateChat() && Calling.available(this) }) {
            Calling.call(this, chatId)
        },
        // In a group: ask Telegram who has read my message (it only tells for small groups, recent messages)
        MessageAction(R.string.action_request_reads, isAvailable = { it.out && it.call == null && !isPrivateChat() && !isChannel() }) {
            requestReads(it)
        },
        // Addresses, @usernames and mentions in the text (2.0): one opens at once, several are listed
        MessageAction(R.string.action_open_link, isAvailable = { it.links.isNotEmpty() }) { openLinks(it) },
        MessageAction(R.string.action_open_file, isAvailable = { it.file != null }) {
            downloadFile(it, open = true)
        },
        MessageAction(R.string.action_download_file, isAvailable = { it.file != null }) {
            downloadFile(it)
        },
        MessageAction(R.string.action_view_sticker, isAvailable = { it.sticker != null && StickerSetting.showsPictures(this) }) {
            ImageActivity.startSticker(this, chatId, it.id, it.sticker!!.id, it.sticker.kind)
        },
        // Its pack in the sticker screen: send from it, or add it to my packs
        MessageAction(R.string.action_view_pack, isAvailable = { it.sticker != null }) {
            pickSticker.launch(StickerPickerActivity.PackOf(it.sticker!!.id, chatId, it.id))
        },
        MessageAction(R.string.action_play, isAvailable = { it.voice != null && voice.currentId != it.id }) {
            voice.play(chatId, it.id)
        },
        MessageAction(R.string.action_stop, isAvailable = { voice.currentId == it.id }) { voice.stop() },
        // Call records can only be deleted: Telegram refuses replies to them and forwarding them
        MessageAction(R.string.action_open_poll, isAvailable = { it.poll != null }) { openMedia(it) },
        MessageAction(R.string.action_play_gif, isAvailable = { it.gif != null }) { openMedia(it) },
        MessageAction(R.string.action_open_contact, isAvailable = { it.contact != null }) { openMedia(it) },
        MessageAction(R.string.action_dial, isAvailable = { it.contact?.phone?.isNotEmpty() == true && it.contact.userId != null }) {
            dial(it.contact!!.phone)
        },
        MessageAction(R.string.action_open_map, isAvailable = { it.location != null }) { openMedia(it) },
        MessageAction(R.string.action_reply, isAvailable = { it.call == null && it.service == null }, perform = ::startReply),
        MessageAction(R.string.action_react, isAvailable = { it.call == null && it.service == null }, perform = ::startReact),
        MessageAction(R.string.action_go_to_original, isAvailable = { it.replyToId != null }, perform = ::goToOriginal),
        // Own text messages only; Telegram itself refuses edits after its time limit
        MessageAction(R.string.action_edit, isAvailable = { it.out && it.text.isNotEmpty() }, perform = ::startEdit),
        MessageAction(R.string.action_forward, isAvailable = { it.call == null && it.service == null }, perform = ::startForward),
        MessageAction(R.string.action_pin, isAvailable = { !it.pinned && it.service == null && it.call == null }) { startPin(it) },
        MessageAction(R.string.action_unpin, isAvailable = { it.pinned }) { pin(it, unpin = true, both = true) },
        MessageAction(R.string.action_delete, perform = ::startDelete),
        // Other people's messages: in groups senderId says whose, in a private chat it's the chat's person
        MessageAction(R.string.action_view_profile, isAvailable = { senderOf(it) != null }, perform = ::viewSenderProfile),
        // Groups only: a private chat is already that
        MessageAction(R.string.action_message_privately, isAvailable = { it.senderId != null }, perform = ::messageSender),
    )

    // What the message box does next: a plain message, a reply, or an edit.
    // The bar above the box says which; Back cancels it instead of leaving the chat.
    private lateinit var composeBar: TextView
    private var replyingTo: Message? = null
    private var editing: Message? = null
    // Drafts (2.0): what Telegram keeps as this chat's draft, so leaving saves only a change
    private var telegramDraft = ""
    // A public group or channel I'm only looking at (2.0): the Write row joins it instead
    private var notJoined = false
    private var draftAsked = false
    // Back while the box is open: first cancels a reply or edit, then closes the box (a draft stays)
    private val cancelComposeOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = if (replyingTo != null || editing != null) cancelCompose() else hideWriter(toList = true)
    }

    private lateinit var api: Backend
    private lateinit var cache: LocalCache
    private lateinit var voice: VoicePlayer
    private lateinit var stickers: StickerLoader
    private lateinit var customEmoji: StickerLoader  // text-sized pictures for custom emoji
    private var redrawSoon: Job? = null
    private lateinit var recorder: VoiceRecorder

    // Android asks the user once; after a yes, recording starts right away
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recorder.start() else showStatus(getString(R.string.voice_no_microphone))
    }
    // The phone's picture picker (Kyocera's Data Folder on the flip phone); its answer is
    // the chosen picture, or nothing when Back was pressed
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let(::chooseHowToSend)
    }
    // Search in this chat (F2 > Search): the chosen message gets highlighted, loading older pages to it
    private val searchHere = registerForActivityResult(SearchActivity.PickMessage()) { id ->
        if (id != null) goToFound(id)
    }

    private val pickSticker = registerForActivityResult(StickerPickerActivity.Pick()) { sticker ->
        sticker?.let(::sendSticker)
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let(::chooseHowToSendVideo)
    }
    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let(::sendFile)
    }
    private var style = ChatStyle.Style.TIDY  // Settings > Appearance > Chat style, read when the chat opens
    private lateinit var reader: ScrollView  // Inbox style: one message opened to read
    private lateinit var readerText: TextView
    private var readingIndex = -1  // the message open in the reader, -1 = none
    private val closeReaderOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeReader()
    }
    private var chatId = 0L
    private var chatReactions: List<String>? = null  // what this chat allows, asked once per screen
    private var topicId: Long? = null  // set when this is one topic of a forum group
    private var live: LiveConnection? = null
    private var wasConnected = false


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_chat)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            // Also make room for an on-screen keyboard, so it never covers the message box
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // The list screen only opens this after settings are saved, but be safe
        // Without a server for the current mode the screen still opens from the saved copy;
        // sending and the other actions then fail with their usual messages
        val settings = ServerSettings(this)
        api = Backends.create(this)
        style = ChatStyle.load(this)
        cache = LocalCache(this)
        chatId = intent.getLongExtra(EXTRA_CHAT_ID, 0)
        if (savedInstanceState == null && intent.hasExtra(EXTRA_GO_TO)) pendingGoTo = intent.getLongExtra(EXTRA_GO_TO, 0)
        if (intent.hasExtra(EXTRA_TOPIC_ID)) topicId = intent.getLongExtra(EXTRA_TOPIC_ID, 0)
        notJoined = intent.getBooleanExtra(EXTRA_PUBLIC, false)
        voice = VoicePlayer(this, lifecycleScope, ::refreshRow).also { it.api = api }
        // Animated (Settings > Stickers, since 0.16.0-beta): animated and video stickers play
        stickers = StickerLoader(this, lifecycleScope, plays = StickerSetting.plays(this)) {
            messageAdapter.notifyDataSetChanged()
        }.also { it.api = api }
        // Custom emoji pictures are part of the rows' text, so rows are rebuilt when they
        // arrive (at most a few times a second while many come in)
        customEmoji = StickerLoader(this, lifecycleScope, StickerLoader.EMOJI_SIZE_DP) { redrawRowsSoon() }
            .also { it.api = api }
        gifs = GifLoader(this, lifecycleScope) { messageAdapter.notifyDataSetChanged() }.also { it.api = api }
        recorder = VoiceRecorder(this, ::sendVoice)
        volumeControlStream = AudioManager.STREAM_MUSIC  // the volume keys set how loud voice messages play

        connection = findViewById(R.id.connection)
        connection.setOnClickListener { openConnectionLog(this) }  // a tap only: Up in a chat loads older messages
        status = findViewById(R.id.status)
        messageList = findViewById(R.id.message_list)
        messageList.wrapsDown = false  // Down on the newest message goes to the message box
        findViewById<TextView>(R.id.call_bar).followsCall(this, messageList)  // back to a call
        chatTitle = findViewById(R.id.chat_title)
        updateHeader()
        pinnedBar = findViewById(R.id.pinned_bar)
        pinnedBar.setOnClickListener { showPinned() }  // touchscreens; the d-pad goes through F2 > Pinned messages
        // Sticker pictures under sticker messages, unless Settings says data saver
        messageAdapter = MessageRowAdapter(this, rows, gifPlayer, ::rowInfo)
        messageList.adapter = messageAdapter
        // The partner row of the focused row gets a faint tint: redraw when the focus moves to another
        // message, or leaves the list
        messageList.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = redrawIfGroupChanged()
            override fun onNothingSelected(parent: AdapterView<*>?) = redrawIfGroupChanged()
        }
        messageList.setOnFocusChangeListener { _, _ -> lastGroup = -2; redrawIfGroupChanged() }
        // OK on a message opens its menu (OkListView takes OK before the keyboard app);
        // the click listener covers touch taps
        messageList.onOk = ::onRowChosen
        messageList.setOnItemClickListener { _, _, position, _ -> onRowChosen(position) }
        composeBar = findViewById(R.id.compose_bar)
        onBackPressedDispatcher.addCallback(this, cancelComposeOnBack)
        reader = findViewById(R.id.reader)
        readerText = findViewById(R.id.reader_text)
        onBackPressedDispatcher.addCallback(this, closeReaderOnBack)  // added last: asked first

        // OK on the keypad sends. We act on key-up and swallow key-down too,
        // so one press can never send twice.
        messageInput = findViewById(R.id.message_input)
        messageInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { typedAt = System.currentTimeMillis() }
        })
        // Up from the box into the messages closes it again while it is empty
        messageInput.setOnFocusChangeListener { _, focused ->
            if (!focused && messageInput.text.isBlank()) messageInput.post { hideWriter(toList = false) }
        }
        messageInput.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) {
                return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_UP) sendCurrentText()
            true
        }
        // Soft key labels: "Mark as read (N)" above F1 only while there is something to
        // mark; "Menu" above F2 always. Tapping them works too on a touchscreen.
        softKeys = SoftKeyBar(this)
        softKeys.onLeftTap(::markAsRead)
        softKeys.onRightTap(::showSoftKeyMenu)
        softKeys.setRight(getString(R.string.soft_key_menu))
        unread = intent.getIntExtra(EXTRA_UNREAD, 0)
        updateReadKey()

        // The send button of an on-screen keyboard, if the phone shows one
        messageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentText()
                true
            } else {
                false
            }
        }
    }

    override fun onStart() {
        super.onStart()
        stickers.resume()
        wasConnected = false
        if (api.hasServer) {
            live = LiveConnection(api, lifecycleScope, ::showConnection, ::onServerEvent).also { it.start() }
        } else {
            connection.showNoServerDot()
        }
        lifecycleScope.launch {
            // On a fresh screen, show the messages saved last time while the real ones load
            if (messages.isEmpty()) {
                withContext(Dispatchers.IO) { cache.loadMessages(chatId, topicId) }?.let(::showMessages)
            }
            loadStatus()
            loadDraft()
            val goTo = pendingGoTo
            pendingGoTo = null
            if (goTo != null) goToFound(goTo) else loadMessages(quiet = false)
            loadPinned()
        }
        refreshUnread()  // may have changed while the app was in the background
        messageList.post { updateReadKey() }  // once started: without Quiet reading, opening marks it read
        api.chatShown(chatId, true)
        presenceTicker = lifecycleScope.launch {
            while (true) {
                tellWhatImDoing()
                delay(1000)
            }
        }
    }

    override fun onStop() {
        stickers.pause()  // nothing plays while the chat isn't shown
        gifPlayer.stop()
        voice.stop()
        recorder.cancel()
        presenceTicker?.cancel()
        api.chatShown(chatId, false)
        saveDraft()
        tellWhatImDoing(leaving = true)
        typing.clear()
        live?.stop()
        live = null
        super.onStop()
    }

    // Left soft key = mark as read, right soft key = the soft key menu (F1 / F2, or
    // SOFT_LEFT / SOFT_RIGHT, depending on the phone). The menu is on the right because the
    // phone's keyboard app uses F1 while typing. Caught here, before the list sees them;
    // we act on key-up, like sending.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (readingIndex >= 0 && readerKey(event)) return true
        if (event.isLeftSoftKey()) {
            if (event.action == KeyEvent.ACTION_UP) markAsRead()
            return true
        }
        if (event.isRightSoftKey()) {
            if (event.action == KeyEvent.ACTION_UP) showSoftKeyMenu()
            return true
        }
        // D-pad Right in a group (or channel, or one of its topics) opens the group info.
        // Only from the messages: in the text box Right keeps moving the cursor.
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !isPrivateChat() && !messageInput.hasFocus()) {
            if (event.action == KeyEvent.ACTION_UP) {
                GroupInfoActivity.start(this, chatId, intent.getStringExtra(EXTRA_CHAT_NAME).orEmpty())
            }
            return true
        }
        // The phone's CALL key in a private chat calls that person (Direct accounts: Calling)
        if (event.keyCode == KeyEvent.KEYCODE_CALL && isPrivateChat() && Calling.available(this)) {
            if (event.action == KeyEvent.ACTION_UP) Calling.call(this, chatId)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // People's ids are positive, groups' and channels' negative (Telethon's peer ids)
    private fun isPrivateChat() = chatId > 0

    // The header: the chat's name, then who is typing, or in a private chat the person's online status
    private fun updateHeader() {
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val topic = topicId?.takeIf { it != Topic.GENERAL_ID }
        val sub = Presence.typingText(this, typing.typers(chatId, topic), group = !isPrivateChat())
            ?: if (isPrivateChat()) Presence.statusText(this, personStatus) else null
        if (sub == null) {
            chatTitle.text = title
            return
        }
        val line = SpannableString(" · $sub")
        line.setSpan(RelativeSizeSpan(0.8f), 0, line.length, 0)
        line.setSpan(StyleSpan(android.graphics.Typeface.NORMAL), 0, line.length, 0)
        line.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), 0, line.length, 0)
        chatTitle.text = TextUtils.concat(title, line)
    }

    // A private chat's person: online or last seen (asked on open and after reconnects; live after that)
    private fun loadStatus() {
        if (!isPrivateChat()) return
        lifecycleScope.launch {
            val status = runCatching { withContext(Dispatchers.IO) { api.getProfile(chatId) } }.getOrNull()?.status ?: return@launch
            personStatus = status
            updateHeader()
        }
    }

    // Tells the chat I'm recording a voice message, or typing (the box changed in the last few seconds),
    // as Telegram's apps do; repeated while it lasts, since Telegram shows it for about 6 s. A recording
    // that ends without sending is cancelled at once.
    private fun tellWhatImDoing(leaving: Boolean = false) {
        val now = System.currentTimeMillis()
        val action = when {
            leaving || QuietReading.isOn(this) -> null
            recorder.isRecording -> "voice"
            now - typedAt < TYPING_SHOWN_MS && messageInput.text.isNotBlank() -> "typing"
            else -> null
        }
        val send = when {
            action != null && (action != sentAction || now - sentActionAt > REPEAT_ACTION_MS) -> action
            action == null && sentAction == "voice" -> "cancel"
            else -> null
        }
        if (action == null) sentAction = null
        if (send == null) return
        if (action != null) {
            sentAction = action
            sentActionAt = now
        }
        val api = api
        val chatId = chatId
        val topicId = topicId
        lifecycleScope.launch(Dispatchers.IO) { runCatching { api.sendTyping(chatId, topicId, send) } }
    }

    // Whose profile "View profile" opens: the sender in a group, the other person in a
    // private chat; null for my own messages and channel posts
    private fun senderOf(message: Message): Long? = when {
        message.senderId != null -> message.senderId
        isPrivateChat() && !message.out -> chatId
        else -> null
    }

    private fun viewSenderProfile(message: Message) {
        val id = senderOf(message) ?: return
        // In a private chat, the name is the chat's; "Send message" only from groups
        val name = message.sender ?: intent.getStringExtra(EXTRA_CHAT_NAME).orEmpty()
        ProfileActivity.start(this, id, name, canMessage = !isPrivateChat())
    }

    // Opens the private chat with the sender; if there is none yet, Telegram creates it
    // with the first message sent there
    private fun messageSender(message: Message) {
        val id = message.senderId ?: return
        start(this, Chat(id, message.sender.orEmpty(), unread = 0, forum = false))
    }

    // F2 (since 2.0): a 3×3 grid in fixed places: send a picture, video or file on top; voice, a sticker,
    // a quick phrase in the middle; the chat's pinned messages, the highlighted sticker's pack, and the
    // chat's info (a group's, or the person's profile) at the bottom
    private fun showSoftKeyMenu() {
        KeyGrid.show(this, getString(R.string.soft_key_menu), listOf(
            KeyGrid.Item("🖼", getString(R.string.grid_photo)) { startPick(pickPhoto, "image/*") },
            KeyGrid.Item("🎬", getString(R.string.grid_video)) { startPick(pickVideo, "video/*") },
            KeyGrid.Item("📄", getString(R.string.grid_file)) { startPick(pickFile, "*/*") },
            KeyGrid.Item("🎤", getString(R.string.grid_voice)) { startRecording() },
            KeyGrid.Item("🏷", getString(R.string.grid_sticker)) { pickSticker.launch(null) },
            KeyGrid.Item("💬", getString(R.string.grid_phrase)) { showQuickPhrases() },
            KeyGrid.Item("📌", getString(R.string.grid_pinned), enabled = pinnedMessages.isNotEmpty()) { showPinned() },
            KeyGrid.Item("🔍", getString(R.string.grid_search)) {
                searchHere.launch(SearchActivity.InChat(chatId, topicId, intent.getStringExtra(EXTRA_CHAT_NAME).orEmpty()))
            },
            KeyGrid.Item("👥", getString(R.string.grid_info)) { showChatInfo() },
        ))
    }

    // A group's (or channel's, or topic's group's) info, or in a private chat the person's profile
    private fun showChatInfo() {
        val name = intent.getStringExtra(EXTRA_CHAT_NAME).orEmpty()
        if (isPrivateChat()) ProfileActivity.start(this, chatId, name, canMessage = false)
        else GroupInfoActivity.start(this, chatId, name)
    }

    private fun showComingLater() {
        val text = getString(R.string.coming_later)
        showStatus(text)
        hideStatusLater(text)
    }

    private fun startRecording() {
        if (!recorder.isSupported) {
            showStatus(getString(R.string.voice_record_needs_10))
            return
        }
        voice.stop()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            recorder.start()
        } else {
            askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // ACTION_PICK goes straight to the phone's own picker (Kyocera's Data Folder, for photos
    // and videos alike); phones without one get the general file picker
    private fun startPick(launcher: ActivityResultLauncher<Intent>, type: String) {
        val pick = Intent(Intent.ACTION_PICK).setType(type)
        val getContent = Intent(Intent.ACTION_GET_CONTENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE)
        try {
            launcher.launch(pick)
        } catch (e: ActivityNotFoundException) {
            try {
                launcher.launch(getContent)
            } catch (e: ActivityNotFoundException) {
                showStatus(getString(R.string.photo_no_picker))
            }
        }
    }

    private fun chooseHowToSendVideo(uri: Uri) {
        val items = listOf(R.string.video_send_optimized, R.string.video_send_original)
        MessageMenu.choose(this, getString(R.string.video_send_title), items.map(::getString)) { which ->
            if (which == 0) optimizeAndSend(uri) else sendVideo(uri)
        }
    }

    // Shrinks the video on the phone first (VideoOptimizer, into a file in cacheDir that is
    // deleted once sent or given up), then sends that
    private fun optimizeAndSend(uri: Uri) {
        if (sending) return
        sending = true
        showStatus(getString(R.string.video_optimizing, 0))
        val optimized = File(cacheDir, "optimized.mp4")
        lifecycleScope.launch {
            try {
                VideoOptimizer.optimize(this@ChatActivity, uri, optimized) { percent ->
                    showStatus(getString(R.string.video_optimizing, percent))
                }
                sending = false
                sendVideo(Uri.fromFile(optimized), cleanup = optimized)
            } catch (e: IOException) {
                sending = false
                optimized.delete()
                showStatus(getString(R.string.video_optimize_failed))
            }
        }
    }

    // Request reads: the names of the people who read my message, and when
    private fun requestReads(message: Message) {
        showStatus(getString(R.string.reads_asking))
        lifecycleScope.launch {
            val readers = try {
                withContext(Dispatchers.IO) { api.getReadBy(chatId, message.id) }
            } catch (e: IOException) {
                showStatus(getString(R.string.reads_failed))
                hideStatusLater(getString(R.string.reads_failed))
                return@launch
            }
            status.visibility = View.GONE
            val text = if (readers.isEmpty()) getString(R.string.reads_nobody)
            else readers.joinToString("\n", prefix = getString(R.string.reads_title, readers.size) + "\n") { (name, date) ->
                if (date == null) name else "$name · ${MessageFormat.time(date)}"
            }
            AlertDialog.Builder(this@ChatActivity)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show()
                .also { Themer.apply(it) }
        }
    }

    // A file: the server gets it from Telegram, then it is saved in Downloads/Dpadgram (through
    // the media store, no permission needed from Android 10 on), where the phone's own file
    // manager finds it. The status line follows both steps. With open, the phone's app for that
    // type then opens it. A copy saved before is used again while the phone still has it.
    private fun downloadFile(message: Message, open: Boolean = false) {
        val info = message.file ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            showStatus(getString(R.string.file_needs_10))
            hideStatusLater(getString(R.string.file_needs_10))
            return
        }
        if (downloadingFile) return
        val known = FileSender.savedCopy(this, chatId, message.id)
        if (known != null) {
            if (open) openSavedFile(known, info) else {
                val text = getString(R.string.file_already_saved, SaveLocation.placeOf(this, known, Environment.DIRECTORY_DOWNLOADS))
                showStatus(text)
                hideStatusLater(text)
            }
            return
        }
        if (info.size > FileSender.MAX_BYTES) {
            showStatus(getString(R.string.file_too_big))
            hideStatusLater(getString(R.string.file_too_big))
            return
        }
        downloadingFile = true
        showStatus(getString(R.string.file_server_fetching))
        val temp = File(cacheDir, "download_${chatId}_${message.id}.part")
        var lastProgress = 0L
        var savedUri: Uri? = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    api.download(Download.Kind.FILE, chatId, message.id).saveTo(temp) { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgress >= 300) {
                            lastProgress = now
                            runOnUiThread {
                                showStatus(getString(R.string.video_downloading,
                                    Formatter.formatShortFileSize(this@ChatActivity, done),
                                    Formatter.formatShortFileSize(this@ChatActivity, if (total > 0) total else info.size)))
                            }
                        }
                    }
                    val uri = FileSender.saveToDownloads(this@ChatActivity, temp,
                        info.name.ifEmpty { "TGFlip_${chatId}_${message.id}${info.ext}" }, FileSender.mimeOf(info.mime, info.ext))
                    FileSender.remember(this@ChatActivity, chatId, message.id, uri)
                    savedUri = uri
                    getString(R.string.file_saved, SaveLocation.placeOf(this@ChatActivity, uri, Environment.DIRECTORY_DOWNLOADS))
                } catch (e: TooBigException) {
                    getString(R.string.file_too_big)
                } catch (e: IOException) {
                    getString(R.string.file_not_loaded)
                } finally {
                    temp.delete()
                }
            }
            downloadingFile = false
            val uri = savedUri
            if (open && uri != null) openSavedFile(uri, info) else {
                showStatus(result)
                hideStatusLater(result)
            }
        }
    }

    // Hands the saved copy to the phone's app for its type (read access to that one file only)
    private fun openSavedFile(uri: Uri, info: FileInfo) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, FileSender.mimeOf(info.mime, info.ext))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
            status.visibility = View.GONE
        } catch (e: ActivityNotFoundException) {
            val text = getString(R.string.file_no_app, info.ext.ifEmpty { getString(R.string.file_this_kind) },
                SaveLocation.placeOf(this, uri, Environment.DIRECTORY_DOWNLOADS))
            showStatus(text)
            hideStatusLater(text)
        }
    }

    // Sends the file as a plain document, as a reply if one is being written; text in the
    // message box becomes its caption. If sending fails, a dialog offers to try again.
    private fun sendFile(uri: Uri) {
        if (sending) return
        sending = true
        showStatus(getString(R.string.file_preparing))
        val caption = if (editing == null) messageInput.text.toString().trim() else ""
        val replyToId = replyingTo?.id
        var lastProgress = 0L
        lifecycleScope.launch {
            try {
                val (id, file) = withContext(Dispatchers.IO) {
                    val file = FileSender.prepare(this@ChatActivity, uri)
                    val id = api.sendFile(
                        chatId, topicId, file, { FileSender.open(this@ChatActivity, uri) }, caption, replyToId,
                        onProgress = { done, total ->
                            val now = System.currentTimeMillis()
                            if (now - lastProgress >= 300) {
                                lastProgress = now
                                runOnUiThread {
                                    showStatus(getString(R.string.file_sending,
                                        Formatter.formatShortFileSize(this@ChatActivity, done),
                                        Formatter.formatShortFileSize(this@ChatActivity, total)))
                                }
                            }
                        },
                        onSent = { runOnUiThread { showStatus(getString(R.string.file_server_sending)) } },
                    )
                    id to file
                }
                if (caption.isNotEmpty()) messageInput.text.clear()
                if (replyToId != null) cancelCompose()
                status.visibility = View.GONE
                val ext = file.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".${it.lowercase()}" }
                val sent = Message(id, caption, out = true, date = MessageFormat.now(), replyToId = replyToId,
                    file = FileInfo(file.name, ext, file.size, ""))
                addMessage(sent, follow = true)
            } catch (e: FileSender.TooLargeException) {
                showStatus(getString(R.string.file_send_too_big))
            } catch (e: TooBigException) {
                showStatus(getString(R.string.file_send_too_big))
            } catch (e: IOException) {
                status.visibility = View.GONE
                AlertDialog.Builder(this@ChatActivity)
                    .setMessage(R.string.file_send_failed)
                    .setPositiveButton(R.string.voice_retry) { _, _ -> sendFile(uri) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .setCancelable(false)
                    .show()
                    .also { Themer.apply(it) }
            } finally {
                sending = false
            }
        }
    }

    // Sends the video file, as a reply if one is being written; text in the message box
    // becomes its caption. The status line counts the upload to the server, then says the
    // server is passing it on to Telegram (the long part). If sending fails, a dialog offers
    // to try again. cleanup: a temporary file (an optimized copy) to delete when done.
    private fun sendVideo(uri: Uri, cleanup: File? = null) {
        if (sending) return
        sending = true
        showStatus(getString(R.string.video_preparing))
        val caption = if (editing == null) messageInput.text.toString().trim() else ""
        val replyToId = replyingTo?.id
        var lastProgress = 0L
        lifecycleScope.launch {
            try {
                val (id, video) = withContext(Dispatchers.IO) {
                    val video = VideoSender.prepare(this@ChatActivity, uri)
                    val id = api.sendVideo(
                        chatId, topicId, video, { VideoSender.open(this@ChatActivity, uri) }, caption, replyToId,
                        onProgress = { done, total ->
                            val now = System.currentTimeMillis()
                            if (now - lastProgress >= 300) {
                                lastProgress = now
                                runOnUiThread {
                                    showStatus(getString(R.string.video_sending,
                                        Formatter.formatShortFileSize(this@ChatActivity, done),
                                        Formatter.formatShortFileSize(this@ChatActivity, total)))
                                }
                            }
                        },
                        onSent = { runOnUiThread { showStatus(getString(R.string.video_server_sending)) } },
                    )
                    VideoSender.keepCopy(this@ChatActivity, uri, chatId, id)
                    id to video
                }
                cleanup?.delete()
                if (caption.isNotEmpty()) messageInput.text.clear()
                if (replyToId != null) cancelCompose()
                status.visibility = View.GONE
                val sent = Message(id, caption, out = true, date = MessageFormat.now(), replyToId = replyToId,
                    video = VideoInfo(video.seconds, video.width, video.height, video.size))
                addMessage(sent, follow = true)
            } catch (e: VideoSender.TooLargeException) {
                cleanup?.delete()
                showStatus(getString(R.string.video_send_too_big))
            } catch (e: TooBigException) {
                cleanup?.delete()
                showStatus(getString(R.string.video_send_too_big))
            } catch (e: IOException) {
                status.visibility = View.GONE
                AlertDialog.Builder(this@ChatActivity)
                    .setMessage(R.string.video_send_failed)
                    .setPositiveButton(R.string.voice_retry) { _, _ -> sendVideo(uri, cleanup) }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> cleanup?.delete() }
                    .setCancelable(false)
                    .show()
                    .also { Themer.apply(it) }
            } finally {
                sending = false
            }
        }
    }

    private fun chooseHowToSend(uri: Uri) {
        val items = listOf(R.string.photo_send_optimized, R.string.photo_send_original)
        MessageMenu.choose(this, getString(R.string.photo_send_title), items.map(::getString)) { which ->
            sendPhoto(uri, optimized = which == 0)
        }
    }

    // Sends a sticker chosen in the picker, as a reply if one is being written
    private fun sendSticker(sticker: StickerInfo) {
        if (sending) return
        sending = true
        showStatus(getString(R.string.sending))
        val replyToId = replyingTo?.id
        lifecycleScope.launch {
            try {
                val id = withContext(Dispatchers.IO) { api.sendSticker(chatId, topicId, sticker.id, replyToId) }
                if (replyToId != null) cancelCompose()
                status.visibility = View.GONE
                addMessage(Message(id, "", out = true, date = MessageFormat.now(), replyToId = replyToId, sticker = sticker),
                    follow = true)
            } catch (e: IOException) {
                showStatus(getString(R.string.sticker_send_failed))
            } finally {
                sending = false
            }
        }
    }

    // Sends the picture, as a reply if one is being written; text in the message box becomes
    // its caption. If sending fails, a dialog offers to try again.
    private fun sendPhoto(uri: Uri, optimized: Boolean) {
        if (sending) return
        sending = true
        showStatus(getString(R.string.photo_sending))
        val caption = if (editing == null) messageInput.text.toString().trim() else ""
        val replyToId = replyingTo?.id
        lifecycleScope.launch {
            try {
                val (id, prepared) = withContext(Dispatchers.IO) {
                    val prepared = PhotoSender.prepare(this@ChatActivity, uri, optimized)
                    api.sendPhoto(chatId, topicId, prepared.bytes, prepared.mimeType, caption, replyToId) to prepared
                }
                if (caption.isNotEmpty()) messageInput.text.clear()
                if (replyToId != null) cancelCompose()
                status.visibility = View.GONE
                val sent = Message(id, caption, out = true, date = MessageFormat.now(), replyToId = replyToId,
                    image = ImageInfo(prepared.width, prepared.height))
                addMessage(sent, follow = true)
            } catch (e: PhotoSender.TooLargeException) {
                showStatus(getString(R.string.photo_too_large))
            } catch (e: IOException) {
                status.visibility = View.GONE
                AlertDialog.Builder(this@ChatActivity)
                    .setMessage(R.string.photo_send_failed)
                    .setPositiveButton(R.string.voice_retry) { _, _ -> sendPhoto(uri, optimized) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                    .also { Themer.apply(it) }
            } finally {
                sending = false
            }
        }
    }

    // Sends the recording, as a reply if one is being written. If that fails, a dialog
    // offers to try again, so a recording is not lost to a bad connection.
    private fun sendVoice(file: File, seconds: Int) {
        sending = true
        showStatus(getString(R.string.voice_sending))
        val replyToId = replyingTo?.id
        lifecycleScope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    val id = api.sendVoice(chatId, topicId, file.readBytes(), seconds, replyToId)
                    // Keep it as the saved copy of the new message, so playing it needs no download
                    val saved = File(MediaCache.folder(this@ChatActivity, "voice").also { it.mkdirs() }, "${chatId}_$id.ogg")
                    if (!file.renameTo(saved)) file.delete()
                    id
                }
                if (replyToId != null) cancelCompose()
                status.visibility = View.GONE
                val sent = Message(id, "", out = true, date = MessageFormat.now(), replyToId = replyToId,
                    voice = VoiceInfo(seconds))
                addMessage(sent, follow = true)
            } catch (e: IOException) {
                status.visibility = View.GONE
                AlertDialog.Builder(this@ChatActivity)
                    .setMessage(R.string.voice_send_failed)
                    .setPositiveButton(R.string.voice_retry) { _, _ -> sendVoice(file, seconds) }
                    .setNegativeButton(R.string.voice_discard) { _, _ -> file.delete() }
                    .setCancelable(false)
                    .show()
                    .also { Themer.apply(it) }
            } finally {
                sending = false
            }
        }
    }

    private fun showQuickPhrases() {
        val phrases = QuickPhrases(this).load()
        if (phrases.isEmpty()) {
            showStatus(getString(R.string.no_quick_phrases))
            return
        }
        val items = phrases.map { MessageFormat.snippet(it, 40) }
        MessageMenu.choose(this, getString(R.string.quick_phrases), items) { insertPhrase(phrases[it]) }
    }

    // Puts the phrase into the message box at the cursor (replacing a selection), with a
    // space in front if it would otherwise stick to the previous word, then focuses the box
    private fun insertPhrase(phrase: String) {
        val text = messageInput.text
        val start = minOf(messageInput.selectionStart, messageInput.selectionEnd).coerceAtLeast(0)
        val end = maxOf(messageInput.selectionStart, messageInput.selectionEnd).coerceAtLeast(0)
        val needsSpace = start > 0 && !text[start - 1].isWhitespace()
        text.replace(start, end, if (needsSpace) " $phrase" else phrase)
        openWriter()
    }

    // OK on a message (since 2.0, docs/menus-v2-mockups.html): a 3×3 grid, each action in a fixed place
    // (the number key picks it): the most used on top, the message itself in the middle (its media's own
    // action, copy, edit mine), rarer and careful ones at the bottom (Delete away from Reply), and More
    // with everything else messageActions offers. One that doesn't apply stays in its place, greyed out.
    private fun showMessageMenu(message: Message) {
        val available = messageActions.filter { it.isAvailable(message) }
        fun has(label: Int) = available.firstOrNull { it.label == label }
        val media = MAIN_ACTIONS.take(MEDIA_ACTIONS).firstNotNullOfOrNull(::has)
        val pinAction = has(R.string.action_pin) ?: has(R.string.action_unpin)
        val inGrid = setOfNotNull(R.string.action_reply, R.string.action_react, R.string.action_forward, R.string.action_edit,
            R.string.action_pin, R.string.action_unpin, R.string.action_delete, media?.label)
        val more = available.filter { it.label !in inGrid }
        fun cell(icon: String, label: Int, action: MessageAction?) =
            KeyGrid.Item(icon, getString(label), enabled = action != null) { action?.perform(message) }
        val (mediaIcon, mediaLabel) = media?.let { KeyGrid.split(getString(it.label)) } ?: ("▶" to getString(R.string.grid_open))
        KeyGrid.show(this, snippet(message), listOf(
            cell("↩", R.string.grid_reply, has(R.string.action_reply)),
            KeyGrid.Item("😀", getString(R.string.grid_react), enabled = has(R.string.action_react) != null) { showReactGrid(message) },
            cell("➦", R.string.grid_forward, has(R.string.action_forward)),
            KeyGrid.Item(mediaIcon, mediaLabel, enabled = media != null) { media?.perform(message) },
            KeyGrid.Item("📋", getString(R.string.grid_copy), enabled = message.text.isNotEmpty()) { copyText(message) },
            cell("✎", R.string.grid_edit, has(R.string.action_edit)),
            cell("📌", if (message.pinned) R.string.grid_unpin else R.string.grid_pin, pinAction),
            cell("🗑", R.string.grid_delete, has(R.string.action_delete)),
            KeyGrid.Item("⋯", getString(R.string.grid_more), enabled = more.isNotEmpty()) {
                MessageMenu.show(this, snippet(message), message, more)
            },
        ))
    }

    // React (2 in the message menu): the chat's eight most used reactions, mine marked (picking it again
    // takes it back), and 9 for all of them
    private fun showReactGrid(message: Message) {
        lifecycleScope.launch {
            val allowed = chatReactions ?: try {
                withContext(Dispatchers.IO) { api.getReactions(chatId) }.also { chatReactions = it }
            } catch (e: IOException) {
                showStatus(getString(R.string.error_react))
                return@launch
            }
            if (allowed.isEmpty()) {
                showStatus(getString(R.string.reactions_off))
                return@launch
            }
            val mine = message.reactions.filter { it.mine }.map { it.emoji }.toSet()
            val cells = allowed.take(8).map { emoji ->
                KeyGrid.Item(emoji, "", marked = emoji in mine) { setReaction(message, if (emoji in mine) null else emoji) }
            }
            val padded = cells + List(8 - cells.size) { null }
            KeyGrid.show(this@ChatActivity, getString(R.string.react_title),
                padded + KeyGrid.Item("＋", getString(R.string.grid_all)) { startReact(message) })
        }
    }

    private fun copyText(message: Message) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.app_name), message.text))
        showStatus(getString(R.string.copied))
        hideStatusLater(getString(R.string.copied))
    }

    // Does nothing while there is nothing unread, like the web version. silent: without Quiet reading the
    // chat marks itself read as it opens and as messages come, with no status lines about it.
    private fun markAsRead(silent: Boolean = false) {
        if (markingRead || unread == 0) return
        markingRead = true
        if (!silent) showStatus(getString(R.string.marking_read))
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.markRead(chatId, topicId) }
                unread = 0
                updateReadKey()
                if (!silent) {
                    showStatus(getString(R.string.marked_read))
                    hideStatusLater(getString(R.string.marked_read))
                }
            } catch (e: IOException) {
                if (!silent) showStatus(getString(R.string.error_mark_read))
            } finally {
                markingRead = false
            }
        }
    }

    // Quiet reading (QuietReading.kt): F1 "Mark as read (N)" while there is something unread. Otherwise, as
    // in Telegram's own apps, the chat is marked read while it's on screen.
    private fun updateReadKey() {
        if (QuietReading.isOn(this)) {
            softKeys.setLeft(if (unread > 0) getString(R.string.soft_key_mark_read, unread) else null)
            return
        }
        softKeys.setLeft(null)
        if (unread > 0 && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) markAsRead(silent = true)
    }

    // Asks the server for this chat's (or topic's) unread count. Only the chat and topic
    // lists have it; if the chat is not among the first 20, keep what we have.
    private fun refreshUnread() {
        val topicId = topicId
        lifecycleScope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) {
                    if (topicId == null) api.getChatsByIds(listOf(chatId)).firstOrNull()?.unread
                    else api.getTopics(chatId).find { it.id == topicId }?.unread
                } ?: return@launch
                unread = fresh
                updateReadKey()
            } catch (e: IOException) {
                // The connection bar already shows network trouble
            }
        }
    }

    // Hides the status after a moment, unless something else has replaced it meanwhile
    private fun hideStatusLater(text: String) {
        lifecycleScope.launch {
            delay(2_000)
            if (status.text.toString() == text) status.visibility = View.GONE
        }
    }

    // Does a message get a media row under its message row? (Calls have their own line.)
    private fun hasMedia(m: Message) =
        m.call == null && m.service == null && (m.image != null || m.video != null || m.round != null || m.voice != null ||
            m.file != null || m.sticker != null || m.gif != null || m.poll != null || m.contact != null || m.location != null)

    // A sticker or GIF with its picture shown is one row: everything about the message (reply quote,
    // time, sender, caption, the media line, reactions) to the left of the picture, so it takes no more
    // room than the picture. Without pictures (data saver) it has a media row like other media.
    private fun besidePicture(m: Message) =
        style != ChatStyle.Style.INBOX &&
            (m.sticker != null || m.gif != null) && m.call == null && m.service == null && StickerSetting.showsPictures(this)

    // Since 2.0 a separate media row only when the message has words of its own to keep apart from it
    // (a caption or a reply quote); otherwise its media line is part of the message row
    // With bubbles the media line is always inside the message's box.
    private fun hasMediaRow(m: Message) = style == ChatStyle.Style.TIDY && hasMedia(m) && !besidePicture(m) &&
        (m.text.isNotEmpty() || m.replyToId != null)

    // A message drawn as a box (Bubbles): not calls and "pinned a message" lines, which stay plain lines
    private fun inBubble(m: Message) = style == ChatStyle.Style.BUBBLES && m.call == null && m.service == null

    // The media line goes into the message row itself
    private fun mediaInRow(m: Message) = hasMedia(m) && !hasMediaRow(m)

    // Tidy list (2.0): a run is messages from the same person (me, or one sender) with no more than
    // RUN_GAP_MS between them, on one day; the sender's name shows once, on the run's first message
    private fun startsRun(index: Int): Boolean {
        val m = messages.getOrNull(index) ?: return true
        val before = messages.getOrNull(index - 1) ?: return true
        if (m.call != null || m.service != null || before.call != null || before.service != null) return true
        if (MessageFormat.dayKey(m.date) != MessageFormat.dayKey(before.date)) return true
        if (runKey(m) != runKey(before)) return true
        val gap = MessageFormat.millis(m.date) - MessageFormat.millis(before.date)
        return gap !in 0..RUN_GAP_MS
    }

    private fun runKey(m: Message) = if (m.out) "me" else (m.senderId?.toString() ?: m.sender ?: "them")

    // What goes in the small column on the right of a message row: "14:05", "(edited)", "✓✓", "📌"
    private fun timeColumn(m: Message): String {
        var time = formatDate(m.date)
        if (m.edited) time += " ${getString(R.string.edited)}"
        if (m.read == true) time += " ${getString(R.string.read_mark)}"  // the other person has read it
        if (m.pinned) time += " 📌"
        return time
    }

    // The position of a message's own row (its media row, if it has one, follows it)
    private fun positionOf(messageIndex: Int) = refs.indexOfFirst { it.messageIndex == messageIndex && !it.media }

    // The message the highlighted row belongs to (null on the "Load older messages" row), and whether
    // it is its media row
    private fun focusedRef(): RowRef? {
        val position = messageList.selectedItemPosition
        return refs.getOrNull(position)?.takeIf { it.messageIndex >= 0 }
    }

    // How a row is drawn: see MessageRowAdapter
    private fun rowInfo(position: Int): MessageRowAdapter.Info {
        val ref = refs.getOrNull(position)
        if (ref == null || ref.messageIndex < 0) return MessageRowAdapter.Info(
            day = ref?.messageIndex == DAY_ROW,
            write = ref?.messageIndex == WRITE_ROW,
        )
        val message = messages.getOrNull(ref.messageIndex) ?: return MessageRowAdapter.Info()
        val focused = focusedRef()
        val focusedHere = messageList.hasFocus() && focused != null && focused.messageIndex == ref.messageIndex
        val sticker = message.sticker
        val pictures = StickerSetting.showsPictures(this)
        // A GIF: its still picture, and while its message has the focus the GIF itself, playing
        val withPicture = ref.media || besidePicture(message)
        val gif = message.gif.takeIf { withPicture && pictures }
        val picture = when {
            !withPicture || !pictures -> null
            sticker != null -> stickers.drawable(sticker.id, chatId, message.id, sticker.kind)
            gif != null -> gifs.thumb(chatId, message.id)
            else -> null
        }
        return MessageRowAdapter.Info(
            media = ref.media,
            time = null,  // since 2.0 the time sits at the end of the text (inlineTime), no column
            oneLine = style == ChatStyle.Style.INBOX,
            mine = message.out && style == ChatStyle.Style.TIDY,
            bubble = when {
                !inBubble(message) -> MessageRowAdapter.Bubble.NONE
                message.out -> MessageRowAdapter.Bubble.MINE
                else -> MessageRowAdapter.Bubble.THEIRS
            },
            partnerBelow = refs.getOrNull(position + 1)?.messageIndex == ref.messageIndex,
            partnerAbove = refs.getOrNull(position - 1)?.messageIndex == ref.messageIndex,
            partnerFocused = focusedHere && position != messageList.selectedItemPosition,
            sticker = picture,
            gifPlaying = if (gif != null && focusedHere) gifs.video(chatId, message.id) else null,
            gifWidth = gif?.width ?: 0,
            gifHeight = gif?.height ?: 0,
        )
    }

    private fun redrawIfGroupChanged() {
        val group = if (messageList.hasFocus()) focusedRef()?.messageIndex ?: -1 else -1
        if (group == lastGroup) return
        lastGroup = group
        gifPlayer.stop()  // a GIF plays only while its message has the focus
        messageAdapter.notifyDataSetChanged()
    }

    // OK on a message's own row opens its menu; OK on its media row does the media's main action
    private fun onRowChosen(position: Int) {
        val ref = refs.getOrNull(position) ?: return
        when (ref.messageIndex) {
            OLDER_ROW -> return loadOlder()
            WRITE_ROW -> return if (notJoined) joinHere() else openWriter()
            DAY_ROW -> return
        }
        if (style == ChatStyle.Style.INBOX) return openReader(ref.messageIndex)
        val message = messages[ref.messageIndex]
        if (ref.media) openMedia(message) else showMessageMenu(message)
    }

    // The main action of a media row: view the photo, play the video, play or stop the voice message,
    // download the file, view the sticker (or its pack, when pictures are off)
    private fun openMedia(m: Message) {
        when {
            m.image != null -> ImageActivity.start(this, chatId, m.id)
            m.video != null -> VideoActivity.start(this, chatId, m.id)
            m.round != null -> VideoActivity.start(this, chatId, m.id, round = true)
            m.file != null -> downloadFile(m, open = true)
            m.call != null -> if (isPrivateChat()) Calling.call(this, chatId)
            m.voice != null -> if (voice.currentId == m.id) voice.stop() else voice.play(chatId, m.id)
            m.gif != null -> VideoActivity.start(this, chatId, m.id, gif = true)
            m.poll != null -> openPoll.launch(Triple(chatId, m.id, m.poll))
            m.contact != null -> openContact(m.contact)
            m.location != null -> openMap(m.location)
            m.sticker != null ->
                if (StickerSetting.showsPictures(this)) ImageActivity.startSticker(this, chatId, m.id, m.sticker.id, m.sticker.kind)
                else pickSticker.launch(StickerPickerActivity.PackOf(m.sticker.id, chatId, m.id))
            m.links.isNotEmpty() -> openLinks(m)
        }
    }

    // "Anna joined the group", "You pinned a message"...
    private fun serviceLine(m: Message) = MessageFormat.service(this, m.service!!, m.action, m.out)

    // ---- shared contacts and places (2.0) ----

    // A person on Telegram: their profile (Send message from there); else the phone's dialer
    private fun openContact(contact: ContactInfo) {
        val userId = contact.userId
        if (userId != null) return ProfileActivity.start(this, userId, contact.name, canMessage = true)
        if (contact.phone.isNotEmpty()) dial(contact.phone)
    }

    private fun dial(phone: String) = startOrSay(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone))), R.string.no_dialer)

    // The phone's maps app, with a pin labelled by the venue's name
    private fun openMap(place: LocationInfo) {
        val point = String.format(java.util.Locale.US, "%.6f,%.6f", place.lat, place.lon)
        val label = place.title.ifEmpty { getString(R.string.location) }
        startOrSay(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point(${Uri.encode(label)})")), R.string.no_maps)
    }

    private fun startOrSay(intent: Intent, noApp: Int) {
        try {
            startActivity(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, noApp, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- links and mentions (2.0) ----

    private fun openLinks(m: Message) {
        val links = m.links.distinctBy { it.kind to it.value }
        if (links.size == 1) return Links.open(this, api, links[0], shownText(m, links[0]))
        val labels = links.map { link ->
            val shown = shownText(m, link)
            if (link.kind == "url" && shown != link.value) "$shown · ${link.value}" else shown.ifEmpty { link.value }
        }
        MessageMenu.choose(this, getString(R.string.links_title), labels) { i -> Links.open(this, api, links[i], shownText(m, links[i])) }
    }

    // The link's own words in the message ("@mia", "example.com", a hidden link's text)
    private fun shownText(m: Message, link: Link): String =
        if (link.offset >= 0 && link.offset + link.length <= m.text.length) m.text.substring(link.offset, link.offset + link.length)
        else ""

    // Asks for one more page, then keeps the highlight on the message that was at the top,
    // so Up continues into the newly loaded older ones
    private fun loadOlder() {
        messageLimit += PAGE_SIZE
        loadMessages(quiet = false, keepId = messages.firstOrNull()?.id)
    }

    // From the message menu, on a reply: highlight the message it replies to. If it isn't
    // loaded yet, load older pages until it shows up (at most MAX_SEARCH_PAGES), keeping
    // the highlight on the reply meanwhile.
    private fun goToOriginal(reply: Message) {
        goToMessage(reply.replyToId ?: return, keepId = reply.id)
    }

    // Highlights a message, loading older pages until it shows up (at most MAX_SEARCH_PAGES); keepId: the
    // message to keep highlighted meanwhile (null: wherever the highlight is)
    // step: how many more messages each page asks for (search jumps further back than replies do)
    private fun goToMessage(
        originalId: Long, keepId: Long?, step: Int = PAGE_SIZE,
        looking: Int = R.string.searching_original, notFound: Int = R.string.original_not_found,
    ) {
        // A page load still on its way would put the highlight back on the newest message
        val interrupted = loadJob?.isActive == true
        loadJob?.cancel()
        if (highlight(originalId)) {
            if (interrupted) loadMessages(quiet = true, keepId = originalId)
            return
        }
        lifecycleScope.launch {
            showStatus(getString(looking))
            for (page in 1..MAX_SEARCH_PAGES) {
                messageLimit += step
                val loaded = try {
                    withContext(Dispatchers.IO) {
                        api.getMessages(chatId, topicId, messageLimit).also { cache.saveMessages(chatId, topicId, it) }
                    }
                } catch (e: IOException) {
                    showStatus(getString(R.string.error_no_server))
                    return@launch
                }
                val found = loaded.any { it.id == originalId }
                showMessages(loaded, keepId = if (found) originalId else keepId)
                if (found) return@launch  // showMessages also hid the status line
                if (!hasOlder) break  // reached the start of the chat
            }
            showStatus(getString(notFound))
        }
    }

    // A message found by search, here or from the search screen
    private fun goToFound(id: Long) =
        goToMessage(id, keepId = null, step = SEARCH_STEP, looking = R.string.search_going, notFound = R.string.search_too_far)

    // Moves the highlight to a loaded message; false if it isn't loaded
    private fun highlight(id: Long): Boolean {
        val index = messages.indexOfFirst { it.id == id }
        if (index < 0) return false
        messageList.setSelection(positionOf(index))
        messageList.requestFocus()
        return true
    }

    // keepId: the message to highlight afterwards; null = the newest, at the bottom
    private fun loadMessages(quiet: Boolean, keepId: Long? = null) {
        if (!quiet) showStatus(getString(R.string.loading_messages))
        loadJob = lifecycleScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    api.getMessages(chatId, topicId, messageLimit).also { cache.saveMessages(chatId, topicId, it) }
                }
                showMessages(loaded, keepId)
            } catch (e: BadTokenException) {
                showStatus(getString(R.string.error_bad_token))
            } catch (e: NoServerException) {
                showStatus(getString(R.string.server_not_set_short))
            } catch (e: IOException) {
                if (!quiet) {
                    val text = if (messages.isNotEmpty()) R.string.offline_saved else R.string.error_no_server
                    showStatus(getString(text))
                }
            }
        }
    }

    // Messages newer than the loaded page are kept: they were sent or came live while it was loading.
    // (Coming back from the sticker picker reloads the chat while the sticker is being sent: the page,
    // asked for before the send, used to arrive after it and drop the sticker until the chat was reopened.)
    private fun showMessages(loaded: List<Message>, keepId: Long? = null) {
        val newest = loaded.maxOfOrNull { it.id }
        val arrived = if (newest == null) emptyList() else messages.filter { it.id > newest }
        messages.clear()
        messages.addAll(loaded)
        messages.addAll(arrived)
        if (arrived.isNotEmpty()) saveMessages()
        // A full page means the chat may go further back
        hasOlder = loaded.size >= messageLimit
        refreshRows()
        if (loaded.isEmpty()) showStatus(getString(R.string.no_messages)) else status.visibility = View.GONE
        // Newest message is at the bottom; start there, unless asked to keep a message in view
        val keepIndex = messages.indexOfFirst { it.id == keepId }
        messageList.setSelection(when {
            keepIndex >= 0 -> positionOf(keepIndex)
            messages.isNotEmpty() -> positionOf(messages.lastIndex)  // the newest message, not the Write row under it
            else -> messageAdapter.count - 1
        })
        messageList.requestFocus()
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun showConnection(state: LiveConnection.Status) {
        connection.showConnectionDot(state)
        // After a reconnect we may have missed messages, so refetch
        if (state == LiveConnection.Status.CONNECTED) {
            if (wasConnected) {
                loadMessages(quiet = true)
                loadStatus()
                loadPinned()
                refreshUnread()
            }
            wasConnected = true
        }
    }

    private fun onServerEvent(event: JSONObject) {
        if (IncomingCallAlert.handle(this, event)) return
        val type = event.optString("type")
        if (type == "deleted") {
            onLiveDelete(event)  // may come without a chat_id
            return
        }
        if (type == "status") {
            if (isPrivateChat() && event.optLong("user_id") == chatId) {
                personStatus = UserStatus.fromJson(event.optJSONObject("status"))
                updateHeader()
            }
            return
        }
        if (event.optLong("chat_id") != chatId) return
        if (typing.onEvent(event)) return
        when (type) {
            "message" -> {
                // Their message came: they're no longer typing it
                if (!event.optBoolean("out")) typing.stopped(chatId, event.optLong("sender_id").takeIf { it != 0L } ?: chatId)
                if (isInThisTopic(event)) onLiveMessage(event)
            }
            "edited" -> onLiveEdit(event)
            "draft" -> onLiveDraft(event)
            "reactions" -> onLiveReactions(event)
            "read" -> refreshUnread()  // read on another device, maybe only partly
            "read_outbox" -> if (isPrivateChat()) onLiveReadOutbox(event.optLong("max_id"))
            "poll" -> event.optJSONObject("poll")?.let { poll ->
                messages.find { it.id == event.optLong("id") }?.let { replaceMessage(it.copy(poll = PollInfo.fromJson(poll))) }
            }
            "pinned" -> onLivePinned(event)
        }
    }

    // The other person read my messages up to maxId: they get the read mark
    private fun onLiveReadOutbox(maxId: Long) {
        val newlyRead = messages.filter { it.out && it.id <= maxId && it.read != true }
        newlyRead.forEach { replaceMessage(it.copy(read = true)) }
    }

    // Edited here or on another device. Only messages on screen are updated.
    private fun onLiveEdit(event: JSONObject) {
        val id = event.optLong("id")
        val old = messages.find { it.id == id } ?: return
        val reactions = if (event.has("reactions")) Reaction.listFromJson(event.optJSONArray("reactions")) else old.reactions
        val custom = if (event.has("custom_emoji")) CustomEmoji.listFromJson(event.optJSONArray("custom_emoji")) else old.customEmoji
        val links = if (event.has("links")) Link.listFromJson(event.optJSONArray("links")) else old.links
        replaceMessage(old.copy(text = event.optString("text"), edited = event.optBoolean("edited"), reactions = reactions,
            customEmoji = custom, links = links))
    }

    // Someone reacted (or took a reaction back): only that message's line changes
    private fun onLiveReactions(event: JSONObject) =
        updateReactions(event.optLong("id"), Reaction.listFromJson(event.optJSONArray("reactions")))

    private fun updateReactions(messageId: Long, reactions: List<Reaction>) {
        val index = messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        messages[index] = messages[index].copy(reactions = reactions)
        refreshRow(messageId)
        saveMessages()
    }

    // React…: the chat's allowed reactions (my most used first), mine marked "✓"; choosing
    // mine again, or "Remove my reaction", takes it back. One reaction of mine at a time.
    private fun startReact(message: Message) {
        lifecycleScope.launch {
            val allowed = chatReactions ?: try {
                withContext(Dispatchers.IO) { api.getReactions(chatId) }.also { chatReactions = it }
            } catch (e: IOException) {
                showStatus(getString(R.string.error_react))
                return@launch
            }
            if (allowed.isEmpty()) {
                showStatus(getString(R.string.reactions_off))
                return@launch
            }
            val mine = message.reactions.filter { it.mine }.map { it.emoji }.toSet()
            val options: List<String?> = (if (mine.isEmpty()) emptyList() else listOf(null)) + allowed
            val labels = options.map {
                when (it) {
                    null -> getString(R.string.remove_reaction)
                    in mine -> "$it ✓"
                    else -> it
                }
            }
            MessageMenu.choose(this@ChatActivity, getString(R.string.react_title), labels) { which ->
                val emoji = options[which]
                setReaction(message, if (emoji in mine) null else emoji)
            }
        }
    }

    private fun setReaction(message: Message, emoji: String?) {
        lifecycleScope.launch {
            try {
                val reactions = withContext(Dispatchers.IO) { api.react(chatId, message.id, emoji) }
                if (reactions != null) updateReactions(message.id, reactions)
            } catch (e: IOException) {
                showStatus(getString(R.string.error_react))
            }
        }
    }

    // Telegram names the chat only for channels and supergroups. Without a chat_id the
    // ids belong to private chats or basic groups, where message ids are unique across
    // the whole account, but they could clash with a channel's own numbering.
    private fun onLiveDelete(event: JSONObject) {
        val inThisChat = if (event.isNull("chat_id")) !isChannel() else event.optLong("chat_id") == chatId
        if (!inThisChat) return
        val ids = event.optJSONArray("ids") ?: return
        removeMessages(List(ids.length()) { ids.getLong(it) }.toSet())
    }

    // Telegram ("marked") ids of channels and supergroups start at -1000000000000
    private fun isChannel() = chatId <= -1_000_000_000_000L

    // The server sends topic_id null for ordinary chats and for a forum's General topic
    private fun isInThisTopic(event: JSONObject): Boolean {
        val topicId = topicId ?: return true
        val eventTopic = if (event.isNull("topic_id")) null else event.optLong("topic_id")
        return if (topicId == Topic.GENERAL_ID) eventTopic == null else eventTopic == topicId
    }

    private fun onLiveMessage(event: JSONObject) {
        val message = try {
            Message.fromJson(event)
        } catch (e: JSONException) {
            return
        }
        // Follow new messages only if the user is reading the bottom of the chat
        val selected = messageList.selectedItemPosition
        val atBottom = selected == AdapterView.INVALID_POSITION || selected >= positionOf(messages.lastIndex)  // the newest, its media row, or the Write row
        if (addMessage(message, follow = atBottom) && !message.out) {
            unread++
            updateReadKey()
        }
    }

    // Our own sent messages arrive twice: from /send and as a live event. The id check keeps one.
    // Returns false if the message was already shown.
    private fun addMessage(message: Message, follow: Boolean): Boolean {
        if (messages.any { it.id == message.id }) return false
        messages.add(message)
        refreshRows()  // a new day may start with it, and the Write row stays last
        if (follow && !messageInput.hasFocus()) messageList.setSelection(positionOf(messages.size - 1))
        saveMessages()
        return true
    }

    private fun replaceMessage(updated: Message) {
        val index = messages.indexOfFirst { it.id == updated.id }
        if (index < 0) return
        messages[index] = updated
        refreshRows()  // also refreshes replies quoting it
        saveMessages()
    }

    private fun removeMessages(ids: Set<Long>) {
        if (messages.none { it.id in ids }) return
        closeReader()  // the open message (or the ones around it) may be gone
        messages.removeAll { it.id in ids }
        if (replyingTo?.id in ids || editing?.id in ids) cancelCompose()
        refreshRows()
        saveMessages()
    }

    // Rebuilds every row; the list keeps the highlight on the same position
    private fun redrawRowsSoon() {
        if (redrawSoon?.isActive == true) return
        redrawSoon = lifecycleScope.launch {
            delay(REDRAW_DELAY_MS)
            refreshRows()
        }
    }

    // Keeps the highlight on the same message's row when rows come or go above it (the pinned row)
    private fun refreshRows() {
        val before = refs.getOrNull(messageList.selectedItemPosition)
        rows.clear()
        refs.clear()
        if (hasOlder) {
            rows.add(getString(R.string.load_older))
            refs.add(RowRef(OLDER_ROW, false))
        }
        var day = ""
        messages.forEachIndexed { i, m ->
            // A day separator where a new day starts ("Today", "Yesterday", "Mon 24 Nov")
            val key = MessageFormat.dayKey(m.date)
            if (key.isNotEmpty() && key != day) {
                day = key
                rows.add(MessageFormat.dayLabel(this, m.date))
                refs.add(RowRef(DAY_ROW, false))
            }
            rows.add(if (style == ChatStyle.Style.INBOX) inboxLine(m, i) else formatMessage(m, i))
            refs.add(RowRef(i, false))
            if (hasMediaRow(m)) {
                rows.add(mediaLine(m))
                refs.add(RowRef(i, true))
            }
        }
        // The last row opens the message box (hidden until then, so the list has the room)
        rows.add(writeRowLabel())
        refs.add(RowRef(WRITE_ROW, false))
        lastGroup = -2
        messageAdapter.notifyDataSetChanged()
        if (before != null) {
            val again = refs.indexOfFirst { it.messageIndex == before.messageIndex && it.media == before.media }
            if (again >= 0 && again != messageList.selectedItemPosition) messageList.setSelection(again)
        }
    }

    // The chat's pinned messages, for the row at the top; quietly nothing when the server can't say
    private fun loadPinned() {
        lifecycleScope.launch {
            val pins = try {
                withContext(Dispatchers.IO) { api.getPinned(chatId, topicId) }
            } catch (e: IOException) {
                return@launch
            }
            pinnedMessages = pins
            showPinnedBar()
        }
    }

    // "📌 Pinned: <newest>", or "📌 Pinned (3): <newest>", fixed under the title; hidden without pins
    private fun showPinnedBar() {
        val newest = pinnedMessages.firstOrNull()
        if (newest == null) {
            pinnedBar.visibility = View.GONE
            return
        }
        val text = snippet(newest)
        pinnedBar.text = if (pinnedMessages.size == 1) getString(R.string.pinned_row, text)
        else getString(R.string.pinned_row_many, text, pinnedMessages.size)
        pinnedBar.visibility = View.VISIBLE
    }

    // F2 > Pinned messages (or a tap on the bar): one pin goes straight to it, more give a list (newest first)
    private fun showPinned() {
        val pins = pinnedMessages
        if (pins.size == 1) {
            goToMessage(pins[0].id, keepId = null)
            return
        }
        MessageMenu.choose(this, getString(R.string.pinned_title), pins.map(::snippet)) { which ->
            goToMessage(pins[which].id, keepId = null)
        }
    }

    // Pinned or unpinned here or elsewhere: the messages' marks, then the row at the top
    private fun onLivePinned(event: JSONObject) {
        val ids = event.optJSONArray("ids") ?: return
        val pinned = event.optBoolean("pinned")
        for (i in 0 until ids.length()) {
            messages.find { it.id == ids.getLong(i) }?.let { if (it.pinned != pinned) replaceMessage(it.copy(pinned = pinned)) }
        }
        loadPinned()
    }

    // Message menu > Pin: in a private chat Telegram can pin for both of us or only for me
    private fun startPin(message: Message) {
        if (!isPrivateChat()) {
            pin(message, unpin = false, both = true)
            return
        }
        val choices = listOf(R.string.pin_both, R.string.pin_me)
        MessageMenu.choose(this, getString(R.string.action_pin), choices.map(::getString)) { which ->
            pin(message, unpin = false, both = which == 0)
        }
    }

    private fun pin(message: Message, unpin: Boolean, both: Boolean) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.pin(chatId, message.id, unpin, both) }
                messages.find { it.id == message.id }?.let { replaceMessage(it.copy(pinned = !unpin)) }
                loadPinned()
            } catch (e: IOException) {
                showStatus(getString(R.string.pin_failed))
                hideStatusLater(getString(R.string.pin_failed))
            }
        }
    }

    // Only this message's line, e.g. while its voice message plays
    private fun refreshRow(messageId: Long) {
        val index = messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        refs.forEachIndexed { position, ref ->
            if (ref.messageIndex == index) rows[position] = when {
                ref.media -> mediaLine(messages[index])
                style == ChatStyle.Style.INBOX -> inboxLine(messages[index], index)
                else -> formatMessage(messages[index], index)
            }
            if (index == readingIndex) showReader()
        }
        messageAdapter.notifyDataSetChanged()
    }

    // Keeps the saved copy current; saves a snapshot, since the list keeps changing
    private fun saveMessages() {
        val snapshot = messages.toList()
        lifecycleScope.launch(Dispatchers.IO) { cache.saveMessages(chatId, topicId, snapshot) }
    }

    // OK in the box: saves the edit, or sends a new message (maybe as a reply)
    private fun sendCurrentText() {
        val text = messageInput.text.toString().trim()
        if (text.isEmpty() || sending) return
        val editing = editing
        if (editing != null) {
            saveEdit(editing, text)
            return
        }

        sending = true
        showStatus(getString(R.string.sending))
        val replyToId = replyingTo?.id
        lifecycleScope.launch {
            try {
                val id = withContext(Dispatchers.IO) { api.sendMessage(chatId, topicId, text, replyToId) }
                messageInput.text.clear()
                telegramDraft = ""  // sending clears the draft on Telegram's side
                cancelCompose()
                status.visibility = View.GONE
                val sent = Message(id, text, out = true, date = MessageFormat.now(), replyToId = replyToId)
                addMessage(sent, follow = true)
            } catch (e: IOException) {
                // The text stays in the box, so OK again retries
                showStatus(getString(R.string.error_send))
            } finally {
                sending = false
            }
        }
    }

    private fun saveEdit(message: Message, text: String) {
        sending = true
        showStatus(getString(R.string.saving_edit))
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.editMessage(chatId, message.id, text) }
                cancelCompose()
                hideWriter(toList = true)  // an edit is a one-off; after a new message the box stays open
                status.visibility = View.GONE
                // The live "edited" event will confirm this; showing it now feels instant
                replaceMessage(message.copy(text = text, edited = true))
            } catch (e: IOException) {
                // Text stays in the box: fix it and OK again, or Back to give up
                showStatus(getString(R.string.error_edit))
            } finally {
                sending = false
            }
        }
    }

    // From the message menu: the next message sent from the box replies to this one
    private fun startReply(message: Message) {
        cancelCompose()
        replyingTo = message
        showComposeBar(getString(R.string.replying_to, snippet(message)))
    }

    // From the message menu: the box gets the message's text; OK saves the change
    private fun startEdit(message: Message) {
        cancelCompose()
        editing = message
        messageInput.setText(message.text)
        messageInput.setSelection(messageInput.text.length)  // cursor at the end
        showComposeBar(getString(R.string.editing, snippet(message)))
    }

    private fun showComposeBar(text: String) {
        composeBar.text = text
        composeBar.visibility = View.VISIBLE
        openWriter()
    }

    private fun cancelCompose() {
        if (editing != null) messageInput.text.clear()  // it held the old text, not a draft
        replyingTo = null
        editing = null
        composeBar.visibility = View.GONE
        cancelComposeOnBack.isEnabled = messageInput.visibility == View.VISIBLE
    }

    // The message box (since 2.0) is hidden until wanted, so the messages have the room: the list's
    // last row ("✎ Write a message…") opens it, as do a reply, an edit or a quick phrase. With the
    // Inbox style it takes the whole screen, like writing an SMS.
    private fun openWriter() {
        if (readingIndex >= 0) closeReader()
        if (style == ChatStyle.Style.INBOX) {
            messageList.visibility = View.GONE
            messageInput.layoutParams = (messageInput.layoutParams as LinearLayout.LayoutParams).apply { height = 0; weight = 1f }
            messageInput.gravity = Gravity.TOP or Gravity.START
        }
        messageInput.visibility = View.VISIBLE
        cancelComposeOnBack.isEnabled = true
        // On the next frame: a menu dialog may still be closing now and could take focus back
        messageInput.post {
            messageInput.requestFocus()
            messageInput.setSelection(messageInput.text.length)
        }
    }

    private fun joinHere() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.joinChat(chatId) }
            } catch (e: IOException) {
                showStatus(getString(R.string.join_failed))
                hideStatusLater(getString(R.string.join_failed))
                return@launch
            }
            notJoined = false
            refreshRows()
            showStatus(getString(R.string.joined))
            hideStatusLater(getString(R.string.joined))
        }
    }

    // ---- drafts (2.0) ----

    // Once per screen: Telegram's draft goes into the box, unless I already typed something here
    private suspend fun loadDraft() {
        if (draftAsked) return
        draftAsked = true
        val draft = try {
            withContext(Dispatchers.IO) { api.getDraft(chatId, topicId) }
        } catch (e: IOException) {
            return
        } ?: return
        telegramDraft = draft
        if (messageInput.text.isEmpty() && editing == null) {
            messageInput.setText(draft)
            refreshRows()
        }
    }

    // Leaving: what's in the box becomes the draft on all my devices (an empty box clears it). Not while
    // editing a message: the box holds that message then.
    private fun saveDraft() {
        if (editing != null || !draftAsked) return
        val text = messageInput.text.toString().trim()
        if (text == telegramDraft) return
        telegramDraft = text
        val api = api
        val chat = chatId
        val topic = topicId
        CoroutineScope(Dispatchers.IO).launch { runCatching { api.saveDraft(chat, topic, text) } }
    }

    // Changed on another device: taken while I'm not writing here
    private fun onLiveDraft(event: JSONObject) {
        val topic = if (event.isNull("topic_id")) null else event.optLong("topic_id")
        if (topic != topicId?.takeIf { it != Topic.GENERAL_ID }) return
        val text = event.optString("text")
        telegramDraft = text
        if (messageInput.visibility == View.VISIBLE || editing != null || messageInput.text.toString().trim() == text) return
        messageInput.setText(text)
        refreshRows()
    }

    // Closed again (not while replying or editing); toList: the highlight goes to the Write row
    private fun hideWriter(toList: Boolean) {
        if (messageInput.visibility != View.VISIBLE || replyingTo != null || editing != null) return
        messageInput.visibility = View.GONE
        cancelComposeOnBack.isEnabled = false
        messageList.visibility = View.VISIBLE  // after the Inbox style's full-screen writing
        refreshRows()  // the Write row shows the draft, if any
        if (toList) {
            messageList.requestFocus()
            messageList.setSelection(refs.lastIndex)
        }
    }

    // ---- the Inbox chat style (2.0) ----

    // A message's one line: "09:02 Leo yes, the answer…" (mine "› …"), cut to fit by the row. The time is
    // small, and only where the minute changes (the screen was a column of equal times); the reader has it
    private fun inboxLine(m: Message, index: Int): CharSequence {
        val p = Themes.current(this).palette(this)
        val time = formatDate(m.date)
        val before = messages.getOrNull(index - 1)
        val line = SpannableStringBuilder()
        if (before == null || formatDate(before.date) != time || MessageFormat.dayKey(before.date) != MessageFormat.dayKey(m.date)) {
            line.append(time)
            line.setSpan(ForegroundColorSpan(p.textSecondary), 0, line.length, 0)
            line.setSpan(RelativeSizeSpan(BUBBLE_TIME_SIZE), 0, line.length, 0)
            line.append(" ")
        }
        val call = m.call
        if (call != null) return line.append(MessageFormat.call(this, call, m.out))
        if (m.service != null && m.action != null) return line.append(serviceLine(m))  // it names who
        val sender = m.sender
        when {
            m.out -> line.append("› ")
            sender != null -> {
                val start = line.length
                line.append(MessageFormat.snippet(sender, SENDER_LENGTH)).append(" ")
                line.setSpan(StyleSpan(Typeface.BOLD), start, line.length, 0)
            }
        }
        if (m.replyToId != null) line.append("↪ ")
        val text = if (m.service != null) serviceLine(m) else m.text.replace('\n', ' ')
        if (hasMedia(m)) {
            val start = line.length
            line.append(mediaLine(m))
            line.setSpan(ForegroundColorSpan(p.media), start, line.length, 0)
            if (text.isNotEmpty()) line.append(": ")
        }
        line.append(text)
        if (m.read == true) line.append(" ").append(getString(R.string.read_mark))
        m.reactions.forEach { line.append(" ${it.emoji}${it.count}") }
        return line
    }

    // OK on a message: it fills the screen, whole, with who and when, its media's own action on OK,
    // Left/Right for the previous/next message, F1 Reply, F2 Options (the message menu), Back to the list
    private fun openReader(index: Int) {
        if (messages.getOrNull(index) == null) return
        readingIndex = index
        messageList.visibility = View.GONE
        reader.visibility = View.VISIBLE
        showReader()
        reader.requestFocus()
        closeReaderOnBack.isEnabled = true
        softKeys.setLeft(getString(R.string.soft_key_reply))
        softKeys.setRight(getString(R.string.soft_key_options))
    }

    private fun showReader() {
        val m = messages.getOrNull(readingIndex) ?: return closeReader()
        val who = when {
            m.out -> getString(R.string.you)
            m.sender != null -> m.sender
            else -> intent.getStringExtra(EXTRA_CHAT_NAME).orEmpty()
        }
        val p = Themes.current(this).palette(this)
        val text = SpannableStringBuilder()
        text.append(who)
        text.setSpan(StyleSpan(Typeface.BOLD), 0, text.length, 0)
        val meta = " · ${MessageFormat.dayLabel(this, m.date)} ${timeColumn(m)} · ${readingIndex + 1}/${messages.size}\n\n"
        text.append(meta)
        text.setSpan(ForegroundColorSpan(p.textSecondary), text.length - meta.length, text.length, 0)
        text.append(formatMessage(m, readingIndex))
        // What OK does here, when it does something
        openMediaLabel(m)?.let { label ->
            val start = text.length
            text.append("\n\n").append(getString(R.string.reader_ok, getString(label)))
            text.setSpan(ForegroundColorSpan(p.textSecondary), start, text.length, 0)
        }
        readerText.text = text
        reader.scrollTo(0, 0)
    }

    // The label of what openMedia does for this message, or null when it has no media action
    private fun openMediaLabel(m: Message): Int? = MAIN_ACTIONS.take(MEDIA_ACTIONS)
        .firstOrNull { label -> messageActions.any { it.label == label && it.isAvailable(m) } }

    private fun closeReader() {
        if (readingIndex < 0) return
        val index = readingIndex
        readingIndex = -1
        reader.visibility = View.GONE
        messageList.visibility = View.VISIBLE
        closeReaderOnBack.isEnabled = false
        messageList.requestFocus()
        positionOf(index).takeIf { it >= 0 }?.let(messageList::setSelection)
        updateReadKey()
        softKeys.setRight(getString(R.string.soft_key_menu))
    }

    // Keys while a message is open (Inbox style); true = taken
    private fun readerKey(event: KeyEvent): Boolean {
        val m = messages.getOrNull(readingIndex) ?: return false
        val up = event.action == KeyEvent.ACTION_UP
        when {
            event.isLeftSoftKey() -> if (up) startReply(m)
            event.isRightSoftKey() -> if (up) showMessageMenu(m)
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val next = readingIndex + if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                    if (next in messages.indices) {
                        readingIndex = next
                        showReader()
                    }
                }
            }
            event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER -> if (up) openMedia(m)
            else -> return false
        }
        return true
    }

    // "✎ Write a message…", or the start of a draft left in the hidden box
    private fun writeRowLabel(): String {
        if (notJoined) return getString(R.string.join_row)
        val draft = messageInput.text.toString().trim()
        return if (draft.isEmpty()) getString(R.string.write_row) else getString(R.string.write_row_draft, MessageFormat.snippet(draft, SNIPPET_LENGTH))
    }

    // From the message menu: pick a chat from the list, then forward there
    private fun startForward(message: Message) {
        lifecycleScope.launch {
            // Fresh list if the server answers, otherwise the saved one
            val targets = withContext(Dispatchers.IO) {
                try {
                    api.getChats()
                } catch (e: IOException) {
                    cache.loadChats()
                }
            }.orEmpty()
            if (targets.isEmpty()) {
                showStatus(getString(R.string.error_no_server))
                return@launch
            }
            MessageMenu.choose(this@ChatActivity, getString(R.string.forward_title), targets.map { it.name }) {
                forward(message, targets[it])
            }
        }
    }

    // Into a topic group, Telegram puts it in General
    private fun forward(message: Message, target: Chat) {
        showStatus(getString(R.string.forwarding))
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.forwardMessage(chatId, message.id, target.id) }
                val done = getString(R.string.forwarded_to, target.name)
                showStatus(done)
                hideStatusLater(done)
            } catch (e: IOException) {
                showStatus(getString(R.string.error_forward))
            }
        }
    }

    // From the message menu: ask the server which deletes Telegram allows, then offer
    // only those. Nothing is deleted until one is picked; Back cancels.
    private fun startDelete(message: Message) {
        showStatus(getString(R.string.checking_delete))
        lifecycleScope.launch {
            val options = try {
                withContext(Dispatchers.IO) { api.getDeleteOptions(chatId, message.id) }
            } catch (e: IOException) {
                showStatus(getString(R.string.error_delete))
                return@launch
            }
            status.visibility = View.GONE
            val choices = buildList {
                if (options.forMe) add(R.string.delete_for_me to false)
                if (options.forEveryone) add(R.string.delete_for_everyone to true)
            }
            if (choices.isEmpty()) {
                showStatus(getString(R.string.cant_delete))
                return@launch
            }
            MessageMenu.choose(this@ChatActivity, getString(R.string.delete_title), choices.map { getString(it.first) }) {
                delete(message, forEveryone = choices[it].second)
            }
        }
    }

    private fun delete(message: Message, forEveryone: Boolean) {
        showStatus(getString(R.string.deleting))
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { api.deleteMessage(chatId, message.id, forEveryone) }
                removeMessages(setOf(message.id))
                val done = getString(R.string.deleted)
                showStatus(done)
                hideStatusLater(done)
            } catch (e: IOException) {
                showStatus(getString(R.string.error_delete))
            }
        }
    }

    // "14:05 You: hi" / "14:05 Anna: hi" (others in groups, name in bold) / "14:05 hi" (private).
    // A reply gets a first line quoting the start of the original, if it is loaded.
    // Edited messages get "(edited)" after the time. Calls get their own colored line.
    // A message row (tidy list, 2.0): the sender's name in bold on its own line where a run starts (others,
    // in groups; my messages are indented instead, see rowInfo), a reply's quote, the text, the media line
    // when it is part of this row, then the reactions. The time is in its own column (timeColumn).
    // index: the message's place in messages (for the run).
    private fun formatMessage(message: Message, index: Int): CharSequence {
        val call = message.call
        if (call != null) return withInlineTime(SpannableStringBuilder(formatCall(message, call)), message)
        val text = when {
            message.service != null -> serviceLine(message)
            hasMedia(message) -> message.text
            else -> message.text.ifEmpty { getString(R.string.media) }
        }
        val body = SpannableStringBuilder()
        val sender = message.sender
        if (!message.out && sender != null && message.service == null && startsRun(index)) {
            body.append(MessageFormat.snippet(sender, SENDER_LENGTH))
            body.setSpan(StyleSpan(Typeface.BOLD), 0, body.length, 0)
            body.append("\n")
        }
        val replyToId = message.replyToId
        if (replyToId != null) {
            val quoted = messages.find { it.id == replyToId }?.let(::snippet) ?: "…"
            val start = body.length
            body.append("↪ $quoted\n")
            body.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), start, body.length, 0)
        }
        val line = SpannableStringBuilder(text)
        if (message.service != null) {  // a service line names who did it, and looks like the call lines
            line.setSpan(StyleSpan(Typeface.ITALIC), 0, line.length, 0)
            line.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), 0, line.length, 0)
        } else {
            addCustomEmoji(line, message)
            addLinks(line, message)
        }
        body.append(line)
        // The media line in this row (stickers and GIFs beside their picture, media without a caption)
        if (mediaInRow(message)) {
            if (text.isNotEmpty()) body.append("\n")
            val start = body.length
            body.append(mediaLine(message))
            body.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).media), start, body.length, 0)
        }
        // Bubbles: the time inside the box, on its own line at the right
        if (inBubble(message)) {
            val start = body.length
            body.append("\n").append(timeColumn(message))
            body.setSpan(AlignmentSpan.Standard(Layout.Alignment.ALIGN_OPPOSITE), start + 1, body.length, 0)
            body.setSpan(RelativeSizeSpan(BUBBLE_TIME_SIZE), start + 1, body.length, 0)
            body.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), start + 1, body.length, 0)
        }
        return withReactions(withInlineTime(body, message), message.reactions)
    }

    // Tidy list: the time ("14:05 ✓✓", edited, 📌) small and gray at the end of the text's last line, so the
    // text keeps the whole width (a column on the right took a fifth of the screen). Bubbles have it
    // inside the box, Inbox in the reader.
    private fun withInlineTime(body: SpannableStringBuilder, message: Message): SpannableStringBuilder {
        if (inBubble(message) || style == ChatStyle.Style.INBOX) return body
        body.append("  ")
        val start = body.length
        body.append(timeColumn(message).replace(' ', ' '))  // kept together when it wraps
        body.setSpan(RelativeSizeSpan(BUBBLE_TIME_SIZE), start, body.length, 0)
        body.setSpan(ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), start, body.length, 0)
        return body
    }

    // The media row under a message that has media: "🖼 Photo", "🎬 Video 0:45 · 12 MB", "🎤 Voice message
    // 0:12" (counting along while it plays), "📄 File: name · size", "🏷 Sticker 😂"
    private fun mediaLine(message: Message): String =
        voiceLine(message)
            ?: message.image?.let { MessageFormat.photo(this, "") }
            ?: message.video?.let { MessageFormat.video(this, it, "") }
            ?: message.round?.let { MessageFormat.round(this, it) }
            ?: message.file?.let { MessageFormat.file(this, it, "") }
            ?: message.sticker?.let(::stickerLine)
            ?: message.gif?.let { MessageFormat.gif(this) }
            ?: message.poll?.let { MessageFormat.poll(this, it, it.question) }
            ?: message.contact?.let { MessageFormat.contact(this, it.name, it.phone) }
            ?: message.location?.let { MessageFormat.location(this, it.title, it) }
            ?: ""

    // "🏷 Sticker 😂", and in data saver mode (no picture) my description: "🏷 Sticker 😂: cat laughing"
    private fun stickerLine(sticker: StickerInfo): String {
        val line = MessageFormat.sticker(this, sticker.emoji)
        if (StickerSetting.showsPictures(this)) return line
        val description = StickerDescriptions.get(this, sticker.id) ?: return line
        return "$line: $description"
    }

    // Custom emoji: their pictures laid over the plain emoji the text holds at their places.
    // The message's text is at the end of the line (after time and sender, or a label like
    // "🖼 Photo: "). Pictures not loaded yet (or data saver) leave the plain emoji.
    private fun addCustomEmoji(line: SpannableStringBuilder, message: Message) {
        if (message.customEmoji.isEmpty() || message.text.isEmpty() || !StickerSetting.showsPictures(this)) return
        if (!line.endsWith(message.text)) return
        val base = line.length - message.text.length
        for (emoji in message.customEmoji) {
            val start = base + emoji.offset
            val end = start + emoji.length
            if (emoji.offset < 0 || end > line.length) continue
            val picture = customEmoji.drawable(emoji.id, null, null) ?: continue
            line.setSpan(emojiSpan(picture), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    // Links underlined in the accent color (opened from the message menu, no touch needed)
    private fun addLinks(line: SpannableStringBuilder, message: Message) {
        if (message.links.isEmpty() || message.text.isEmpty() || !line.endsWith(message.text)) return
        val base = line.length - message.text.length
        val accent = Themes.current(this).palette(this).accent
        for (link in message.links) {
            val start = base + link.offset
            val end = start + link.length
            if (link.offset < 0 || end > line.length) continue
            line.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            line.setSpan(ForegroundColorSpan(accent), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun emojiSpan(picture: Drawable): ImageSpan {
        val px = (StickerLoader.EMOJI_SIZE_DP * resources.displayMetrics.density).toInt()
        picture.setBounds(0, 0, px, px)
        return ImageSpan(picture, ImageSpan.ALIGN_BOTTOM)
    }

    // A smaller line under the message: "👍 3  ❤ 1", my own reactions in bold. Custom emoji
    // reactions show their pictures; without pictures (data saver) equal emoji are added up.
    private fun withReactions(body: SpannableStringBuilder, reactions: List<Reaction>): CharSequence {
        if (reactions.isEmpty()) return body
        val pictures = StickerSetting.showsPictures(this)
        val shown = if (pictures) reactions else reactions.groupBy { it.emoji }.map { (emoji, same) ->
            Reaction(emoji, same.sumOf { it.count }, same.any { it.mine })
        }
        body.append("\n")
        val start = body.length
        shown.forEachIndexed { i, reaction ->
            if (i > 0) body.append("  ")
            val itemStart = body.length
            body.append("${reaction.emoji} ${reaction.count}")
            val customId = reaction.customId
            if (pictures && customId != null) {
                customEmoji.drawable(customId, null, null)?.let {
                    body.setSpan(emojiSpan(it), itemStart, itemStart + reaction.emoji.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if (reaction.mine) body.setSpan(StyleSpan(Typeface.BOLD), itemStart, body.length, 0)
        }
        body.setSpan(RelativeSizeSpan(REACTIONS_SIZE), start, body.length, 0)
        return body
    }

    // "14:05 ☎ Missed call" in italics: the theme's accent when someone's call went unanswered,
    // else its quieter text color
    private fun formatCall(message: Message, call: CallInfo): CharSequence {
        val line = SpannableString(MessageFormat.call(this, call, message.out))
        val p = Themes.current(this).palette(this)
        val color = if (MessageFormat.isUnanswered(call, message.out)) p.accent else p.textSecondary
        line.setSpan(ForegroundColorSpan(color), 0, line.length, 0)
        line.setSpan(StyleSpan(Typeface.ITALIC), 0, line.length, 0)
        return line
    }

    // "🎤 Voice message 0:12", counting along while it plays; null for other messages
    private fun voiceLine(message: Message): String? {
        val info = message.voice ?: return null
        return when {
            voice.isLoading(message.id) -> getString(R.string.voice_loading)
            voice.currentId == message.id -> MessageFormat.voicePlaying(info, voice.position)
            else -> MessageFormat.voice(this, info)
        }
    }

    // The start of a message on one line, for quotes, the reply bar and menu titles
    private fun snippet(message: Message): String {
        val call = message.call
        val text = if (call != null) MessageFormat.call(this, call, message.out)
        else message.voice?.let { MessageFormat.voice(this, it) }
            ?: message.image?.let { MessageFormat.photo(this, message.text) }
            ?: message.video?.let { MessageFormat.video(this, it, message.text) }
            ?: message.round?.let { MessageFormat.round(this, it) }
            ?: message.file?.let { MessageFormat.file(this, it, message.text) }
            ?: message.sticker?.let(::stickerLine)
            ?: message.gif?.let { MessageFormat.gif(this) }
            ?: message.poll?.let { MessageFormat.poll(this, it, it.question) }
            ?: message.contact?.let { MessageFormat.contact(this, it.name, it.phone) }
            ?: message.location?.let { MessageFormat.location(this, it.title, it) }
            ?: if (message.service != null) serviceLine(message) else null
            ?: message.text.ifEmpty { getString(R.string.media) }
        return MessageFormat.snippet(text, SNIPPET_LENGTH)
    }

    // Only the time: the day separators say the day
    private fun formatDate(date: String) = MessageFormat.clock(date)

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"
        private const val EXTRA_TOPIC_ID = "topic_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_CHAT_NAME = "chat_name"  // without the topic
        private const val EXTRA_UNREAD = "unread"
        private const val SNIPPET_LENGTH = 30
        private const val SENDER_LENGTH = 16
        private const val REACTIONS_SIZE = 0.85f
        private const val REDRAW_DELAY_MS = 300L
        private const val PAGE_SIZE = 20
        private const val RUN_GAP_MS = 10 * 60 * 1000L  // a longer pause starts a new run (the name again)
        private const val BUBBLE_TIME_SIZE = 0.8f
        private const val MEDIA_ACTIONS = 13  // the first MAIN_ACTIONS are the media's own actions
        // The message menu's short list, in this order (when they apply); the rest is under "More…"
        private val MAIN_ACTIONS = listOf(
            R.string.action_view_photo, R.string.action_play_video, R.string.action_play_round, R.string.action_play,
            R.string.action_stop, R.string.action_open_file, R.string.action_call_back, R.string.action_view_sticker, R.string.action_play_gif,
            R.string.action_open_poll, R.string.action_open_contact, R.string.action_open_map, R.string.action_open_link, R.string.action_reply, R.string.action_edit, R.string.action_forward,
        )
        private const val OLDER_ROW = -1  // "Load older messages…"
        private const val DAY_ROW = -2  // a day separator
        private const val WRITE_ROW = -3  // "✎ Write a message…"
        private const val MAX_SEARCH_PAGES = 10  // "Go to original" looks at most this far back
        private const val TYPING_SHOWN_MS = 5000L  // after the last key press, I still count as typing
        private const val REPEAT_ACTION_MS = 4500L  // Telegram forgets an action after about 6 s
        private const val SEARCH_STEP = 100  // a found message: up to 1000 messages back
        private const val EXTRA_GO_TO = "go_to"
        private const val EXTRA_PUBLIC = "public"

        // topic = null for an ordinary chat; otherwise one topic of a forum group
        // goTo: a message to highlight (found by search)
        fun start(context: Context, chat: Chat, topic: Topic? = null, goTo: Long? = null) =
            context.startActivity(intent(context, chat, topic).apply { goTo?.let { putExtra(EXTRA_GO_TO, it) } })

        // Also for notifications (they open a chat from outside the app)
        fun intent(context: Context, chat: Chat, topic: Topic? = null): Intent {
            val intent = Intent(context, ChatActivity::class.java)
            intent.putExtra(EXTRA_CHAT_ID, chat.id)
            intent.putExtra(EXTRA_CHAT_NAME, chat.name)
            if (chat.public) intent.putExtra(EXTRA_PUBLIC, true)
            if (topic == null) {
                intent.putExtra(EXTRA_TITLE, chat.name)
                intent.putExtra(EXTRA_UNREAD, chat.unread)
            } else {
                intent.putExtra(EXTRA_TOPIC_ID, topic.id)
                intent.putExtra(EXTRA_TITLE, "${chat.name} › ${topic.title}")
                intent.putExtra(EXTRA_UNREAD, topic.unread)
            }
            return intent
        }
    }
}
