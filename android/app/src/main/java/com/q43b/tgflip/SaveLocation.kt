package com.q43b.tgflip

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi

// Where downloaded files and photos are saved: the phone's memory or the SD card
// (Storage > "Save downloads to"; prefs `save_to_sd`, default off). Both go through the media
// store, which from Android 10 on writes Downloads/ and Pictures/ on either without a
// permission. When the SD card is chosen but not there, the phone's memory is used.
object SaveLocation {
    private const val KEY = "save_to_sd"
    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun wantsSd(context: Context) = prefs(context).getBoolean(KEY, false)
    fun setWantsSd(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY, on).apply()

    // The media store's name for the SD card (its id, like "1a2b-3c4d"), or null without one
    fun sdVolume(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return MediaStore.getExternalVolumeNames(context)
            .firstOrNull { it != MediaStore.VOLUME_EXTERNAL_PRIMARY && it != MediaStore.VOLUME_EXTERNAL }
    }

    // The volume to save on now
    @RequiresApi(Build.VERSION_CODES.Q)
    fun volume(context: Context): String =
        (if (wantsSd(context)) sdVolume(context) else null) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY

    // "Downloads/Dpadgram" or "the SD card's Downloads/Dpadgram", for the status lines
    fun place(context: Context, volume: String, folder: String): String =
        context.getString(if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) R.string.save_place_phone else R.string.save_place_sd, folder)

    // The same for a file already saved, wherever it went
    @RequiresApi(Build.VERSION_CODES.Q)
    fun placeOf(context: Context, uri: Uri, folder: String): String =
        place(context, try { MediaStore.getVolumeName(uri) } catch (e: Exception) { MediaStore.VOLUME_EXTERNAL_PRIMARY }, folder)
}
