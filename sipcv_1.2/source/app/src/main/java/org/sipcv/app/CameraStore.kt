package org.sipcv.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class CameraType { RTSP, ONVIF, HTML }
data class Location(val id: String, val name: String)
data class Camera(val id: String, val location: String, val name: String, val type: CameraType,
                  val address: String, val secret: String = "")
data class Catalog(val locations: List<Location> = emptyList(), val cameras: List<Camera> = emptyList())
class Credentials(val user: String = "", val password: String = "") {
    val present get() = user.isNotEmpty() || password.isNotEmpty()
}

fun newId() = UUID.randomUUID().toString()
private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
private fun decode(value: String) = URLDecoder.decode(value, "UTF-8")

class CameraStore(context: Context) {
    private val config = AtomicFile(File(context.filesDir, "sipcv.txt"))
    private val oldConfig = AtomicFile(File(context.filesDir, "cameras.cfg"))
    private val secrets = context.getSharedPreferences("camera_secrets", Context.MODE_PRIVATE)

    fun load(): Catalog {
        val lines = try {
            config.openRead().bufferedReader().use { it.readLines() }
        } catch (_: FileNotFoundException) {
            val oldLines = try {
                oldConfig.openRead().bufferedReader().use { it.readLines() }
            } catch (_: FileNotFoundException) {
                return Catalog()
            }
            return loadLegacy(oldLines).also(::save)
        }
        val version = lines.firstOrNull()
        require(version == "# SIPCV 2" || version == "# SIPCV 3")
        val locations = mutableListOf<Location>()
        val cameras = mutableListOf<Camera>()
        var cameraFields: List<String>? = null
        for (line in lines.drop(1)) {
            when {
                line.startsWith("# location\t") -> {
                    val fields = line.substringAfter('\t').split('\t').map(::decode)
                    require(fields.size == 2)
                    locations += Location(fields[0], fields[1])
                }
                line.startsWith("# camera\t") -> {
                    require(cameraFields == null)
                    cameraFields = line.substringAfter('\t').split('\t').map(::decode)
                    require(cameraFields.size == 4)
                }
                line.isBlank() || line.startsWith('#') -> Unit
                else -> {
                    val fields = checkNotNull(cameraFields)
                    val type = CameraType.valueOf(line.substringBefore(','))
                    val entry = line.substringBefore('|')
                    val address = if (version == "# SIPCV 3") entry.substringAfter(',').substringAfter(',')
                        else entry.substringAfter(',')
                    require(address.isNotBlank())
                    cameras += Camera(fields[0], fields[1], fields[2], type, address, fields[3])
                    cameraFields = null
                }
            }
        }
        require(cameraFields == null)
        return validatedCatalog(locations, cameras)
    }

