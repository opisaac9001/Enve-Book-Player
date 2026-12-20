package com.enve.app.playback.upnp

import okhttp3.HttpUrl
import org.w3c.dom.Element

internal data class ServiceEndpoint(val type: String, val controlUrl: HttpUrl)

internal data class DeviceDescription(
    val udn: String,
    val name: String,
    val model: String?,
    val host: String,
    val avTransport: ServiceEndpoint?,
    val renderingControl: ServiceEndpoint?,
    val groupRenderingControl: ServiceEndpoint?,
    val zoneGroupTopology: ServiceEndpoint?,
) {
    val sonos: Boolean get() = zoneGroupTopology != null

    fun speaker(id: String = udn, name: String = this.name): Speaker? {
        val transport = avTransport ?: return null
        val defaults = Speaker(id = id, name = name, host = host, sonos = sonos)
        return defaults.copy(
            model = model,
            avTransportUrl = transport.controlUrl.toString(),
            avTransportType = transport.type,
            renderingControlUrl = renderingControl?.controlUrl?.toString(),
            renderingControlType = renderingControl?.type ?: defaults.renderingControlType,
            groupRenderingControlUrl = groupRenderingControl?.controlUrl?.toString(),
            groupRenderingControlType = groupRenderingControl?.type ?: defaults.groupRenderingControlType,
        )
    }

    companion object {
        private const val RENDERER_PREFIX = "urn:schemas-upnp-org:device:MediaRenderer:"

        fun parse(xml: String, location: HttpUrl): DeviceDescription? {
            val root = UpnpXml.parse(xml)
            if (root.name != "root") return null
            val base = root.childText("URLBase")?.let { lanHttpUrl(it, location.host) } ?: location
            val rootDevice = root.child("device") ?: return null
            val devices = listOf(rootDevice) + rootDevice.descendants("device")
            val renderer = devices.firstOrNull { it.childText("deviceType")?.startsWith(RENDERER_PREFIX) == true }
                ?: return null
            val rendererServices = services(renderer, base)
            val allServices = devices.flatMap { services(it, base) }
            val udn = rootDevice.childText("UDN")?.removePrefix("uuid:") ?: return null
            return DeviceDescription(
                udn = udn,
                name = renderer.childText("friendlyName") ?: rootDevice.childText("friendlyName") ?: location.host,
                model = renderer.childText("modelName") ?: rootDevice.childText("modelName"),
                host = location.host,
                avTransport = rendererServices.ofType("AVTransport"),
                renderingControl = rendererServices.ofType("RenderingControl"),
                groupRenderingControl = rendererServices.ofType("GroupRenderingControl"),
                zoneGroupTopology = allServices.ofType("ZoneGroupTopology"),
            )
        }

        private fun services(device: Element, base: HttpUrl): List<ServiceEndpoint> =
            device.child("serviceList")?.children("service").orEmpty().mapNotNull { service ->
                val type = service.childText("serviceType") ?: return@mapNotNull null
                val control = service.childText("controlURL")?.let { resolveLanUrl(base, it) }
                    ?: return@mapNotNull null
                ServiceEndpoint(type, control)
            }

        private fun List<ServiceEndpoint>.ofType(name: String): ServiceEndpoint? =
            firstOrNull { it.type.substringBeforeLast(':').endsWith(":service:$name") }
    }
}
