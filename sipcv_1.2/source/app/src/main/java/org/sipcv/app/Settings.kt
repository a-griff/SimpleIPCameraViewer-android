package org.sipcv.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** App preferences shown on the Settings page. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Drop late frames and reconnect when the picture falls behind real time. */
    var keepLive: Boolean
        get() = prefs.getBoolean("keep_live", true)
        set(value) = prefs.edit().putBoolean("keep_live", value).apply()

    /** How much video LibVLC buffers before playing, in milliseconds. */
    var bufferMs: Int
        get() = prefs.getInt("buffer_ms", 500)
        set(value) = prefs.edit().putInt("buffer_ms", value).apply()

    /** How far behind real time the picture may fall before SIPCV reconnects, in seconds. */
    var maxLagSeconds: Int
        get() = prefs.getInt("max_lag_s", 5)
        set(value) = prefs.edit().putInt("max_lag_s", value).apply()

    /** The storage screenshots go to: a MediaStore volume name (main storage or an SD card). */
    var saveVolume: String
        get() = prefs.getString("save_volume", null) ?: PRIMARY_VOLUME
        set(value) = prefs.edit().putString("save_volume", value).apply()

    /** The standard folder on that storage: Download, Pictures, or DCIM. */
    var saveDir: String
        get() = prefs.getString("save_dir", null)?.takeIf { it in DIR_CHOICES } ?: Environment.DIRECTORY_DOWNLOADS
        set(value) = prefs.edit().putString("save_dir", value).apply()

    /** An optional folder inside saveDir, created when the first screenshot is saved. */
    var saveSubfolder: String
        get() = prefs.getString("save_subfolder", "").orEmpty()
        set(value) = prefs.edit().putString("save_subfolder", cleanFolderName(value)).apply()

    /** A folder chosen with the system folder picker; overrides the choices above when set. */
    var screenshotFolder: Uri?
        get() = prefs.getString("screenshot_folder", null)?.let(Uri::parse)
        set(value) = prefs.edit().putString("screenshot_folder", value?.toString()).apply()

    companion object {
        val BUFFER_CHOICES = listOf(200, 500, 1000, 2000)
        val LAG_CHOICES = listOf(3, 5, 10, 30)
        const val PRIMARY_VOLUME = "external_primary"
        val DIR_CHOICES = listOf(Environment.DIRECTORY_DOWNLOADS, Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_DCIM)
    }
}

/** Thrown when a screenshot cannot be saved; the message is shown to the user. */
class ScreenshotError(message: String) : Exception(message)

/** Saves a JPEG screenshot and returns where it went, for the confirmation message. */
fun saveScreenshot(context: Context, settings: AppSettings, bitmap: Bitmap, location: String, cameraName: String): String {
    // <LOC>-<camera>_YYYYMMDD_HHMMSS.jpg, or <camera>_YYYYMMDD_HHMMSS.jpg with no location.
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    fun clean(text: String) = text.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
    val camera = clean(cameraName).ifEmpty { "camera" }
    val place = clean(location)
    val fileName = (if (place.isEmpty()) camera else "$place-$camera") + "_$stamp.jpg"
    val resolver = context.contentResolver
    // Encode first, so a failed encode never leaves an empty or partial file behind.
    val jpeg = java.io.ByteArrayOutputStream().also {
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) || it.size() == 0) {
            throw ScreenshotError("Could not encode the screenshot.")
        }
    }.toByteArray().let(::withoutIccProfile)
    fun write(target: Uri) {
        resolver.openOutputStream(target, "wt")?.use { out ->
            out.write(jpeg)
            out.flush()
        } ?: throw ScreenshotError("Could not write the screenshot.")
    }

    val folder = settings.screenshotFolder
    if (folder != null) {
        val parent = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        }.getOrNull() ?: throw ScreenshotError("The screenshot folder is no longer available. Choose it again in Settings.")
        val file = runCatching {
            DocumentsContract.createDocument(resolver, parent, "image/jpeg", fileName)
        }.getOrNull() ?: throw ScreenshotError("Could not create a file in the screenshot folder. Choose it again in Settings.")
        try {
            write(file)
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, file) }
            throw error as? ScreenshotError ?: ScreenshotError("Could not write the screenshot.")
        }
        return fileName
    }

    if (Build.VERSION.SDK_INT < 29) {
        throw ScreenshotError("Choose a screenshot folder in Settings first.")
    }
    val volume = settings.saveVolume
    if (volume !in MediaStore.getExternalVolumeNames(context)) {
        throw ScreenshotError("The screenshot storage is not available. Is the SD card in? Check Settings.")
    }
    val dir = settings.saveDir
    val relative = listOf(dir, settings.saveSubfolder).filter { it.isNotEmpty() }.joinToString("/")
    // Android files images under Download through the Downloads collection, and under
    // Pictures or DCIM through the Images collection.
    val collection = if (dir == Environment.DIRECTORY_DOWNLOADS) MediaStore.Downloads.getContentUri(volume)
        else MediaStore.Images.Media.getContentUri(volume)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val item = runCatching { resolver.insert(collection, values) }.getOrNull()
        ?: throw ScreenshotError("Could not create the screenshot file.")
    try {
        write(item)
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (resolver.update(item, values, null, null) == 0) throw ScreenshotError("Could not finish saving the screenshot.")
    } catch (error: Exception) {
        runCatching { resolver.delete(item, null, null) }
        throw error as? ScreenshotError ?: ScreenshotError("Could not write the screenshot.")
    }
    return "${storageLabel(context, volume)}/$relative/$fileName"
}

