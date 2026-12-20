package com.enve.app.playback.upnp

import java.io.IOException

data class Speaker(
    val id: String,
    val name: String,
    val host: String,
    val sonos: Boolean,
    val networkHandle: Long? = null,
    val model: String? = null,
    val avTransportUrl: String? = null,
    val avTransportType: String = "urn:schemas-upnp-org:service:AVTransport:1",
    val renderingControlUrl: String? = null,
    val renderingControlType: String = "urn:schemas-upnp-org:service:RenderingControl:1",
    val groupRenderingControlUrl: String? = null,
    val groupRenderingControlType: String = "urn:schemas-upnp-org:service:GroupRenderingControl:1",
)

data class SpeakerStatus(
    val state: String,
    val uri: String?,
    val positionMs: Long?,
    val durationMs: Long?,
)

class UpnpException(message: String, val code: Int? = null) : IOException(message)
