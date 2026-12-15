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

/** Sanitize a player name for export file names. */
fun exportNameSlug(playerName: String?): String =
    playerName.orEmpty()
        .replace(Regex("[^A-Za-z0-9]+"), "_")
        .trim('_')
        .take(40)

private fun datedExportName(prefix: String, playerName: String?, extension: String, day: LocalDate): String {
    val slug = exportNameSlug(playerName)
    val date = day.toString()
    return if (slug.isEmpty()) {
        "${prefix}_$date.$extension"
    } else {
        "${prefix}_${slug}_$date.$extension"
    }
}

/** File name Music Assistant’s own export uses, with the player added so rooms do not overwrite each other. */
fun apoFileName(playerName: String?, day: LocalDate = LocalDate.now()): String =
    datedExportName("music_assistant_eq_settings", playerName, "txt", day)

fun shareApoPreset(context: Context, fileName: String, preset: String) {
    writeAndShareExport(context, fileName, "text/plain", context.getString(R.string.share_apo)) {
        it.writeText(preset, Charsets.UTF_8)
    }
}

/** File name for a Music Assistant convolution impulse response. */
fun irFileName(playerName: String?, day: LocalDate = LocalDate.now()): String =
    datedExportName("music_assistant_ir", playerName, "wav", day)

fun shareImpulseWav(context: Context, fileName: String, wav: ByteArray) {
    writeAndShareExport(context, fileName, "audio/wav", context.getString(R.string.share_ir)) {
        it.writeBytes(wav)
    }
}

fun shareCaptureZip(context: Context, fileName: String, zip: ByteArray) {
    writeAndShareExport(context, fileName, "application/zip", context.getString(R.string.share_capture)) {
        it.writeBytes(zip)
    }
}

private fun writeAndShareExport(
    context: Context,
    fileName: String,
    mime: String,
    chooserTitle: String,
    write: (File) -> Unit,
) {
    val dir = File(context.cacheDir, "export").apply { mkdirs() }
    val file = File(dir, fileName)
    require(file.canonicalFile.parentFile?.canonicalFile == dir.canonicalFile) {
        "Export path is not valid"
    }
    write(file)
    shareExportFile(context, file, fileName, mime, chooserTitle)
}

internal fun shareExportFile(
    context: Context,
    file: File,
    fileName: String,
    mime: String,
    chooserTitle: String,
) {
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val grant = ClipData.newUri(context.contentResolver, fileName, uri)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, fileName)
        putExtra(Intent.EXTRA_TITLE, fileName)
        clipData = grant
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, chooserTitle).apply {
        clipData = grant
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(chooser)
}
