package com.enve.app.playback.upnp

import java.util.Locale
import okhttp3.HttpUrl

internal object Ssdp {
    const val ADDRESS = "239.255.255.250"
    const val PORT = 1900
    const val MAX_PACKET_BYTES = 2048
    private const val RENDERER_PREFIX = "urn:schemas-upnp-org:device:MediaRenderer:"
    private const val SEARCH_TARGET = "${RENDERER_PREFIX}1"
    private val STATUS_OK = Regex("^HTTP/1\\.[01] 200\\b.*")

    val searchRequest: ByteArray = listOf(
        "M-SEARCH * HTTP/1.1",
        "HOST: $ADDRESS:$PORT",
        "MAN: \"ssdp:discover\"",
        "MX: 2",
        "ST: $SEARCH_TARGET",
        "",
        "",
    ).joinToString("\r\n").toByteArray(Charsets.US_ASCII)

    fun location(packet: String, sourceHost: String): HttpUrl? {
        val lines = packet.lineSequence().map { it.trimEnd('\r') }.toList()
        if (lines.firstOrNull()?.trim()?.matches(STATUS_OK) != true) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().uppercase(Locale.ROOT) to line.substring(colon + 1).trim()
        }.toMap()
        if (headers["ST"]?.startsWith(RENDERER_PREFIX) != true) return null
        return headers["LOCATION"]?.let { lanHttpUrl(it, sourceHost) }
    }
}
