package com.enve.app.playback.upnp

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpnpParsingTest {
    private val sonosLocation = "http://192.168.1.20:1400/xml/device_description.xml".toHttpUrl()

    private val sonosDescription = """
        <?xml version="1.0" encoding="utf-8"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <device>
            <deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>
            <friendlyName>192.168.1.20 - Sonos One</friendlyName>
            <modelName>Sonos One</modelName>
            <UDN>uuid:RINCON_A01400</UDN>
            <serviceList>
              <service>
                <serviceType>urn:schemas-upnp-org:service:ZoneGroupTopology:1</serviceType>
                <controlURL>/ZoneGroupTopology/Control</controlURL>
              </service>
            </serviceList>
            <deviceList>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <UDN>uuid:RINCON_A01400_MS</UDN>
              </device>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>Living Room</friendlyName>
                <UDN>uuid:RINCON_A01400_MR</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/MediaRenderer/RenderingControl/Control</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/MediaRenderer/AVTransport/Control</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:GroupRenderingControl:1</serviceType>
                    <controlURL>/MediaRenderer/GroupRenderingControl/Control</controlURL>
                  </service>
                </serviceList>
              </device>
            </deviceList>
          </device>
        </root>
    """.trimIndent()

    @Test
    fun parsesSonosDescriptionWithEmbeddedRenderer() {
        val device = DeviceDescription.parse(sonosDescription, sonosLocation)!!
        assertTrue(device.sonos)
        assertEquals("RINCON_A01400", device.udn)
        assertEquals("Sonos One", device.model)
        assertEquals("http://192.168.1.20:1400/MediaRenderer/AVTransport/Control", device.avTransport?.controlUrl.toString())
        assertEquals("urn:schemas-upnp-org:service:RenderingControl:1", device.renderingControl?.type)
        assertEquals(
            "http://192.168.1.20:1400/MediaRenderer/GroupRenderingControl/Control",
            device.groupRenderingControl?.controlUrl.toString(),
        )
        assertEquals("http://192.168.1.20:1400/ZoneGroupTopology/Control", device.zoneGroupTopology?.controlUrl.toString())
    }

    @Test
    fun parsesGenericRendererAndDropsForeignControlUrls() {
        val xml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <URLBase>http://10.0.0.9:49152/</URLBase>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>Kitchen Radio &amp; Co</friendlyName>
                <UDN>uuid:abc-123</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>upnp/control/avt</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>http://10.0.0.99/control/rc</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val device = DeviceDescription.parse(xml, "http://10.0.0.9:49152/desc.xml".toHttpUrl())!!
        assertFalse(device.sonos)
        assertEquals("Kitchen Radio & Co", device.name)
        assertEquals("http://10.0.0.9:49152/upnp/control/avt", device.avTransport?.controlUrl.toString())
        assertNull(device.renderingControl)
        val speaker = device.speaker()!!
        assertEquals("abc-123", speaker.id)
        assertEquals("10.0.0.9", speaker.host)
        assertNull(speaker.renderingControlUrl)
    }

    @Test
    fun ignoresDescriptionsWithoutRenderer() {
        val xml = """
            <root><device><deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType><UDN>uuid:x</UDN></device></root>
        """.trimIndent()
        assertNull(DeviceDescription.parse(xml, "http://10.0.0.9/desc.xml".toHttpUrl()))
    }

    @Test
    fun mapsZoneGroupsToCoordinatorsAndHidesSatellites() {
        val state = """
            <ZoneGroupState><ZoneGroups>
              <ZoneGroup Coordinator="RINCON_A01400" ID="RINCON_A01400:1">
                <ZoneGroupMember UUID="RINCON_A01400" ZoneName="Living Room" Location="http://192.168.1.20:1400/xml/device_description.xml">
                  <Satellite UUID="RINCON_S01400" ZoneName="Living Room" Invisible="1"/>
                </ZoneGroupMember>
                <ZoneGroupMember UUID="RINCON_SUB01400" ZoneName="Living Room" Invisible="1"/>
                <ZoneGroupMember UUID="RINCON_B01400" ZoneName="Kitchen"/>
              </ZoneGroup>
              <ZoneGroup Coordinator="RINCON_C01400" ID="RINCON_C01400:2">
                <ZoneGroupMember UUID="RINCON_C01400" ZoneName="Office"/>
              </ZoneGroup>
              <ZoneGroup Coordinator="RINCON_D01400" ID="RINCON_D01400:3">
                <ZoneGroupMember UUID="RINCON_D01400" ZoneName="BOOST" IsZoneBridge="1"/>
              </ZoneGroup>
              <ZoneGroup Coordinator="RINCON_E01400" ID="RINCON_E01400:4">
                <ZoneGroupMember UUID="RINCON_E01400" ZoneName="Bedroom Sub" Invisible="1"/>
              </ZoneGroup>
            </ZoneGroups><VanishedDevices/></ZoneGroupState>
        """.trimIndent()
        val groups = ZoneGroupTopology.parse(state)
        assertEquals(listOf("RINCON_A01400", "RINCON_C01400"), groups.map { it.coordinator })
        assertEquals(listOf("RINCON_A01400", "RINCON_B01400"), groups.first().members.map { it.uuid })

        val coordinator = DeviceDescription.parse(sonosDescription, sonosLocation)!!
        val speakers = ZoneGroupTopology.speakers(groups, mapOf(coordinator.udn to coordinator))
        assertEquals(1, speakers.size)
        val speaker = speakers.single()
        assertEquals("RINCON_A01400", speaker.id)
        assertEquals("Living Room + Kitchen", speaker.name)
        assertEquals("192.168.1.20", speaker.host)
        assertTrue(speaker.sonos)
        assertNotNull(speaker.groupRenderingControlUrl)
    }

    @Test
    fun parsesLegacyZoneGroupsRoot() {
        val state = """<ZoneGroups><ZoneGroup Coordinator="RINCON_A01400"><ZoneGroupMember UUID="RINCON_A01400" ZoneName="Den"/></ZoneGroup></ZoneGroups>"""
        assertEquals(listOf(ZoneGroup("RINCON_A01400", listOf(ZoneMember("RINCON_A01400", "Den")))), ZoneGroupTopology.parse(state))
    }

    @Test
    fun soapEnvelopeEscapesArgumentsAndParsesResponse() {
        val envelope = Soap.envelope(
            "urn:schemas-upnp-org:service:AVTransport:1",
            "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to "http://10.0.0.2:8080/a?b=1&c=<2>"),
        )
        assertTrue(envelope.contains("<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"))
        assertTrue(envelope.contains("<CurrentURI>http://10.0.0.2:8080/a?b=1&amp;c=&lt;2&gt;</CurrentURI>"))

        val response = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
            <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
            <Track>1</Track><TrackDuration>1:02:03</TrackDuration><TrackURI>http://10.0.0.2/a.mp3</TrackURI><RelTime>0:00:42.500</RelTime>
            </u:GetPositionInfoResponse></s:Body></s:Envelope>
        """.trimIndent()
        val values = Soap.response(response, "GetPositionInfo")
        assertEquals("http://10.0.0.2/a.mp3", values["TrackURI"])
        assertEquals(42_500L, parseUpnpTime(values["RelTime"]))
        assertEquals(3_723_000L, parseUpnpTime(values["TrackDuration"]))
    }

    @Test(expected = IllegalArgumentException::class)
    fun soapEnvelopeRejectsInjectedElementNames() {
        Soap.envelope("urn:x", "Play", listOf("Speed><evil" to "1"))
    }

    @Test
    fun parsesUpnpFault() {
        val fault = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>
            <faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>
            <UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError>
            </detail></s:Fault></s:Body></s:Envelope>
        """.trimIndent()
        val error = Soap.fault(fault, "Play")!!
        assertEquals(701, error.code)
        assertNull(Soap.fault("not xml", "Play"))
    }

    @Test
    fun didlEscapesMetadataOnceAndRoundTripsThroughSoap() {
        val didl = Didl.metadata(
            url = "http://10.0.0.2:8080/stream?id=1&part=2",
            mime = "audio/mp4",
            title = "Pride & <Prejudice>",
            author = "Jane \"Austen\"",
            artworkUrl = "javascript:alert(1)",
            durationMs = 3_723_456L,
        )
        assertTrue(didl.contains("<dc:title>Pride &amp; &lt;Prejudice&gt;</dc:title>"))
        assertTrue(didl.contains("<dc:creator>Jane &quot;Austen&quot;</dc:creator>"))
        assertTrue(didl.contains("duration=\"1:02:03.456\""))
        assertTrue(didl.contains("protocolInfo=\"http-get:*:audio/mp4:DLNA.ORG_OP=01;"))
        assertFalse(didl.contains("albumArtURI"))
        assertTrue(UpnpXml.parse(didl).descendants("res").single().textContent.endsWith("id=1&part=2"))

        val envelope = Soap.envelope("urn:x", "SetAVTransportURI", listOf("CurrentURIMetaData" to didl))
        val body = UpnpXml.parse(envelope).descendants("CurrentURIMetaData").single().textContent
        assertEquals(didl, body)
    }

    @Test
    fun didlIncludesHttpArtworkAndStripsControlCharacters() {
        val didl = Didl.metadata("http://10.0.0.2/a.mp3", "audio/mpeg", "A\u0001B", "", "http://10.0.0.2/cover.jpg", 0)
        assertTrue(didl.contains("<dc:title>AB</dc:title>"))
        assertTrue(didl.contains("<upnp:albumArtURI>http://10.0.0.2/cover.jpg</upnp:albumArtURI>"))
        assertFalse(didl.contains("dc:creator"))
        assertFalse(didl.contains("duration="))
    }

    @Test
    fun validatesMimeTypes() {
        assertTrue(Didl.isMimeType("audio/mpeg"))
        assertTrue(Didl.isMimeType("audio/x-m4b"))
        assertFalse(Didl.isMimeType("audio/mpeg:*"))
        assertFalse(Didl.isMimeType("audio"))
    }

    @Test
    fun formatsAndParsesUpnpTimes() {
        assertEquals("0:00:00", formatUpnpTime(-5))
        assertEquals("27:46:40", formatUpnpTime(100_000_000L))
        assertEquals(0L, parseUpnpTime("0:00:00"))
        assertEquals(1_500L, parseUpnpTime("00:00:01.5"))
        assertNull(parseUpnpTime("NOT_IMPLEMENTED"))
        assertNull(parseUpnpTime("0:61:00"))
        assertNull(parseUpnpTime(null))
    }
}
