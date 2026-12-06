package org.sipcv.app

import android.util.Base64
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import javax.net.ssl.SSLHandshakeException

data class Profile(val token: String, val name: String)
data class MediaService(val endpoint: URI, val namespace: String, val profiles: List<Profile>)
class OnvifFailure(message: String) : Exception(message)

class Onvif(private val device: URI, private val credentials: Credentials) {
    private val deviceNs = "http://www.onvif.org/ver10/device/wsdl"
    private val media1 = "http://www.onvif.org/ver10/media/wsdl"
    private val media2 = "http://www.onvif.org/ver20/media/wsdl"

    fun profiles(): MediaService {
        var serviceFailure: OnvifFailure? = null
        val services = try {
            val response = request(device, deviceNs, "GetServices", "<m:IncludeCapability>false</m:IncludeCapability>")
            response.elements("Service").mapNotNull { service ->
                val ns = service.value("Namespace")
                val address = service.value("XAddr")
                if (ns in listOf(media1, media2) && address != null) ns!! to address else null
            }
        } catch (error: OnvifFailure) {
            serviceFailure = error
            emptyList()
        }
        val endpoints = services.ifEmpty {
            val capabilities = try {
                request(device, deviceNs, "GetCapabilities", "<m:Category>Media</m:Category>")
            } catch (error: OnvifFailure) {
                val first = serviceFailure?.message
                if (first == null || first == error.message) throw error
                throw OnvifFailure("$first\n${error.message}")
            }
            val address = capabilities.elements("Media").firstOrNull()?.value("XAddr")
                ?: throw OnvifFailure("The camera did not advertise an ONVIF media service.")
            listOf(media1 to address)
        }
        var failure = OnvifFailure("The camera returned no ONVIF media profiles.")
        for ((namespace, address) in endpoints.sortedBy { it.first }) {
            try {
                val endpoint = mediaEndpoint(address)
                val response = request(endpoint, namespace, "GetProfiles", "")
                val profiles = response.elements("Profiles").mapNotNull { item ->
                    item.token.takeIf { it.isNotBlank() }?.let { token ->
                        Profile(token, item.value("Name") ?: "Profile")
                    }
                }
                if (profiles.isNotEmpty()) return MediaService(endpoint, namespace, profiles)
            } catch (error: OnvifFailure) {
                failure = error
            }
        }
        throw failure
    }

    fun stream(service: MediaService, profile: Profile, tcp: Boolean): URI {
        val token = "<m:ProfileToken>${xml(profile.token)}</m:ProfileToken>"
        val body = if (service.namespace == media1) {
            val transport = if (tcp) "RTSP" else "UDP"
            """<m:StreamSetup><t:Stream>RTP-Unicast</t:Stream>
                <t:Transport><t:Protocol>$transport</t:Protocol></t:Transport></m:StreamSetup>$token"""
        } else "<m:Protocol>RtspUnicast</m:Protocol>$token"
        val response = request(service.endpoint, service.namespace, "GetStreamUri", body)
        val value = response.value("Uri") ?: throw OnvifFailure("The camera returned no stream URL.")
        return try {
            val uri = cameraUri(CameraType.RTSP, value)
            if (uri.host.equals(device.host, ignoreCase = true)) {
                uri
            } else {
                // Cameras can advertise an address unreachable from the viewer (for example,
                // an internal address behind NAT). Use the configured host for credentials.
                val userInfo = uri.rawUserInfo?.let { "$it@" }.orEmpty()
                val port = if (uri.port == -1) "" else ":${uri.port}"
                val suffix = uri.toString().substringAfter("${uri.scheme}://${uri.rawAuthority}")
                URI("${uri.scheme}://$userInfo${device.host}$port$suffix")
            }
        } catch (_: Exception) {
            throw OnvifFailure("The camera returned an invalid RTSP URL.")
        }
    }

    private fun mediaEndpoint(address: String): URI {
        val endpoint = try { device.resolve(address) } catch (_: IllegalArgumentException) {
            throw OnvifFailure("The camera returned an invalid media service URL.")
        }
        if (!webAllowed(endpoint) || endpoint.rawUserInfo != null ||
            !endpoint.host.equals(device.host, ignoreCase = true) ||
            (device.scheme == "https" && endpoint.scheme != "https")) {
            throw OnvifFailure("The camera advertised a media service outside the configured host or transport.")
        }
        return endpoint
    }

