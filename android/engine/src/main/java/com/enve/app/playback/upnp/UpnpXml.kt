package com.enve.app.playback.upnp

import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException

internal object UpnpXml {
    private val hardeningFeatures = listOf(
        XMLConstants.FEATURE_SECURE_PROCESSING to true,
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
    )

    private val silentErrors = object : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException) = throw exception
        override fun fatalError(exception: SAXParseException) = throw exception
    }

    fun parse(xml: String): Element {
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            throw UpnpException("XML declarations are not accepted")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }
        hardeningFeatures.forEach { (feature, enabled) ->
            try {
                factory.setFeature(feature, enabled)
            } catch (_: ParserConfigurationException) {
            }
        }
        val builder = factory.newDocumentBuilder().apply { setErrorHandler(silentErrors) }
        return builder.parse(InputSource(StringReader(xml))).documentElement
    }

    fun escape(text: String): String = buildString(text.length) {
        text.forEach { c ->
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c == '\'' -> append("&apos;")
                c == '\t' || c == '\n' || c == '\r' -> append(c)
                c < ' ' || c == '￾' || c == '￿' -> Unit
                else -> append(c)
            }
        }
    }
}

internal val Element.name: String get() = localName ?: nodeName.substringAfter(':')

internal fun Element.childElements(): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
}

internal fun Element.child(name: String): Element? = childElements().firstOrNull { it.name == name }

internal fun Element.children(name: String): List<Element> = childElements().filter { it.name == name }

internal fun Element.childText(name: String): String? =
    child(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

internal fun Element.descendants(name: String): List<Element> {
    val found = mutableListOf<Element>()
    val pending = ArrayDeque(childElements())
    while (pending.isNotEmpty()) {
        val element = pending.removeFirst()
        if (element.name == name) found += element
        pending.addAll(element.childElements())
    }
    return found
}
