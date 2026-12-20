package com.enve.app.playback.upnp

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val OCTET = "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)"
private val IPV4 = Regex("^$OCTET\\.$OCTET\\.$OCTET\\.$OCTET$")

internal fun isLanIpv4(host: String): Boolean {
    val octets = IPV4.matchEntire(host)?.groupValues?.drop(1)?.map(String::toInt) ?: return false
    val (a, b, c) = octets
    return a == 10 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 169 && b == 254 && c in 1..254)
}

internal fun lanHttpUrl(raw: String, host: String): HttpUrl? {
    val url = raw.trim().toHttpUrlOrNull() ?: return null
    val safe = url.scheme == "http" &&
        url.host == host &&
        isLanIpv4(host) &&
        url.username.isEmpty() &&
        url.password.isEmpty()
    return url.takeIf { safe }
}

internal fun resolveLanUrl(base: HttpUrl, reference: String): HttpUrl? =
    base.resolve(reference.trim())?.let { lanHttpUrl(it.toString(), base.host) }