    private fun request(endpoint: URI, namespace: String, operation: String, payload: String): Element {
        val action = "$namespace/$operation"
        val body = """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
            xmlns:m="$namespace" xmlns:t="http://www.onvif.org/ver10/schema">
            <s:Header>${securityHeader()}</s:Header>
            <s:Body><m:$operation>$payload</m:$operation></s:Body></s:Envelope>"""
            .toByteArray(Charsets.UTF_8)
        try {
            var authorization: String? = null
            repeat(2) { attempt ->
                val connection = endpoint.toURL().openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 7000
                    connection.readTimeout = 7000
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"$action\"")
                    authorization?.let { connection.setRequestProperty("Authorization", it) }
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                    val status = connection.responseCode
                    if (status == 401 && attempt == 0 && credentials.present) {
                        val challenges = connection.headerFields.entries
                            .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
                            .flatMap { it.value }
                        authorization = httpAuthorization(challenges, endpoint)
                        if (authorization != null) return@repeat
                    }
                    if (status == 401 || status == 403) {
                        throw OnvifFailure(authenticationFailure())
                    }
                    if (status !in 200..299) throw OnvifFailure("ONVIF $operation failed (HTTP $status).")
                    val response = connection.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        val output = java.io.ByteArrayOutputStream()
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > 2 * 1024 * 1024) {
                                throw OnvifFailure("The ONVIF response was too large.")
                            }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val root = parseXml(response)
                    if (root.elements("Fault").isNotEmpty()) {
                        throw OnvifFailure("The camera rejected ONVIF $operation. Check credentials and camera settings.")
                    }
                    if (root.elements("Envelope").isEmpty() || root.elements("Body").isEmpty()) {
                        throw OnvifFailure("The server on port ${effectivePort(endpoint)} did not return an ONVIF SOAP response.")
                    }
                    return root
                } finally {
                    connection.disconnect()
                }
            }
        } catch (failure: OnvifFailure) {
            throw failure
        } catch (_: SocketTimeoutException) {
            throw OnvifFailure("ONVIF $operation timed out on port ${effectivePort(endpoint)}.")
        } catch (_: NoRouteToHostException) {
            throw OnvifFailure("The phone has no network route to the ONVIF camera.")
        } catch (_: ConnectException) {
            throw OnvifFailure("Could not connect to ONVIF port ${effectivePort(endpoint)}. Check that ONVIF is enabled and confirm its port.")
        } catch (_: UnknownHostException) {
            throw OnvifFailure("The phone could not resolve the ONVIF camera address.")
        } catch (_: SSLHandshakeException) {
            throw OnvifFailure("The ONVIF HTTPS handshake failed. Check the camera’s TLS settings and certificate.")
        } catch (_: XmlPullParserException) {
            throw OnvifFailure("The server returned invalid XML for ONVIF $operation. Check the ONVIF port and service path.")
        } catch (error: IOException) {
            throw OnvifFailure("HTTP communication failed during ONVIF $operation (${error.javaClass.simpleName}).")
        } catch (error: Exception) {
            throw OnvifFailure("Could not complete ONVIF $operation (${error.javaClass.simpleName}).")
        }
        throw OnvifFailure(authenticationFailure())
    }

    private fun effectivePort(uri: URI) = if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80

    private fun authenticationFailure() = if (credentials.present) {
        "ONVIF authentication failed. Check the camera credentials and clock."
    } else {
        "The camera requires ONVIF credentials. Add a username and password in the camera editor."
    }

    private fun httpAuthorization(challenges: List<String>, endpoint: URI): String? {
        val digest = challenges.firstOrNull { it.startsWith("Digest ", ignoreCase = true) }
        if (digest == null) {
            if (endpoint.scheme != "https" || challenges.none { it.startsWith("Basic ", true) }) return null
            return "Basic " + b64("${credentials.user}:${credentials.password}".toByteArray(Charsets.UTF_8))
        }
        val fields = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
            .findAll(digest.substringAfter(' ')).associate {
                it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] }
            }
        val realm = fields["realm"] ?: return null
        val nonce = fields["nonce"] ?: return null
        val algorithm = fields["algorithm"] ?: "MD5"
        val hashName = when (algorithm.uppercase()) {
            "MD5", "MD5-SESS" -> "MD5"
            "SHA-256", "SHA-256-SESS" -> "SHA-256"
            else -> return null
        }
        val qop = fields["qop"]?.split(',')?.map { it.trim() }
        if (qop != null && "auth" !in qop) return null
        fun hash(value: String) = MessageDigest.getInstance(hashName)
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        if (credentials.user.any { it.isISOControl() }) return null
        val path = endpoint.rawPath.ifEmpty { "/" } + (endpoint.rawQuery?.let { "?$it" } ?: "")
        val cnonce = b64(nonceBytes())
        val sessionAlgorithm = algorithm.endsWith("-sess", ignoreCase = true)
        var ha1 = hash("${credentials.user}:$realm:${credentials.password}")
        if (sessionAlgorithm) ha1 = hash("$ha1:$nonce:$cnonce")
        val ha2 = hash("POST:$path")
        val response = if (qop == null) hash("$ha1:$nonce:$ha2")
            else hash("$ha1:$nonce:00000001:$cnonce:auth:$ha2")
        return buildString {
            append("Digest username=${quote(credentials.user)}, realm=${quote(realm)}, nonce=${quote(nonce)}, ")
            append("uri=${quote(path)}, algorithm=$algorithm, response=${quote(response)}")
            fields["opaque"]?.let { append(", opaque=${quote(it)}") }
            if (qop != null) append(", qop=auth, nc=00000001")
            if (qop != null || sessionAlgorithm) append(", cnonce=${quote(cnonce)}")
        }
    }

    private fun securityHeader(): String {
        if (!credentials.present) return ""
        val nonce = nonceBytes()
        val created = Instant.now().toString()
        val digest = MessageDigest.getInstance("SHA-1").digest(
            nonce + created.toByteArray(Charsets.UTF_8) + credentials.password.toByteArray(Charsets.UTF_8)
        )
        val prefix = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss"
        return """<wsse:Security xmlns:wsse="$prefix-wssecurity-secext-1.0.xsd"
          xmlns:wsu="$prefix-wssecurity-utility-1.0.xsd">
          <wsse:UsernameToken><wsse:Username>${xml(credentials.user)}</wsse:Username>
          <wsse:Password Type="$prefix-username-token-profile-1.0#PasswordDigest">${b64(digest)}</wsse:Password>
          <wsse:Nonce EncodingType="$prefix-soap-message-security-1.0#Base64Binary">${b64(nonce)}</wsse:Nonce>
          <wsu:Created>$created</wsu:Created></wsse:UsernameToken></wsse:Security>"""
    }

    private fun nonceBytes() = ByteArray(16).also(random::nextBytes)
    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun xml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        private val random = SecureRandom()
    }
}

private class Element(val name: String, val token: String = "") {
    val children = mutableListOf<Element>()
    val text = StringBuilder()
    fun elements(name: String): List<Element> = buildList {
        for (child in children) {
            if (child.name == name) add(child)
            addAll(child.elements(name))
        }
    }
    fun value(name: String) = elements(name).firstOrNull()?.text?.toString()?.trim()
}

private fun parseXml(response: ByteArray): Element {
    val parser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(response.inputStream(), null)
    }
    val root = Element("")
    val stack = mutableListOf(root)
    while (true) {
        when (parser.nextToken()) {
            XmlPullParser.END_DOCUMENT -> return root
            XmlPullParser.DOCDECL -> throw OnvifFailure("The ONVIF response contains a prohibited XML declaration.")
            XmlPullParser.START_TAG -> {
                if (stack.size > 64) throw OnvifFailure("The ONVIF response is nested too deeply.")
                val node = Element(parser.name, parser.getAttributeValue(null, "token").orEmpty())
                stack.last().children += node
                stack += node
            }
            XmlPullParser.END_TAG -> stack.removeAt(stack.lastIndex)
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF ->
                stack.last().text.append(parser.text.orEmpty())
        }
    }
}
