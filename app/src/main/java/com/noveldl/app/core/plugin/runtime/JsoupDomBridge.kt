package com.noveldl.app.core.plugin.runtime

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.IdentityHashMap
import java.util.LinkedHashSet

@Serializable
internal data class DomBridgeRequest(
    val op: String,
    val docId: Int = 0,
    val ids: List<Int> = emptyList(),
    val html: String? = null,
    val xmlMode: Boolean = false,
    val selector: String? = null,
    val name: String? = null,
    val value: String? = null,
)

@Serializable
internal data class DomElementDescriptor(
    val id: Int,
    val tagName: String,
    val attribs: Map<String, String>,
)

@Serializable
internal data class DomBridgeResponse(
    val docId: Int? = null,
    val ids: List<Int>? = null,
    val elements: List<DomElementDescriptor>? = null,
    val text: String? = null,
    val bool: Boolean? = null,
    val intVal: Int? = null,
    val attrs: Map<String, String>? = null,
    val found: Boolean = false,
)

/**
 * Jsoup-backed DOM store bridged into QuickJS to power LNReader's `cheerio`
 * and `htmlparser2` HTML entity decoding.
 *
 * One instance lives per [PluginSession] and is cleared when the session closes.
 */
internal class JsoupDomBridge(
    json: Json,
) {
    private val bridgeJson = Json(json) { encodeDefaults = true }
    private var nextId = 1
    private val documents = HashMap<Int, Document>()
    private val elementsById = HashMap<Int, Element>()
    private val idByElement = IdentityHashMap<Element, Int>()

    fun handle(requestJson: String): String {
        val req = bridgeJson.decodeFromString<DomBridgeRequest>(requestJson)
        val response = when (req.op) {
            "parse" -> handleParse(req.html.orEmpty(), req.xmlMode)
            "parseFragment" -> handleParseFragment(req.docId, req.html.orEmpty())
            "select" -> handleSelect(req.docId, req.selector.orEmpty(), req.ids)
            "find" -> handleFind(req.ids, req.selector.orEmpty())
            "descriptors" -> handleDescriptors(req.ids)
            "text" -> handleText(req.ids)
            "setText" -> handleSetText(req.ids, req.value.orEmpty())
            "html" -> handleHtml(req.ids)
            "outerHtml" -> handleOuterHtml(req.docId, req.ids)
            "setHtml" -> handleSetHtml(req.ids, req.html.orEmpty())
            "attr" -> handleGetAttr(req.ids, req.name.orEmpty())
            "allAttrs" -> handleAllAttrs(req.ids)
            "setAttr" -> handleSetAttr(req.ids, req.name.orEmpty(), req.value)
            "removeAttr" -> handleRemoveAttr(req.ids, req.name.orEmpty())
            "hasClass" -> handleHasClass(req.ids, req.name.orEmpty())
            "addClass" -> handleAddClass(req.ids, req.name.orEmpty())
            "removeClass" -> handleRemoveClass(req.ids, req.name)
            "is" -> handleIs(req.ids, req.selector.orEmpty())
            "index" -> handleIndex(req.ids)
            "children" -> handleChildren(req.ids, req.selector)
            "parent" -> handleParent(req.ids, req.selector)
            "parents" -> handleParents(req.ids, req.selector)
            "closest" -> handleClosest(req.ids, req.selector.orEmpty())
            "next" -> handleSibling(req.ids, next = true, all = false, selector = req.selector)
            "nextAll" -> handleSibling(req.ids, next = true, all = true, selector = req.selector)
            "prev" -> handleSibling(req.ids, next = false, all = false, selector = req.selector)
            "prevAll" -> handleSibling(req.ids, next = false, all = true, selector = req.selector)
            "siblings" -> handleSiblings(req.ids, req.selector)
            "filter" -> handleFilter(req.ids, req.selector.orEmpty(), invert = false)
            "not" -> handleFilter(req.ids, req.selector.orEmpty(), invert = true)
            "has" -> handleHas(req.ids, req.selector.orEmpty())
            "remove" -> handleRemove(req.ids, req.selector)
            "empty" -> handleEmpty(req.ids)
            "append" -> handleInsert(req.ids, req.html.orEmpty(), InsertMode.APPEND)
            "prepend" -> handleInsert(req.ids, req.html.orEmpty(), InsertMode.PREPEND)
            "after" -> handleInsert(req.ids, req.html.orEmpty(), InsertMode.AFTER)
            "before" -> handleInsert(req.ids, req.html.orEmpty(), InsertMode.BEFORE)
            "replaceWith" -> handleReplaceWith(req.ids, req.html.orEmpty())
            "clone" -> handleClone(req.ids)
            "root" -> handleRoot(req.docId)
            else -> throw IllegalArgumentException("Unknown DOM operation: ${req.op}")
        }
        return bridgeJson.encodeToString(response)
    }

    fun unescapeEntities(raw: String): String =
        Parser.unescapeEntities(raw, false)

    fun clear() {
        documents.clear()
        elementsById.clear()
        idByElement.clear()
    }

    private fun handleParse(html: String, xmlMode: Boolean): DomBridgeResponse {
        val doc = if (xmlMode) {
            Jsoup.parse(html, "", Parser.xmlParser())
        } else {
            Jsoup.parse(html)
        }
        doc.outputSettings().prettyPrint(false)
        val docId = registerElement(doc)
        documents[docId] = doc
        return DomBridgeResponse(docId = docId, ids = listOf(docId))
    }

    private fun handleParseFragment(docId: Int, html: String): DomBridgeResponse {
        val fragmentDoc = Jsoup.parseBodyFragment(html)
        fragmentDoc.outputSettings().prettyPrint(false)
        val bodyChildren = fragmentDoc.body().children()
        val ids = bodyChildren.map { registerElement(it) }
        return DomBridgeResponse(docId = docId, ids = ids)
    }

    private fun handleSelect(
        docId: Int,
        rawSelector: String,
        contextIds: List<Int>,
    ): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(ids = emptyList())

        val roots: List<Element> = if (contextIds.isNotEmpty()) {
            contextIds.mapNotNull { elementsById[it] }
        } else {
            listOfNotNull(documents[docId])
        }
        val matched = LinkedHashSet<Element>()
        for (root in roots) {
            safeSelect(root, selector).forEach { matched.add(it) }
        }
        return DomBridgeResponse(ids = matched.map { registerElement(it) })
    }

    private fun handleFind(ids: List<Int>, rawSelector: String): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(ids = emptyList())
        val matched = LinkedHashSet<Element>()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            safeSelect(el, selector).forEach { candidate ->
                if (candidate !== el) {
                    matched.add(candidate)
                }
            }
        }
        return DomBridgeResponse(ids = matched.map { registerElement(it) })
    }

    private fun handleDescriptors(ids: List<Int>): DomBridgeResponse {
        val list = ids.mapNotNull { id ->
            val el = elementsById[id] ?: return@mapNotNull null
            val attrs = LinkedHashMap<String, String>()
            for (attr in el.attributes()) {
                attrs[attr.key] = attr.value
            }
            DomElementDescriptor(
                id = id,
                tagName = el.tagName(),
                attribs = attrs,
            )
        }
        return DomBridgeResponse(elements = list)
    }

    private fun handleText(ids: List<Int>): DomBridgeResponse {
        val sb = StringBuilder()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            sb.append(el.text())
        }
        return DomBridgeResponse(text = sb.toString())
    }

    private fun handleSetText(ids: List<Int>, value: String): DomBridgeResponse {
        for (id in ids) {
            elementsById[id]?.text(value)
        }
        return DomBridgeResponse()
    }

    private fun handleHtml(ids: List<Int>): DomBridgeResponse {
        val first = ids.firstOrNull()?.let { elementsById[it] }
            ?: return DomBridgeResponse(text = null, found = false)
        return DomBridgeResponse(text = first.html(), found = true)
    }

    private fun handleOuterHtml(docId: Int, ids: List<Int>): DomBridgeResponse {
        val targets = if (ids.isEmpty()) {
            listOfNotNull(documents[docId])
        } else {
            ids.mapNotNull { elementsById[it] }
        }
        val joined = targets.joinToString(separator = "") { el ->
            if (el is Document) el.html() else el.outerHtml()
        }
        return DomBridgeResponse(text = joined)
    }

    private fun handleSetHtml(ids: List<Int>, html: String): DomBridgeResponse {
        for (id in ids) {
            elementsById[id]?.html(html)
        }
        return DomBridgeResponse()
    }

    private fun handleGetAttr(ids: List<Int>, name: String): DomBridgeResponse {
        val first = ids.firstOrNull()?.let { elementsById[it] }
            ?: return DomBridgeResponse(text = null, found = false)
        if (!first.hasAttr(name)) {
            return DomBridgeResponse(text = null, found = false)
        }
        return DomBridgeResponse(text = first.attr(name), found = true)
    }

    private fun handleAllAttrs(ids: List<Int>): DomBridgeResponse {
        val first = ids.firstOrNull()?.let { elementsById[it] }
            ?: return DomBridgeResponse(attrs = emptyMap())
        val map = LinkedHashMap<String, String>()
        for (attr in first.attributes()) {
            map[attr.key] = attr.value
        }
        return DomBridgeResponse(attrs = map)
    }

    private fun handleSetAttr(ids: List<Int>, name: String, value: String?): DomBridgeResponse {
        for (id in ids) {
            val el = elementsById[id] ?: continue
            if (value == null) {
                el.removeAttr(name)
            } else {
                el.attr(name, value)
            }
        }
        return DomBridgeResponse()
    }

    private fun handleRemoveAttr(ids: List<Int>, name: String): DomBridgeResponse {
        for (id in ids) {
            elementsById[id]?.removeAttr(name)
        }
        return DomBridgeResponse()
    }

    private fun handleHasClass(ids: List<Int>, className: String): DomBridgeResponse {
        val matched = ids.any { id -> elementsById[id]?.hasClass(className) == true }
        return DomBridgeResponse(bool = matched)
    }

    private fun handleAddClass(ids: List<Int>, classNames: String): DomBridgeResponse {
        val tokens = classNames.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        for (id in ids) {
            val el = elementsById[id] ?: continue
            tokens.forEach { el.addClass(it) }
        }
        return DomBridgeResponse()
    }

    private fun handleRemoveClass(ids: List<Int>, classNames: String?): DomBridgeResponse {
        val tokens = classNames?.split(WHITESPACE_REGEX)?.filter { it.isNotBlank() }.orEmpty()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            if (tokens.isEmpty()) {
                el.removeAttr("class")
            } else {
                tokens.forEach { el.removeClass(it) }
            }
        }
        return DomBridgeResponse()
    }

    private fun handleIs(ids: List<Int>, rawSelector: String): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(bool = false)
        val matched = ids.any { id ->
            val el = elementsById[id] ?: return@any false
            safeIs(el, selector)
        }
        return DomBridgeResponse(bool = matched)
    }

    private fun handleIndex(ids: List<Int>): DomBridgeResponse {
        val first = ids.firstOrNull()?.let { elementsById[it] }
            ?: return DomBridgeResponse(intVal = -1)
        return DomBridgeResponse(intVal = first.elementSiblingIndex())
    }

    private fun handleChildren(ids: List<Int>, rawSelector: String?): DomBridgeResponse {
        val selector = rawSelector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            for (child in el.children()) {
                if (selector == null || safeIs(child, selector)) {
                    result.add(child)
                }
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleParent(ids: List<Int>, rawSelector: String?): DomBridgeResponse {
        val selector = rawSelector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            val parent = elementsById[id]?.parent() ?: continue
            if (parent.tagName() == "#root") continue
            if (selector == null || safeIs(parent, selector)) {
                result.add(parent)
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleParents(ids: List<Int>, rawSelector: String?): DomBridgeResponse {
        val selector = rawSelector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            for (ancestor in el.parents()) {
                if (ancestor.tagName() == "#root") continue
                if (selector == null || safeIs(ancestor, selector)) {
                    result.add(ancestor)
                }
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleClosest(ids: List<Int>, rawSelector: String): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(ids = emptyList())
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            var cursor = elementsById[id]
            while (cursor != null && cursor.tagName() != "#root") {
                if (safeIs(cursor, selector)) {
                    result.add(cursor)
                    break
                }
                cursor = cursor.parent()
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleSibling(
        ids: List<Int>,
        next: Boolean,
        all: Boolean,
        selector: String?,
    ): DomBridgeResponse {
        val normalized = selector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            var cursor = elementsById[id]?.let { if (next) it.nextElementSibling() else it.previousElementSibling() }
            while (cursor != null) {
                if (normalized == null || safeIs(cursor, normalized)) {
                    result.add(cursor)
                }
                if (!all) break
                cursor = if (next) cursor.nextElementSibling() else cursor.previousElementSibling()
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleSiblings(ids: List<Int>, rawSelector: String?): DomBridgeResponse {
        val selector = rawSelector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        val result = LinkedHashSet<Element>()
        for (id in ids) {
            val el = elementsById[id] ?: continue
            for (sibling in el.siblingElements()) {
                if (selector == null || safeIs(sibling, selector)) {
                    result.add(sibling)
                }
            }
        }
        return DomBridgeResponse(ids = result.map { registerElement(it) })
    }

    private fun handleFilter(ids: List<Int>, rawSelector: String, invert: Boolean): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(ids = if (invert) ids else emptyList())
        val matched = ids.filter { id ->
            val el = elementsById[id] ?: return@filter false
            val matches = safeIs(el, selector)
            if (invert) !matches else matches
        }
        return DomBridgeResponse(ids = matched)
    }

    private fun handleHas(ids: List<Int>, rawSelector: String): DomBridgeResponse {
        val selector = normalizeSelector(rawSelector)
        if (selector.isBlank()) return DomBridgeResponse(ids = emptyList())
        val matched = ids.filter { id ->
            val el = elementsById[id] ?: return@filter false
            safeSelect(el, selector).any { it !== el }
        }
        return DomBridgeResponse(ids = matched)
    }

    private fun handleRemove(ids: List<Int>, rawSelector: String?): DomBridgeResponse {
        val selector = rawSelector?.let(::normalizeSelector)?.takeIf { it.isNotBlank() }
        for (id in ids) {
            val el = elementsById[id] ?: continue
            if (selector == null || safeIs(el, selector)) {
                if (el.parent() != null) {
                    el.remove()
                }
            }
        }
        return DomBridgeResponse()
    }

    private fun handleEmpty(ids: List<Int>): DomBridgeResponse {
        for (id in ids) {
            elementsById[id]?.empty()
        }
        return DomBridgeResponse()
    }

    private enum class InsertMode { APPEND, PREPEND, AFTER, BEFORE }

    private fun handleInsert(ids: List<Int>, html: String, mode: InsertMode): DomBridgeResponse {
        for (id in ids) {
            val el = elementsById[id] ?: continue
            when (mode) {
                InsertMode.APPEND -> el.append(html)
                InsertMode.PREPEND -> el.prepend(html)
                InsertMode.AFTER -> if (el.parent() != null) el.after(html)
                InsertMode.BEFORE -> if (el.parent() != null) el.before(html)
            }
        }
        return DomBridgeResponse()
    }

    private fun handleReplaceWith(ids: List<Int>, html: String): DomBridgeResponse {
        for (id in ids) {
            val el = elementsById[id] ?: continue
            if (el.parent() != null) {
                el.before(html)
                el.remove()
            }
        }
        return DomBridgeResponse()
    }

    private fun handleClone(ids: List<Int>): DomBridgeResponse {
        val cloned = ids.mapNotNull { id ->
            elementsById[id]?.clone()?.let { registerElement(it) }
        }
        return DomBridgeResponse(ids = cloned)
    }

    private fun handleRoot(docId: Int): DomBridgeResponse {
        val doc = documents[docId] ?: return DomBridgeResponse(ids = emptyList())
        return DomBridgeResponse(ids = listOf(registerElement(doc)))
    }

    private fun registerElement(element: Element): Int {
        val existing = idByElement[element]
        if (existing != null) return existing
        val id = nextId++
        elementsById[id] = element
        idByElement[element] = id
        return id
    }

    private fun safeSelect(root: Element, selector: String): List<Element> {
        if (selector.endsWith(":last")) {
            val base = selector.removeSuffix(":last").ifBlank { "*" }
            val all = safeSelect(root, base)
            return listOfNotNull(all.lastOrNull())
        }
        return runCatching { root.select(selector).toList() }
            .getOrDefault(emptyList())
    }

    private fun safeIs(element: Element, selector: String): Boolean =
        runCatching { element.`is`(selector) }.getOrDefault(false)

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val FIRST_PSEUDO_REGEX = Regex(":first(?![-a-zA-Z0-9_])")
        private val LAST_PSEUDO_REGEX = Regex(":last(?![-a-zA-Z0-9_])")

        /**
         * Translates common jQuery/Cheerio pseudo-selectors that differ slightly from
         * Jsoup's CSS selector engine.
         */
        internal fun normalizeSelector(raw: String): String {
            var s = raw.trim()
            if (s.isEmpty()) return s
            s = FIRST_PSEUDO_REGEX.replace(s, ":first-of-type")
            // Keep trailing :last handled in safeSelect; replace mid-selector :last with :last-of-type
            if (!s.endsWith(":last")) {
                s = LAST_PSEUDO_REGEX.replace(s, ":last-of-type")
            }
            return s
        }
    }
}
