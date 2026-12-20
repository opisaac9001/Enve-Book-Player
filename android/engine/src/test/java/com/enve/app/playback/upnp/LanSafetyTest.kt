package com.enve.app.playback.upnp

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSafetyTest {
    @Test
    fun acceptsPrivateIpv4Ranges() {
        listOf("10.0.0.5", "172.16.1.1", "172.31.255.254", "192.168.1.20", "169.254.10.3").forEach {
            assertTrue(it, isLanIpv4(it))
        }
    }

    @Test
    fun rejectsPublicLoopbackAndHostnames() {
        listOf("8.8.8.8", "127.0.0.1", "172.32.0.1", "192.169.0.1", "0.0.0.0", "010.0.0.1", "sonos.local", "::1")
            .forEach { assertFalse(it, isLanIpv4(it)) }
    }

    @Test
    fun lanUrlRequiresSameHostPlainHttpAndNoCredentials() {
        val host = "192.168.1.20"
        assertEquals(host, lanHttpUrl("http://192.168.1.20:1400/xml/device_description.xml", host)?.host)
        assertNull(lanHttpUrl("http://192.168.1.21:1400/xml/device_description.xml", host))
        assertNull(lanHttpUrl("https://192.168.1.20/desc.xml", host))
        assertNull(lanHttpUrl("http://user:pass@192.168.1.20/desc.xml", host))
        assertNull(lanHttpUrl("http://8.8.8.8/desc.xml", "8.8.8.8"))
        assertNull(lanHttpUrl("file:///etc/hosts", host))
    }

    @Test
    fun resolvedControlUrlsStayOnDescriptionHost() {
        val base = "http://192.168.1.20:1400/xml/device_description.xml".toHttpUrl()
        assertEquals(
            "http://192.168.1.20:1400/MediaRenderer/AVTransport/Control",
            resolveLanUrl(base, "/MediaRenderer/AVTransport/Control").toString(),
        )
        assertNull(resolveLanUrl(base, "http://192.168.1.99/control"))
        assertNull(resolveLanUrl(base, "//evil.example/control"))
    }

    @Test
    fun ssdpLocationMustMatchSourceAndRenderer() {
        val response = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "Location: http://192.168.1.20:1400/xml/device_description.xml\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
            "USN: uuid:RINCON_000E58A0000001400::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        assertEquals(
            "http://192.168.1.20:1400/xml/device_description.xml",
            Ssdp.location(response, "192.168.1.20").toString(),
        )
        assertNull(Ssdp.location(response, "192.168.1.30"))
        assertNull(Ssdp.location(response.replace("MediaRenderer", "MediaServer"), "192.168.1.20"))
        assertNull(Ssdp.location(response.replace("200 OK", "404 Not Found"), "192.168.1.20"))
        assertNull(Ssdp.location(response.replace("192.168.1.20", "8.8.8.8"), "8.8.8.8"))
    }

    @Test
    fun searchRequestTargetsMediaRenderers() {
        val request = String(Ssdp.searchRequest, Charsets.US_ASCII)
        assertTrue(request.startsWith("M-SEARCH * HTTP/1.1\r\n"))
        assertTrue(request.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n"))
        assertTrue(request.endsWith("\r\n\r\n"))
    }

    @Test(expected = UpnpException::class)
    fun xmlRejectsDoctype() {
        UpnpXml.parse(
            """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><r>&x;</r>""",
        )
    }
}
