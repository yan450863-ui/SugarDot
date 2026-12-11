package io.github.jackwener.dsh.feature.sessiondetails

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

internal object SvgPreviewDocument {
    private const val SVG_NAMESPACE = "http://www.w3.org/2000/svg"
    private const val MAX_DEPTH = 64
    private val activeElements = setOf("script", "foreignobject", "iframe", "object", "embed", "audio", "video",
        "animate", "animatemotion", "animatetransform", "set", "discard")
    private val cssImport = Regex("@import", RegexOption.IGNORE_CASE)
    private val cssUrl = Regex("url\\s*\\(([^)]*)", RegexOption.IGNORE_CASE)
    private val drawingElements = setOf("svg", "g", "rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "text", "tspan")
    private val drawingAttributes = setOf(
        "viewBox", "width", "height", "x", "y", "x1", "y1", "x2", "y2", "dx", "dy", "rx", "ry", "cx", "cy", "r", "d", "points",
        "fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-opacity", "stroke-linecap", "stroke-linejoin",
        "opacity", "transform", "font-size", "font-weight", "text-anchor", "dominant-baseline",
    )
    private val unsafeDrawingValue = Regex("url\\s*\\(|[:;\\\\]", RegexOption.IGNORE_CASE)

    fun sanitizeXml(svg: String, drawing: Boolean = false): String {
        require(svg.length <= if (drawing) 6_000 else 262_144) { "SVG exceeds the preview limit" }
        require(!Regex("<!\\s*(?:DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(svg)) {
            "SVG document declarations are not supported in preview"
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw SAXException("External SVG entities are disabled") }
            setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {
                override fun error(error: org.xml.sax.SAXParseException) { throw error }
                override fun fatalError(error: org.xml.sax.SAXParseException) { throw error }
            })
        }
        val document = builder.parse(InputSource(StringReader(svg)))
        val root = document.documentElement
        require(root.localName == "svg" && (root.namespaceURI.isNullOrEmpty() || root.namespaceURI == SVG_NAMESPACE)) {
            "The selected file is not SVG"
        }
        if (drawing) validateDrawing(root)
        val addNamespace = root.namespaceURI.isNullOrEmpty()
        val cleanedRoot = sanitize(root, addNamespace)
        if (addNamespace) cleanedRoot.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns", SVG_NAMESPACE)
        val output = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.METHOD, "xml")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            transform(DOMSource(cleanedRoot), StreamResult(output))
        }
        return output.toString()
    }

    private fun validateDrawing(root: Element) {
        var count = 0
        fun visit(element: Element, depth: Int) {
            require(depth <= 8 && ++count <= 96 && element.localName in drawingElements &&
                (element === root || element.localName != "svg") && element.prefix == null &&
                element.namespaceURI == root.namespaceURI) { "Unsupported drawing element" }
            for (index in 0 until element.attributes.length) {
                val attribute = element.attributes.item(index)
                if (element === root && attribute.nodeName == "xmlns" && attribute.nodeValue == SVG_NAMESPACE) continue
                require(attribute.namespaceURI == null && attribute.nodeName in drawingAttributes &&
                    attribute.nodeValue.length <= 960 && !unsafeDrawingValue.containsMatchIn(attribute.nodeValue)) {
                    "Unsupported drawing attribute"
                }
            }
            for (index in 0 until element.childNodes.length) {
                val child = element.childNodes.item(index)
                if (child is Element) visit(child, depth + 1)
                else require(child.nodeType == Node.TEXT_NODE || child.nodeType == Node.COMMENT_NODE) { "Unsupported drawing content" }
            }
        }
        visit(root, 0)
    }

    private fun sanitize(original: Element, addNamespace: Boolean, depth: Int = 0): Element {
        require(depth <= MAX_DEPTH) { "SVG nesting exceeds the preview limit" }
        val element = if (addNamespace && original.namespaceURI.isNullOrEmpty()) {
            val renamed = original.ownerDocument.renameNode(original, SVG_NAMESPACE, original.tagName) as Element
            renamed.removeAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns")
            renamed
        } else original
        val attributes = (0 until element.attributes.length).map { element.attributes.item(it) }
        for (attribute in attributes) {
            val name = (attribute.localName ?: attribute.nodeName).lowercase()
            val value = attribute.nodeValue.trim()
            if (name.startsWith("on") || name == "base" || name == "src" ||
                name == "href" && !value.startsWith('#') || hasExternalCss(value)) {
                element.removeAttributeNode(attribute as org.w3c.dom.Attr)
            }
        }
        val children = (0 until element.childNodes.length).map { element.childNodes.item(it) }
        for (child in children) {
            if (child.nodeType == Node.PROCESSING_INSTRUCTION_NODE) element.removeChild(child)
            if (child !is Element) continue
            val name = (child.localName ?: child.tagName).lowercase()
            if (name in activeElements || (!child.namespaceURI.isNullOrEmpty() && child.namespaceURI != SVG_NAMESPACE) ||
                name == "style" && hasExternalCss(child.textContent)) {
                element.removeChild(child)
            } else sanitize(child, addNamespace, depth + 1)
        }
        return element
    }

    private fun hasExternalCss(value: String): Boolean = cssImport.containsMatchIn(value) ||
        cssUrl.findAll(value).any { !it.groupValues[1].trim().trimStart('\'', '"').startsWith('#') }
}
