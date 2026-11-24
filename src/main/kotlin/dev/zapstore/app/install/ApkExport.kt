package dev.zapstore.app.install

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Copies an installed app's APK out to a place the person picks. Android keeps the installed file
 * under /data/app for as long as the app is installed, so nothing is downloaded again.
 */
object ApkExport {
    /** The installed APK of [packageId], or null when the package is gone. */
    fun file(context: Context, packageId: String): File? {
        val info = runCatching { context.packageManager.getApplicationInfo(packageId, 0) }.getOrNull() ?: return null
        return File(info.sourceDir).takeIf { it.isFile }
    }

    /** The name offered in the save dialog. */
    fun fileName(packageId: String, versionName: String?): String =
        if (versionName.isNullOrBlank()) "$packageId.apk" else "$packageId-$versionName.apk"

    /** Writes [file] to [target]. False when the copy failed; a partial file is the caller's to leave. */
    suspend fun write(context: Context, file: File, target: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val out = context.contentResolver.openOutputStream(target) ?: return@runCatching false
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            true
        }.getOrDefault(false)
    }
}
