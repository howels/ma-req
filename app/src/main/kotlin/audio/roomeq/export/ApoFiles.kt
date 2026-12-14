// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import audio.roomeq.R
import java.io.File
import java.time.LocalDate

/** File name Music Assistant’s own export uses, with the player added so rooms do not overwrite each other. */
fun apoFileName(playerName: String?, day: LocalDate = LocalDate.now()): String {
    val slug = playerName.orEmpty()
        .replace(Regex("[^A-Za-z0-9]+"), "_")
        .trim('_')
        .take(40)
    val date = day.toString()
    return if (slug.isEmpty()) {
        "music_assistant_eq_settings_$date.txt"
    } else {
        "music_assistant_eq_settings_${slug}_$date.txt"
    }
}

fun shareApoPreset(context: Context, fileName: String, preset: String) {
    val dir = File(context.cacheDir, "export").apply { mkdirs() }
    val file = File(dir, fileName)
    require(file.canonicalFile.parentFile?.canonicalFile == dir.canonicalFile) {
        "APO export path is not valid"
    }
    file.writeText(preset, Charsets.UTF_8)
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val grant = ClipData.newUri(context.contentResolver, fileName, uri)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, fileName)
        putExtra(Intent.EXTRA_TITLE, fileName)
        clipData = grant
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, context.getString(R.string.share_apo)).apply {
        clipData = grant
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(chooser)
}
