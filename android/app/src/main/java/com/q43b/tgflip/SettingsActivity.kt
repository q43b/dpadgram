package com.q43b.tgflip

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

// The settings screen: the setting groups (since 2.0: Account and connection, Look, Chats, Stickers,
// Storage, This phone), numbered, each with a line saying what is set in it; OK or its number key opens
// the group's own screen (SettingsGroupActivity).
// Opened with Right from the chat list, like swiping open the official app's side menu;
// Left or Back closes it. New settings go into their group in SettingsGroupActivity.
class SettingsActivity : AppCompatActivity() {
    private lateinit var adapter: ArrayAdapter<CharSequence>
    private lateinit var version: TextView
    private lateinit var softKeys: SoftKeyBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val list = findViewById<WrapListView>(R.id.settings_list)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows().toMutableList())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> open(position) }
        list.requestFocus()

        // versionName and the era's name from build.gradle.kts (dev builds add "-dev")
        version = findViewById(R.id.app_version)
        version.text = getString(R.string.app_version, BuildConfig.VERSION_NAME, BuildConfig.CODENAME)
        // While the line has focus, F2's label offers this version's release notes
        softKeys = SoftKeyBar(this)
        softKeys.onRightTap(::openReleaseNotes)
        version.setOnFocusChangeListener { _, hasFocus ->
            softKeys.setRight(if (hasFocus) getString(R.string.soft_key_release_notes) else null)
        }
        // The version line counts as the list's last row: Up on the first row goes to it,
        // Down from it goes back to the first row (Down on the last row reaches it anyway).
        // OK on it opens "Under the hood", the developer mode (UnderTheHoodActivity).
        list.wrapsDown = false
        list.onUpFromTop = { version.requestFocus() }
        version.setOnKeyListener { _, keyCode, event ->
            val fresh = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> if (fresh) {
                    list.requestFocus()
                    list.setSelection(0)
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (fresh) UnderTheHoodActivity.start(this)
                else -> return@setOnKeyListener false
            }
            true
        }

        setUpTabBar(Tab.SETTINGS) { finish() }
    }

    // Left closes, mirroring Right that opened it. F2 on the version line: release notes.
    // The dots for unread admin messages (AdminMessages): on the tab and on the version line,
    // which leads on to Under the hood
    override fun onResume() {
        super.onResume()
        adapter.clear()
        adapter.addAll(rows())  // the summaries follow changes made in the groups
        showSettingsDot()
        version.text = AdminMessages.withDot(this,
            getString(R.string.app_version, BuildConfig.VERSION_NAME, BuildConfig.CODENAME))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 1-6 open a group at once
        val number = event.keyCode - KeyEvent.KEYCODE_1
        if (event.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 && number in SettingsGroupActivity.Group.entries.indices) {
            if (event.action == KeyEvent.ACTION_UP) open(number)
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        if (event.isRightSoftKey() && version.hasFocus()) {
            if (event.action == KeyEvent.ACTION_UP) openReleaseNotes()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // This version's page on GitHub, in the phone's browser (dev builds: the version they
    // were made from, without "-dev")
    private fun openReleaseNotes() {
        val tag = "v" + BuildConfig.VERSION_NAME.removeSuffix("-dev")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL + tag)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show()
        }
    }

    // The groups, in the order of SettingsGroupActivity.Group: "1 👤 Account and connection" and, smaller
    // under it, what is set there now
    private fun rows(): List<CharSequence> = SettingsGroupActivity.Group.entries.mapIndexed { i, group ->
        val row = android.text.SpannableStringBuilder("${i + 1} ${group.icon} ${getString(group.title)}\n")
        val start = row.length
        row.append(summary(group))
        row.setSpan(android.text.style.RelativeSizeSpan(0.8f), start, row.length, 0)
        row.setSpan(android.text.style.ForegroundColorSpan(Themes.current(this).palette(this).textSecondary), start, row.length, 0)
        row
    }

    private fun summary(group: SettingsGroupActivity.Group): String = when (group) {
        SettingsGroupActivity.Group.ACCOUNT -> {
            val profile = Profiles.current(this)
            val how = if (profile.direct) getString(R.string.conn_direct) else getString(ServerSettings(this).getMode().label)
            "${profile.name} · $how"
        }
        SettingsGroupActivity.Group.LOOK ->
            "${Themes.current(this).name} · ${getString(ChatStyle.load(this).label)} · ${Themes.uiSize(this)}%"
        SettingsGroupActivity.Group.CHATS -> getString(R.string.setting_quick_phrases, QuickPhrases(this).load().size)
        SettingsGroupActivity.Group.STICKERS -> getString(StickerSetting.mode(this).label) +
            if (StickerPrefetch.mode(this) != StickerPrefetch.Mode.OFF) " · " + getString(R.string.summary_ready_in_advance) else ""
        SettingsGroupActivity.Group.STORAGE -> getString(R.string.summary_storage,
            CacheMenu.daysLabel(this, MediaCache.keepDays(this)), CacheMenu.mbLabel(this, MediaCache.maxMb(this)))
        SettingsGroupActivity.Group.PHONE -> getString(R.string.setting_feature_phone,
            getString(if (SoftKeySetting.isOn(this)) R.string.on else R.string.off))
    }

    private fun open(position: Int) =
        SettingsGroupActivity.start(this, SettingsGroupActivity.Group.entries[position])

    companion object {
        private const val RELEASES_URL = "https://github.com/q43b/telegram-flip-client/releases/tag/"

        fun start(activity: Activity) {
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
            // Slide in from the left edge, like the official app's side menu
            @Suppress("DEPRECATION")  // the replacement needs API 34; the phone has 29
            activity.overridePendingTransition(android.R.anim.slide_in_left, 0)
        }
    }
}
