package com.q43b.tgflip

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// Settings > Look > Moe pictures (docs/moe-mode-plan.md): the pool Moe mode picks from.
// Row 0 adds pictures from the phone; then one row per picture with a small preview and
// its style. OK on a picture: Corner mascot / Faded background / View / Remove.
// Left or Back closes, like a settings group.
class MoePicturesActivity : AppCompatActivity() {
    private lateinit var adapter: ChatRowAdapter
    private lateinit var list: ListView
    private var pictures = emptyList<MoePool.Picture>()
    private val thumbnails = HashMap<File, Drawable>()
    private var adding = false

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        // Several at once where the phone's picker allows it, else the one chosen
        val clip = data.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
        add(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_settings_group)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        findViewById<TextView>(R.id.group_title).setText(R.string.moe_pictures_title)
        list = findViewById(R.id.group_list)
        adapter = ChatRowAdapter(this) { position -> pictures.getOrNull(position - 1)?.let { thumbnails[it.file] } }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position == 0) startPick() else pictures.getOrNull(position - 1)?.let(::showMenu)
        }
        list.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // The list, then the previews that aren't made yet (on a background thread)
    private fun load() {
        lifecycleScope.launch {
            pictures = withContext(Dispatchers.IO) { MoePool.list(this@MoePicturesActivity) }
            showRows()
            val size = (THUMB_DP * resources.displayMetrics.density).toInt()
            val missing = pictures.filter { it.file !in thumbnails }
            if (missing.isEmpty()) return@launch
            val made = withContext(Dispatchers.IO) {
                missing.mapNotNull { p -> MoePool.thumbnail(p.file, size)?.let { p.file to BitmapDrawable(resources, it) } }
            }
            thumbnails.putAll(made)  // here, on the main thread, where the list reads them
            adapter.notifyDataSetChanged()
        }
    }

    private fun showRows() {
        val selected = list.selectedItemPosition
        adapter.clear()
        val addRow = if (adding) getString(R.string.moe_adding) else getString(R.string.moe_add)
        adapter.add(addRow)
        pictures.forEachIndexed { i, p ->
            val row = getString(R.string.moe_picture_row, i + 1, getString(p.style.label))
            adapter.add(if (p.shown) row else getString(R.string.moe_picture_hidden, row))
        }
        if (selected in 0 until adapter.count) list.setSelection(selected)
    }

    // ACTION_PICK opens the phone's own picker (Data Folder on the Kyocera); the general one otherwise
    private fun startPick() {
        if (adding) return
        if (pictures.size >= MoePool.MAX_PICTURES) {
            Toast.makeText(this, getString(R.string.moe_full, MoePool.MAX_PICTURES), Toast.LENGTH_LONG).show()
            return
        }
        val many = Intent.EXTRA_ALLOW_MULTIPLE
        try {
            pick.launch(Intent(Intent.ACTION_PICK).setType("image/*").putExtra(many, true))
        } catch (e: ActivityNotFoundException) {
            try {
                pick.launch(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE).putExtra(many, true))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, R.string.photo_no_picker, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        adding = true
        showRows()
        lifecycleScope.launch {
            var added = 0
            var failed = 0
            var full = false
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    try {
                        MoePool.add(this@MoePicturesActivity, uri)
                        added++
                    } catch (e: MoePool.PoolFullException) {
                        full = true
                        break
                    } catch (e: IOException) {
                        failed++
                    } catch (e: OutOfMemoryError) {
                        failed++
                    }
                }
            }
            adding = false
            val text = when {
                full -> getString(R.string.moe_full, MoePool.MAX_PICTURES)
                failed > 0 -> getString(R.string.moe_added_some, added, failed)
                else -> resources.getQuantityString(R.plurals.moe_added, added, added)
            }
            Toast.makeText(this@MoePicturesActivity, text, Toast.LENGTH_LONG).show()
            load()
        }
    }

    private fun showMenu(picture: MoePool.Picture) {
        val styles = MoePool.Style.entries
        // The styles, then: hide or show again, view, remove
        val items = styles.map { (if (it == picture.style) "✓ " else "") + getString(it.label) } +
            getString(if (picture.shown) R.string.moe_hide else R.string.moe_show) +
            getString(R.string.moe_view) + getString(R.string.moe_remove)
        MessageMenu.choose(this, getString(R.string.moe_picture_title, pictures.indexOf(picture) + 1), items) { which ->
            when (which - styles.size) {
                in Int.MIN_VALUE..-1 -> change { MoePool.setStyle(this, picture.file, styles[which]) }
                0 -> change { MoePool.setShown(this, picture.file, !picture.shown) }
                1 -> ImageActivity.startFile(this, picture.file.path)
                else -> confirmRemove(picture)
            }
        }
    }

    // Changes the pool on a background thread, then shows it again
    private fun change(action: () -> Unit) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { action() }
            load()
        }
    }

    private fun confirmRemove(picture: MoePool.Picture) {
        val dialog = AlertDialog.Builder(this)
            .setMessage(R.string.moe_remove_question)
            .setPositiveButton(R.string.moe_remove) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { MoePool.remove(this@MoePicturesActivity, picture.file) }
                    thumbnails.remove(picture.file)
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        Themer.apply(dialog)
    }

    companion object {
        private const val THUMB_DP = 32
    }
}
