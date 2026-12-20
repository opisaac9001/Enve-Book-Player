package com.enve.app.playback.upnp

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object Didl {
    private const val DLNA_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    private val MIME = Regex("^[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*$")

    fun isMimeType(value: String): Boolean = MIME.matches(value)

    fun metadata(
        url: String,
        mime: String,
        title: String,
        author: String,
        artworkUrl: String?,
        durationMs: Long,
    ): String = buildString {
        append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
        append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
        append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
        append("<item id=\"1\" parentID=\"0\" restricted=\"1\">")
        element("dc:title", title)
        if (author.isNotBlank()) {
            element("dc:creator", author)
            element("upnp:artist", author)
        }
        artworkUrl?.takeIf { it.toHttpUrlOrNull() != null }?.let { element("upnp:albumArtURI", it) }
        element("upnp:class", "object.item.audioItem.musicTrack")
        append("<res protocolInfo=\"").append(UpnpXml.escape("http-get:*:$mime:$DLNA_FEATURES")).append('"')
        if (durationMs > 0) append(" duration=\"").append(formatUpnpDuration(durationMs)).append('"')
        append('>').append(UpnpXml.escape(url)).append("</res></item></DIDL-Lite>")
    }

    private fun StringBuilder.element(name: String, value: String) {
        append('<').append(name).append('>').append(UpnpXml.escape(value)).append("</").append(name).append('>')
    }
}

private val UPNP_TIME = Regex("^(\\d{1,6}):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,9}))?$")

internal fun formatUpnpTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
}

internal fun formatUpnpDuration(ms: Long): String =
    formatUpnpTime(ms) + String.format(Locale.ROOT, ".%03d", ms.coerceAtLeast(0) % 1000)

internal fun parseUpnpTime(value: String?): Long? {
    val match = value?.trim()?.let(UPNP_TIME::matchEntire) ?: return null
    val (hours, minutes, seconds, fraction) = match.destructured
    if (minutes.toInt() > 59 || seconds.toInt() > 59) return null
    val millis = fraction.take(3).padEnd(3, '0').toLong()
    return ((hours.toLong() * 60 + minutes.toLong()) * 60 + seconds.toLong()) * 1000 + millis
}