    private fun loadLegacy(lines: List<String>): Catalog {
        val locations = mutableListOf<Location>()
        val cameras = mutableListOf<Camera>()
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val fields = line.split('\t').map(::decode)
            when (fields.first()) {
                "location" -> {
                    require(fields.size == 3)
                    locations += Location(fields[1], fields[2])
                }
                "camera" -> {
                    require(fields.size == 7)
                    cameras += Camera(fields[1], fields[2], fields[3], CameraType.valueOf(fields[4]),
                        fields[5], fields[6])
                }
                else -> error("Invalid configuration record")
            }
        }
        return validatedCatalog(locations, cameras)
    }

    private fun validatedCatalog(locations: List<Location>, cameras: List<Camera>): Catalog {
        val locationIds = locations.map { it.id }.toSet()
        require(locationIds.size == locations.size && "" !in locationIds)
        require(cameras.map { it.id }.toSet().size == cameras.size)
        require(cameras.all { camera ->
            camera.location.isEmpty() || camera.location in locationIds
        })
        return Catalog(locations, cameras)
    }

    fun save(catalog: Catalog) {
        val locations = catalog.locations.associateBy { it.id }
        val contents = buildString {
            appendLine("# SIPCV 3")
            catalog.locations.forEach { appendLine("# " + record("location", it.id, it.name)) }
            catalog.cameras.forEach { camera ->
                appendLine("# " + record("camera", camera.id, camera.location, camera.name, camera.secret))
                val name = camera.name.replace(",", "%2C").replace("|", "%7C")
                    .replace('\n', ' ').replace('\r', ' ')
                append("${camera.type},$name,${camera.address}")
                locations[camera.location]?.let { location ->
                    append('|')
                    append(location.name.replace('\n', ' ').replace('\r', ' '))
                }
                appendLine()
            }
        }
        val stream = config.startWrite()
        try {
            stream.write(contents.toByteArray(Charsets.UTF_8))
            config.finishWrite(stream)
        } catch (failure: Exception) {
            config.failWrite(stream)
            throw failure
        }
        val used = catalog.cameras.map { it.secret }.toSet()
        val obsolete = secrets.all.keys - used
        if (obsolete.isNotEmpty()) {
            val editor = secrets.edit()
            obsolete.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun record(vararg fields: String) = fields.joinToString("\t", transform = ::encode)

    private fun key(create: Boolean): SecretKey {
        val alias = "sipcv_camera_credentials"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }

    fun storeCredentials(credentials: Credentials): String {
        if (!credentials.present) return ""
        val id = newId()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key(true))
        }
        val plaintext = record(credentials.user, credentials.password).toByteArray(Charsets.UTF_8)
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(plaintext), Base64.NO_WRAP)
        check(secrets.edit().putString(id, encrypted).commit())
        return id
    }

    fun credentials(camera: Camera): Credentials {
        if (camera.secret.isEmpty()) return Credentials()
        val data = Base64.decode(checkNotNull(secrets.getString(camera.secret, null)), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data, 0, 12))
        }
        val fields = cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8).split('\t')
        return Credentials(decode(fields[0]), decode(fields[1]))
    }
}

fun withoutUserInfo(uri: URI): URI {
    val userInfo = uri.rawUserInfo ?: return uri
    val prefix = uri.scheme + "://" + userInfo + "@"
    return URI(uri.scheme + "://" + uri.toString().substring(prefix.length))
}

fun credentialsFrom(uri: URI): Credentials {
    val parts = uri.rawUserInfo?.split(':', limit = 2) ?: return Credentials()
    fun unescape(value: String) = decode(value.replace("+", "%2B"))
    return Credentials(unescape(parts[0]), unescape(parts.getOrElse(1) { "" }))
}

fun cameraUri(type: CameraType, input: String): URI {
    val address = input.trim()
    val uri = URI(if (type == CameraType.ONVIF && "://" !in address) "http://$address" else address)
    require(uri.host != null && uri.port in -1..65535)
    require(uri.scheme.equals(uri.scheme.lowercase()))
    when (type) {
        CameraType.RTSP -> require(uri.scheme in setOf("rtsp", "rtsps"))
        CameraType.ONVIF, CameraType.HTML -> require(webAllowed(uri))
    }
    return if (type == CameraType.ONVIF && uri.rawPath in listOf("", "/"))
        uri.resolve("/onvif/device_service") else uri
}

// HTTP is available only for explicitly configured local numeric addresses.
fun webAllowed(uri: URI): Boolean {
    if (uri.host == null) return false
    if (uri.scheme == "https") return true
    if (uri.scheme != "http") return false
    val host = uri.host.removeSurrounding("[", "]").lowercase()
    if (':' in host) {
        val first = host.substringBefore(':').toIntOrNull(16)
        return host == "::1" || (first != null && (first in 0xfc00..0xfdff || first in 0xfe80..0xfebf))
    }
    val octets = host.split('.').map { it.toIntOrNull() ?: return false }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return false
    val (a, b) = octets
    return a == 10 || a == 127 || (a == 192 && b == 168) ||
        (a == 172 && b in 16..31) || (a == 169 && b == 254)
}