/** Keeps only characters that are safe in a folder name; "/" is not allowed. */
fun cleanFolderName(text: String) = text.replace(Regex("[^A-Za-z0-9 ._-]+"), "_").trim().trim('.')

/** The storages that can hold screenshots: main storage first, then any SD cards. */
fun storageChoices(context: Context): List<String> =
    if (Build.VERSION.SDK_INT < 29) emptyList()
    else MediaStore.getExternalVolumeNames(context).sortedBy { it != AppSettings.PRIMARY_VOLUME }

fun storageLabel(context: Context, volume: String): String {
    if (volume == AppSettings.PRIMARY_VOLUME) return "Main storage"
    val description = if (Build.VERSION.SDK_INT >= 29) runCatching {
        context.getSystemService(StorageManager::class.java)
            .getStorageVolume(MediaStore.Files.getContentUri(volume)).getDescription(context)
    }.getOrNull() else null
    return if (description.isNullOrBlank()) "SD card" else "SD card ($description)"
}

/** The system folder picker, opened with main storage and SD cards shown. */
class OpenFolder : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input)
            .putExtra("android.content.extra.SHOW_ADVANCED", true)
            .putExtra("android.content.extra.FANCY", true)
}

/** Keeps access to a folder from the system folder picker across restarts. */
fun keepFolderAccess(context: Context, folder: Uri) {
    context.contentResolver.takePersistableUriPermission(folder,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
}

/** A readable label for a folder from the system folder picker, e.g. "primary:DCIM/Cameras". */
fun folderLabel(folder: Uri): String =
    runCatching { DocumentsContract.getTreeDocumentId(folder) }.getOrNull()
        ?.replaceFirst("primary:", "Phone storage/") ?: folder.toString()

/**
 * Android embeds its own sRGB ICC profile in every JPEG it writes. Some desktop viewers
 * (Geeqie, for one) can crash on it. JPEGs without a profile are treated as sRGB anyway,
 * so drop the APP2 ICC_PROFILE segments and keep everything else byte for byte.
 */
internal fun withoutIccProfile(jpeg: ByteArray): ByteArray {
    if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return jpeg
    val icc = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII)
    val out = java.io.ByteArrayOutputStream(jpeg.size)
    out.write(jpeg, 0, 2)
    var i = 2
    while (i + 4 <= jpeg.size) {
        if (jpeg[i] != 0xFF.toByte()) return jpeg
        val marker = jpeg[i + 1].toInt() and 0xFF
        if (marker == 0xDA) break // Start of scan: the rest is image data.
        val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
        if (length < 2 || i + 2 + length > jpeg.size) return jpeg
        val isIcc = marker == 0xE2 && length >= 2 + icc.size &&
            jpeg.copyOfRange(i + 4, i + 4 + icc.size).contentEquals(icc)
        if (!isIcc) out.write(jpeg, i, 2 + length)
        i += 2 + length
    }
    if (i >= jpeg.size) return jpeg
    out.write(jpeg, i, jpeg.size - i)
    return out.toByteArray()
}
