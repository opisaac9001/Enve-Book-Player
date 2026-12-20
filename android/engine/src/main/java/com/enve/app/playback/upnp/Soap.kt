package com.enve.app.playback.upnp

internal object Soap {
    private const val MAX_DESCRIPTION_CHARS = 120
    private val ACTION_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*$")

    fun envelope(serviceType: String, action: String, arguments: List<Pair<String, String>>): String {
        require(ACTION_NAME.matches(action) && arguments.all { ACTION_NAME.matches(it.first) })
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
            append("<u:").append(action).append(" xmlns:u=\"").append(UpnpXml.escape(serviceType)).append("\">")
            arguments.forEach { (name, value) ->
                append('<').append(name).append('>').append(UpnpXml.escape(value)).append("</").append(name).append('>')
            }
            append("</u:").append(action).append("></s:Body></s:Envelope>")
        }
    }

    fun response(xml: String, action: String): Map<String, String> {
        val result = UpnpXml.parse(xml).child("Body")?.child("${action}Response")
            ?: throw UpnpException("Malformed $action response")
        return result.childElements().associate { it.name to it.textContent.orEmpty() }
    }

    fun fault(xml: String, action: String): UpnpException? {
        val error = try {
            UpnpXml.parse(xml).descendants("UPnPError").firstOrNull()
        } catch (_: Exception) {
            null
        } ?: return null
        val code = error.childText("errorCode")?.toIntOrNull()
        val description = error.childText("errorDescription")?.take(MAX_DESCRIPTION_CHARS)
        return UpnpException(listOfNotNull("$action failed with UPnP error ${code ?: "unknown"}", description).joinToString(": "), code)
    }
}
