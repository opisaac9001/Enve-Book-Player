package com.enve.app.playback

import androidx.media3.common.C
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

private val HEX_DIGITS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
)

private val MIME_REGEX = Regex("^[a-z0-9.+-]+/[a-z0-9.+-]+$")

private const val ROUTE_PROBE_PORT = 9
private const val TOKEN_BYTES = 16
private const val BROADCAST_IPV4 = "255.255.255.255"

internal fun parseIpv4Address(host: String): Inet4Address? {
    val trimmed = host.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split('.')
    if (parts.size != 4) return null
    val bytes = ByteArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3) return null
        if (part.length > 1 && part[0] == '0') return null
        for (c in part) {
            if (c !in '0'..'9') return null
        }
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        bytes[i] = value.toByte()
    }
    return InetAddress.getByAddress(bytes) as? Inet4Address
}

internal fun requireRendererIpv4(host: String): Inet4Address {
    val parsed = parseIpv4Address(host)
    if (
        parsed == null ||
        parsed.isAnyLocalAddress ||
        parsed.isMulticastAddress ||
        parsed.hostAddress == BROADCAST_IPV4
    ) {
        throw IllegalArgumentException("Renderer host must be a valid IPv4 address")
    }
    return parsed
}

internal fun resolveRouteIpv4(target: Inet4Address): Inet4Address {
    if (target.isLoopbackAddress) return target
    val routed = try {
        DatagramSocket().use { socket ->
            socket.connect(target, ROUTE_PROBE_PORT)
            socket.localAddress as? Inet4Address
        }
    } catch (_: Exception) {
        null
    }
    if (routed != null && !routed.isAnyLocalAddress && !routed.isLoopbackAddress) {
        return routed
    }
    return findMatchingSubnetIpv4(target)
        ?: throw IOException("No local IPv4 route to renderer")
}

private fun findMatchingSubnetIpv4(target: Inet4Address): Inet4Address? {
    val targetBits = ipv4ToInt(target)
    var bestPrefix = -1
    var bestAddress: Inet4Address? = null
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()
    } catch (_: Exception) {
        null
    } ?: return null
    while (interfaces.hasMoreElements()) {
        val iface = interfaces.nextElement()
        val isUsable = try {
            iface.isUp && !iface.isLoopback
        } catch (_: Exception) {
            false
        }
        if (!isUsable) continue
        for (ifAddr in iface.interfaceAddresses) {
            val candidate = ifAddr.address as? Inet4Address ?: continue
            if (candidate.isLoopbackAddress || candidate.isAnyLocalAddress) continue
            val prefix = ifAddr.networkPrefixLength.toInt()
            if (prefix !in 1..32) continue
            val mask = -1 shl (32 - prefix)
            if ((ipv4ToInt(candidate) and mask) == (targetBits and mask) && prefix > bestPrefix) {
                bestPrefix = prefix
                bestAddress = candidate
            }
        }
    }
    return bestAddress
}

private fun ipv4ToInt(address: Inet4Address): Int {
    val b = address.address
    return ((b[0].toInt() and 0xFF) shl 24) or
        ((b[1].toInt() and 0xFF) shl 16) or
        ((b[2].toInt() and 0xFF) shl 8) or
        (b[3].toInt() and 0xFF)
}

internal fun isAllowedPeer(remoteIp: String?, allowedHost: Inet4Address): Boolean {
    if (remoteIp.isNullOrBlank()) return false
    var normalized = remoteIp.trim().removePrefix("/")
    if (normalized.startsWith("::ffff:", ignoreCase = true)) {
        normalized = normalized.substring(7)
    }
    val parsed = parseIpv4Address(normalized) ?: return false
    return parsed.address.contentEquals(allowedHost.address)
}

internal fun normalizeRelayMime(mime: String, artwork: Boolean): String {
    val base = mime.substringBefore(';').trim().lowercase(Locale.US)
    if (MIME_REGEX.matches(base)) return base
    return if (artwork) "image/jpeg" else "application/octet-stream"
}

internal fun extensionForMime(mime: String, artwork: Boolean): String {
    val normalized = normalizeRelayMime(mime, artwork)
    return when (normalized) {
        "audio/mpeg", "audio/mp3", "audio/x-mpeg", "audio/mpeg3" -> "mp3"
        "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm" -> "m4a"
        "audio/x-m4b", "audio/m4b" -> "m4b"
        "audio/aac", "audio/aacp", "audio/x-aac" -> "aac"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/ogg", "application/ogg", "audio/vorbis" -> "ogg"
        "audio/opus" -> "opus"
        "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/l16" -> "wav"
        "audio/x-ms-wma", "audio/wma" -> "wma"
        "audio/aiff", "audio/x-aiff" -> "aiff"
        "audio/webm" -> "webm"
        "audio/3gpp" -> "3gp"
        "audio/amr" -> "amr"
        "audio/x-matroska", "audio/matroska", "audio/mka" -> "mka"
        "image/jpeg", "image/jpg", "image/pjpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/avif" -> "avif"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        else -> "bin"
    }
}

internal fun dlnaTransferMode(artwork: Boolean): String =
    if (artwork) "Interactive" else "Streaming"

internal fun dlnaContentFeatures(artwork: Boolean, seekable: Boolean): String {
    val op = if (seekable) "01" else "00"
    val flags = when {
        artwork -> "00D00000000000000000000000000000"
        seekable -> "01700000000000000000000000000000"
        else -> "01500000000000000000000000000000"
    }
    return "DLNA.ORG_OP=$op;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=$flags"
}

internal fun extractTotalLength(
    openedLength: Long,
    responseHeaders: Map<String, List<String>>,
    isPartialRequest: Boolean,
): Long {
    val contentRange = findHeaderValue(responseHeaders, "content-range")
    if (contentRange != null) {
        val total = contentRange.substringAfter('/', "").trim()
        val parsed = total.toLongOrNull()
        if (parsed != null && parsed >= 0L) return parsed
    }
    if (!isPartialRequest) {
        if (openedLength > 0L) return openedLength
        val contentLength = findHeaderValue(responseHeaders, "content-length")
            ?.trim()
            ?.toLongOrNull()
        if (contentLength != null && contentLength >= 0L) return contentLength
        if (openedLength == 0L && responseHeaders.isEmpty()) return 0L
    }
    return C.LENGTH_UNSET.toLong()
}

private fun findHeaderValue(headers: Map<String, List<String>>, name: String): String? {
    for ((key, values) in headers) {
        if (name.equals(key, ignoreCase = true)) {
            return values.firstOrNull { it.isNotBlank() }
        }
    }
    return null
}

internal fun constantTimeEquals(expected: String, actual: String): Boolean =
    MessageDigest.isEqual(
        expected.toByteArray(Charsets.UTF_8),
        actual.toByteArray(Charsets.UTF_8),
    )

internal fun generateOpaqueToken(random: SecureRandom): String {
    val bytes = ByteArray(TOKEN_BYTES)
    random.nextBytes(bytes)
    val chars = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val value = bytes[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[value ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[value and 0x0F]
    }
    return String(chars)
}
