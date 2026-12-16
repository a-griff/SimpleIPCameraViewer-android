package org.sipcv.app

import java.io.Reader
import java.net.URI

internal data class ImportedCamera(
    val type: CameraType,
    val name: String?,
    val uri: URI,
    val location: String,
    val credentials: Credentials?
)
internal class CameraImportError(message: String) : Exception(message)

internal fun parseCameraImport(reader: Reader): List<ImportedCamera> =
    reader.buffered().lineSequence().mapIndexedNotNull { index, raw ->
        val line = if (index == 0) raw.removePrefix("\uFEFF") else raw
        if (line.isBlank() || line.trimStart().startsWith('#')) return@mapIndexedNotNull null
        fun invalid(message: String): Nothing = throw CameraImportError("Line ${index + 1}: $message")

        val separator = line.indexOf(',')
        if (separator < 0) invalid("Expected TYPE,NAME,URL with optional credentials and location.")
        val type = when (line.substring(0, separator).trim().uppercase()) {
            "ONVIF" -> CameraType.ONVIF
            "RTSP" -> CameraType.RTSP
            else -> invalid("Camera type must be ONVIF or RTSP.")
        }
        val fields = line.substring(separator + 1).split('|', limit = 2)
        val cameraFields = fields[0].split(',', limit = 3)
        val namedUri = cameraFields.getOrNull(1)?.let { parseImportUri(type, it) }
        val name = if (namedUri != null) cameraFields[0].trim().takeIf { it.isNotEmpty() } else null
        val uri = namedUri ?: parseImportUri(type, cameraFields[0])
            ?: invalid("Invalid camera URL. ONVIF over HTTP requires a local IP address.")
        if (uri.rawUserInfo != null) invalid("Put credentials after the URL as ,USER or ,USER:PASS.")

        val credentialField = if (namedUri != null) cameraFields.getOrNull(2)
            else fields[0].substringAfter(',', missingDelimiterValue = "").takeIf { cameraFields.size > 1 }
        val credentials = credentialField?.let { field ->
            val pair = field.split(':', limit = 2)
            val user = pair[0]
            val password = pair.getOrElse(1) { "" }
            if ((user.isEmpty() && password.isEmpty()) || (namedUri == null && pair.size == 1)) {
                invalid("Use ,USER, ,USER:PASS, or ,:PASS after the URL.")
            }
            Credentials(user, password)
        }
        ImportedCamera(type, name, uri, fields.getOrElse(1) { "" }.trim(), credentials)
    }.toList()

/**
 * Reads a scanned QR code. It can hold sipcv.txt lines, or just a camera address:
 * an rtsp:// URL becomes an RTSP camera and an http(s) ONVIF URL an ONVIF camera.
 * A login inside a bare URL is moved into the camera's encrypted credentials.
 */
internal fun parseCameraQr(contents: String): List<ImportedCamera> {
    val text = contents.trim()
    val bare = text.lines().singleOrNull()?.trim()
    val scheme = bare?.substringBefore("://", "")?.lowercase()
    val type = when {
        bare == null || ',' in bare -> null
        scheme == "rtsp" || scheme == "rtsps" -> CameraType.RTSP
        (scheme == "http" || scheme == "https") && "onvif" in bare.lowercase() -> CameraType.ONVIF
        else -> null
    }
    if (type == null) return parseCameraImport(text.reader())
    val full = runCatching { cameraUri(type, bare!!) }.getOrNull()
        ?: throw CameraImportError("The QR code holds an invalid camera address.")
    val credentials = credentialsFrom(full).takeIf { it.present }
    return listOf(ImportedCamera(type, null, withoutUserInfo(full), "", credentials))
}

private fun parseImportUri(type: CameraType, value: String): URI? {
    val address = value.trim()
    val url = if (type == CameraType.RTSP && "://" !in address) "rtsp://$address" else address
    return runCatching { cameraUri(type, url) }.getOrNull()
}

internal fun Catalog.withImportedCameras(entries: List<ImportedCamera>, store: CameraStore): Catalog {
    val firstByAddress = cameras.indices.reversed().associateBy { cameras[it].type to cameras[it].address }
    val seen = mutableSetOf<Pair<CameraType, String>>()
    val names = locations.associateBy { it.name }.toMutableMap()
    val addedLocations = mutableListOf<Location>()
    val updatedCameras = cameras.toMutableList()

    for ((type, name, uri, location, credentials) in entries) {
        val address = uri.toASCIIString()
        val key = type to address
        if (!seen.add(key)) continue
        val existingIndex = firstByAddress[key]
        val existing = existingIndex?.let { updatedCameras[it] }
        var secret = existing?.secret.orEmpty()
        if (credentials != null) {
            val previous = existing?.let { runCatching { store.credentials(it) }.getOrNull() }
            if (previous == null || previous.user != credentials.user || previous.password != credentials.password) {
                secret = try {
                    store.storeCredentials(credentials)
                } catch (_: Exception) {
                    throw CameraImportError("Could not encrypt the imported camera credentials.")
                }
            }
        }
        if (existingIndex != null && existing != null) {
            updatedCameras[existingIndex] = existing.copy(name = name ?: existing.name, secret = secret)
            continue
        }

        val locationId = if (location.isEmpty()) "" else names.getOrPut(location) {
            Location(newId(), location).also { addedLocations += it }
        }.id
        val defaultName = uri.host.removeSurrounding("[", "]")
        updatedCameras += Camera(newId(), locationId, name ?: defaultName, type, address, secret)
    }
    return copy(locations = locations + addedLocations, cameras = updatedCameras)
}
