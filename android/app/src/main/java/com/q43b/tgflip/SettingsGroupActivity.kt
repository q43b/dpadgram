package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

// One row of a settings group: what it shows, and what OK on it does
class SettingRow(val label: String, val open: () -> Unit)

// One group of Settings on its own screen (Accounts, Look, Chats, Stickers, Storage, This phone), and
// the current Server account's own screen (startAccount).
// Rows are rebuilt after every change (refresh) and when the screen is shown again.
// Choosing between several values (a mode, a theme, a limit) still opens a short list.
// Left or Back goes back to Settings. New settings: add a row to their group's rows.
class SettingsGroupActivity : AppCompatActivity() {
    // row = its line in Settings, title = its screen's title
    // Since 2.0 (docs/menus-v2-mockups.html) one group per task, in this order (Settings numbers them 1-6)
    enum class Group(val icon: String, @StringRes val title: Int) {
        ACCOUNT("👤", R.string.group_account_title),
        LOOK("🎨", R.string.group_look_title),
        CHATS("💬", R.string.group_chats_title),
        STICKERS("🏷", R.string.group_stickers_title),
        STORAGE("💾", R.string.group_storage_title),
        PHONE("📱", R.string.group_phone_title),
    }

    private lateinit var group: Group
    private lateinit var settings: ServerSettings
    private lateinit var adapter: ArrayAdapter<String>
    private var rows = emptyList<SettingRow>()
    private var cacheBytes = 0L  // the media cache's size, for "Clear media cache (size)"
    private var stickerBytes = 0L  // the sticker cache's, while it is separate
    private var serverThemes = false  // Appearance: the server's modules provide themes
    private var accountScreen = false  // the current Server account's own screen (OK on it in Accounts)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings_group)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        group = Group.entries[intent.getIntExtra(EXTRA_GROUP, 0)]
        accountScreen = intent.getBooleanExtra(EXTRA_ACCOUNT, false)
        settings = ServerSettings(this)
        findViewById<TextView>(R.id.group_title).text =
            if (accountScreen) Profiles.current(this).name else getString(group.title)
        val list = findViewById<ListView>(R.id.group_list)
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> rows.getOrNull(position)?.open?.invoke() }
        list.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // Left goes back, like in Settings
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun refresh() {
        showRows()
        if (group == Group.LOOK) {
            // "Get themes from the server" only where it can work; quietly nothing otherwise
            lifecycleScope.launch {
                serverThemes = try {
                    withContext(Dispatchers.IO) { ApiClient(settings.getAddress(), settings.getToken().orEmpty()).getServerInfo() }
                        ?.capabilities?.containsKey(ThemeMenu.CAPABILITY) == true
                } catch (e: IOException) {
                    false
                }
                showRows()
            }
        }
        if (group == Group.STORAGE) {
            lifecycleScope.launch {
                cacheBytes = withContext(Dispatchers.IO) { MediaCache.sizeBytes(this@SettingsGroupActivity) }
                stickerBytes = withContext(Dispatchers.IO) { MediaCache.stickerBytes(this@SettingsGroupActivity) }
                showRows()
            }
        }
    }

    private fun showRows() {
        rows = when (group) {
            Group.ACCOUNT -> if (accountScreen) serverAccountRows() else AccountMenu.rows(this, ::refresh)
            Group.LOOK -> appearanceRows()
            Group.CHATS -> qolRows()
            Group.STICKERS -> stickerRows()
            Group.STORAGE -> CacheMenu.rows(this, cacheBytes, stickerBytes, ::refresh)
            Group.PHONE -> advancedRows()
        }
        adapter.clear()
        adapter.addAll(rows.map { it.label })
    }

    // A Server account's own screen: its name, its server (address and token, for the way the phone
    // reaches it now), that way (home Wi-Fi, a VPN, the internet; each remembers its own address), and
    // removing it. The chat list reconnects with new server values when shown again.
    private fun serverAccountRows(): List<SettingRow> {
        val mode = settings.getMode()
        val server = settings.getAddress(mode)?.toHttpUrlOrNull()?.let { "${it.host}:${it.port}" }
        val token = getString(if (settings.getToken().isNullOrEmpty()) R.string.account_token_missing else R.string.account_token_set)
        return listOfNotNull(
            SettingRow(getString(R.string.account_name_row, Profiles.current(this).name)) {
                AccountMenu.rename(this) {
                    findViewById<TextView>(R.id.group_title).text = Profiles.current(this).name
                    saved()
                }
            },
            SettingRow(getString(R.string.account_server_row, server ?: getString(R.string.not_set), token)) {
                ServerSettingsDialog.show(this, settings, mode, cancelable = true) { saved() }
            },
            SettingRow(getString(R.string.account_reach_row, getString(mode.label))) {
                val modes = ConnectionMode.entries
                MessageMenu.choose(this, getString(R.string.account_reach_title), modes.map { getString(it.label) }) {
                    val chosen = modes[it]
                    settings.saveMode(chosen)
                    saved()
                    // A way without an address cannot connect yet: ask for it now (Cancel keeps it unset)
                    if (settings.getAddress(chosen) == null) {
                        ServerSettingsDialog.show(this, settings, chosen, cancelable = true) { saved() }
                    }
                }
            },
            if (AccountMenu.canRemove(this)) SettingRow(getString(R.string.account_remove)) { AccountMenu.confirmRemove(this) } else null,
        )
    }

    // The theme (docs/themes-plan.md), light or dark, the UI size, and the server's themes
    private fun appearanceRows(): List<SettingRow> {
        val lightDark = getString(ThemeSetting.label(ThemeSetting.load(this)))
        val theme = Themes.current(this)
        // After a theme change the app starts over and comes back here
        val back = listOf(Intent(this, SettingsActivity::class.java), intentFor(this, Group.LOOK))
        val fromServer = SettingRow(getString(R.string.theme_server_row)) { ThemeMenu.fromServer(this, back) }
        return listOf(
            SettingRow(getString(R.string.setting_look, theme.name)) { ThemeMenu.pick(this, back) },
            // The chosen theme's colors, changed by the owner (ThemeColors); "changed" while any is
            SettingRow(getString(if (ThemeColors.hasEdits(this, theme.id)) R.string.setting_colors_changed
                else R.string.setting_colors, theme.name)) { ThemeColorsActivity.open(this) },
            SettingRow(getString(R.string.setting_theme, lightDark)) {
                MessageMenu.choose(this, getString(R.string.group_look_title),
                    ThemeSetting.choices.map { getString(it.second) }) { which ->
                    // Android redraws this screen in the new theme, which also refreshes the rows
                    ThemeSetting.save(this, ThemeSetting.choices[which].first)
                }
            },
            // How a chat's messages are drawn; a chat reads it when it opens
            SettingRow(getString(R.string.setting_chat_style, getString(ChatStyle.load(this).label))) {
                val styles = ChatStyle.Style.entries
                MessageMenu.choose(this, getString(R.string.chat_style_title), styles.map { getString(it.label) }) { which ->
                    ChatStyle.save(this, styles[which])
                    saved()
                }
            },
            // Every size in the theme times this: smaller fits more on the screen
            SettingRow(getString(R.string.setting_ui_size, Themes.uiSize(this))) {
                val labels = Themes.UI_SIZES.map { getString(R.string.ui_size_choice, it) } + getString(R.string.cache_custom)
                MessageMenu.choose(this, getString(R.string.ui_size_title), labels) { which ->
                    if (which < Themes.UI_SIZES.size) {
                        setUiSize(Themes.UI_SIZES[which])
                    } else {
                        askUiSize()
                    }
                }
            },
        ) + listOfNotNull(fromServer.takeIf { serverThemes }) + listOf(
            // Moe mode (docs/moe-mode-plan.md): a picture from the pool behind every screen, with any theme.
            // On with nothing to show (an empty pool, or every picture hidden) opens the pool.
            SettingRow(getString(R.string.setting_moe_mode, onOff(MoeMode.isOn(this)))) {
                val on = !MoeMode.isOn(this)
                MoeMode.save(this, on)
                Themer.apply(this)
                refresh()
                if (on && MoePool.shownCount(this) == 0) startActivity(Intent(this, MoePicturesActivity::class.java))
            },
            SettingRow(getString(R.string.setting_moe_pictures, MoePool.count(this))) {
                startActivity(Intent(this, MoePicturesActivity::class.java))
            },
        )
    }

    // Custom UI size: a whole percent within Themes.UI_SIZE_RANGE; anything else changes nothing
    private fun askUiSize() {
        val range = Themes.UI_SIZE_RANGE
        MessageMenu.askText(this, getString(R.string.ui_size_custom, range.first, range.last),
            Themes.uiSize(this).toString(), InputType.TYPE_CLASS_NUMBER) { text ->
            val percent = text.toIntOrNull()
            if (percent != null && percent in range) {
                setUiSize(percent)
            } else {
                Toast.makeText(this, getString(R.string.ui_size_invalid, range.first, range.last), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setUiSize(percent: Int) {
        Themes.saveUiSize(this, percent)
        Themer.apply(this)
        refresh()
    }

    // How stickers show, and from which packs they may download (docs/stickers-plan.md).
    // Animated is chosen only where it can work: Android 9+, and a server whose modules provide
    // animated_stickers (asked when chosen), or for a Direct mode account the phone's own converter. "Only chosen packs" isn't built yet: it says so.
    private fun stickerRows(): List<SettingRow> {
        val mode = StickerSetting.mode(this)
        // Only with Animated: which stickers of an open pack play
        val pickerAll = if (mode == StickerSetting.Mode.ANIMATED) listOf(
            SettingRow(getString(R.string.setting_picker_all,
                getString(if (StickerSetting.pickerAll(this)) R.string.picker_all_on else R.string.picker_all_off))) {
                StickerSetting.savePickerAll(this, !StickerSetting.pickerAll(this))
                saved()
            },
        ) else emptyList()
        // Getting packs ready in the background (StickerPrefetch), with its progress while the app runs
        val prefetch = StickerPrefetch.mode(this)
        val progress = when (StickerPrefetch.state) {
            StickerPrefetch.State.RUNNING -> getString(R.string.prefetch_progress, StickerPrefetch.ready, StickerPrefetch.total)
            StickerPrefetch.State.DONE -> getString(R.string.prefetch_done, StickerPrefetch.total)
            StickerPrefetch.State.FULL -> getString(R.string.prefetch_full, StickerPrefetch.ready, StickerPrefetch.total)
            StickerPrefetch.State.FAILED -> getString(R.string.prefetch_failed)
            StickerPrefetch.State.IDLE -> ""
        }.takeIf { prefetch != StickerPrefetch.Mode.OFF && mode != StickerSetting.Mode.DATA_SAVER }.orEmpty()
        val prefetchRows = if (mode == StickerSetting.Mode.DATA_SAVER) emptyList() else listOfNotNull(
            SettingRow(getString(R.string.setting_prefetch, getString(prefetch.label)) + progress) {
                val modes = StickerPrefetch.Mode.entries
                MessageMenu.choose(this, getString(R.string.prefetch_title), modes.map { getString(it.label) }) { which ->
                    StickerPrefetch.saveMode(this, modes[which])
                    saved()
                    if (modes[which] == StickerPrefetch.Mode.CHOSEN && StickerPrefetch.chosen(this).isEmpty()) choosePrefetchPacks()
                }
            },
            if (prefetch == StickerPrefetch.Mode.CHOSEN) SettingRow(getString(R.string.setting_prefetch_packs,
                StickerPrefetch.chosen(this).size)) { choosePrefetchPacks() } else null,
        )
        return listOf(
            SettingRow(getString(R.string.setting_stickers, getString(mode.label))) {
                val modes = StickerSetting.Mode.entries
                MessageMenu.choose(this, getString(R.string.stickers_title), modes.map { getString(it.label) }) { which ->
                    if (modes[which] == StickerSetting.Mode.ANIMATED) {
                        chooseAnimated()
                    } else {
                        StickerSetting.saveMode(this, modes[which])
                        saved()
                    }
                }
            },
        ) + pickerAll + prefetchRows
    }

    // A checklist of my installed packs (Recent and Favorites are always got ready)
    private fun choosePrefetchPacks() {
        val api = Backends.create(this)
        lifecycleScope.launch {
            val packs = try {
                withContext(Dispatchers.IO) { api.getStickerPacks() }
            } catch (e: IOException) {
                Toast.makeText(this@SettingsGroupActivity, R.string.prefetch_no_packs, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (packs.isEmpty()) {
                Toast.makeText(this@SettingsGroupActivity, R.string.prefetch_none_installed, Toast.LENGTH_LONG).show()
                return@launch
            }
            val ticked = StickerPrefetch.chosen(this@SettingsGroupActivity)
            val checked = BooleanArray(packs.size) { packs[it].id in ticked }
            AlertDialog.Builder(this@SettingsGroupActivity)
                .setTitle(R.string.prefetch_packs_title)
                .setMultiChoiceItems(packs.map { "${it.title} (${it.count})" }.toTypedArray(), checked) { _, which, on ->
                    checked[which] = on
                }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    StickerPrefetch.saveChosen(this@SettingsGroupActivity, packs.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet())
                    saved()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show().also { Themer.apply(it) }.listView.wrapAround(wrapsDown = false)
        }
    }

    // How chats behave: notifications (Direct accounts), what others see of me (Quiet reading), and
    // quick phrases for slow keypad typing
    private fun qolRows() = listOfNotNull(
        if (BackgroundConnection.available) SettingRow(getString(R.string.setting_notifications, onOff(BackgroundConnection.isOn(this)))) {
            if (BackgroundConnection.isOn(this)) {
                BackgroundConnection.save(this, false)
                refresh()
            } else askNotifications()
        } else null,
        // Quiet reading (2.0, QuietReading.kt; personal dev builds only): says what it does when switched on
        if (QuietReading.available) SettingRow(getString(R.string.setting_quiet_reading, onOff(QuietReading.isOn(this)))) {
            val on = !QuietReading.isOn(this)
            QuietReading.save(this, on)
            Toast.makeText(this, if (on) R.string.quiet_reading_on else R.string.quiet_reading_off, Toast.LENGTH_LONG).show()
            refresh()
        } else null,
        SettingRow(getString(R.string.setting_quick_phrases, QuickPhrases(this).load().size)) {
            QuickPhrasesEditor.show(this, ::refresh)
        },
    )

    // Without it, Android's battery saving (Doze) holds back the connection's wake-ups and network on
    // many phones. Android shows its own question; once allowed, never asked again.
    private fun askBatteryExemption() {
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(android.net.Uri.parse("package:$packageName")))
        }
    }

    // Turning notifications on: say what it costs first, then ask Android 13+ for the permission
    private fun askNotifications() {
        AlertDialog.Builder(this)
            .setMessage(R.string.notifications_ask)
            .setPositiveButton(R.string.notifications_turn_on) { _, _ ->
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                askBatteryExemption()
                BackgroundConnection.save(this, true)
                if (!Profiles.current(this).direct) Toast.makeText(this, R.string.notifications_direct_only, Toast.LENGTH_LONG).show()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show().also { Themer.apply(it) }
    }

    // Settings for this phone's limits: the voice format for older Android, and whether the
    // phone shows soft key labels itself. OK switches a row on and off.
    private fun advancedRows() = listOfNotNull(
        // Only where it matters: Android 10+ plays Telegram's voice messages as they are
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) SettingRow(getString(R.string.setting_voice_compatible, onOff(VoiceFormat.isCompatible(this)))) {
            VoiceFormat.saveCompatible(this, !VoiceFormat.isCompatible(this))
            val note = if (VoiceFormat.isCompatible(this)) R.string.voice_compatible_on else R.string.saved
            Toast.makeText(this, note, Toast.LENGTH_LONG).show()
            refresh()
        } else null,
        // Open screens pick it up when shown again
        SettingRow(getString(R.string.setting_feature_phone, onOff(SoftKeySetting.isOn(this)))) {
            SoftKeySetting.save(this, !SoftKeySetting.isOn(this))
            saved()
        },
    )

    private fun onOff(on: Boolean) = getString(if (on) R.string.on else R.string.off)

    private fun chooseAnimated() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, R.string.stickers_animated_android, Toast.LENGTH_LONG).show()
            return
        }
        // Direct mode: the phone makes them move itself, no server asked
        val direct = DirectModes.available
        if (direct != null && Profiles.current(this).direct) {
            if (direct.animatesStickers) {
                StickerSetting.saveMode(this, StickerSetting.Mode.ANIMATED)
                saved()
            } else {
                Toast.makeText(this, R.string.stickers_animated_direct_missing, Toast.LENGTH_LONG).show()
            }
            return
        }
        val api = ApiClient(settings.getAddress(), settings.getToken().orEmpty())
        lifecycleScope.launch {
            val capable = try {
                withContext(Dispatchers.IO) { api.getServerInfo() }?.capabilities?.containsKey(StickerSetting.CAPABILITY) == true
            } catch (e: IOException) {
                Toast.makeText(this@SettingsGroupActivity, R.string.error_no_server, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (capable) {
                StickerSetting.saveMode(this@SettingsGroupActivity, StickerSetting.Mode.ANIMATED)
                saved()
            } else {
                Toast.makeText(this@SettingsGroupActivity, R.string.stickers_animated_needs_module, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun saved() {
        refresh()
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val EXTRA_GROUP = "group"
        private const val EXTRA_ACCOUNT = "account"

        // The current Server account's own screen
        fun startAccount(activity: Activity) = activity.startActivity(
            intentFor(activity, Group.ACCOUNT).putExtra(EXTRA_ACCOUNT, true))

        fun start(activity: Activity, group: Group) = activity.startActivity(intentFor(activity, group))

        fun intentFor(context: Context, group: Group): Intent =
            Intent(context, SettingsGroupActivity::class.java).putExtra(EXTRA_GROUP, group.ordinal)
    }
}
