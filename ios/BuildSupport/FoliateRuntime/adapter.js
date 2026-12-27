import { makeBook } from './foliate/view.js'
import { compare as compareCFI, collapse as collapseCFI } from './foliate/epubcfi.js'
import { EPUB } from './foliate/epub.js'
import { Overlayer } from './foliate/overlayer.js'
import { FootnoteHandler } from './foliate/footnotes.js'

const BRIDGE_VERSION = 2
const REQUIRED_CAPABILITIES = Object.freeze([
    'annotations',
    'autoScroll',
    'bionic',
    'externalLinks',
    'location',
    'navigation',
    'pageText',
    'preferences',
    'progressFlush',
    'search',
    'selection',
    'toc',
])
const params = new URLSearchParams(location.search)
const capability = params.get('capability') ?? ''
const handlerName = params.get('handler') ?? ''
const nativeHandler = globalThis.webkit?.messageHandlers?.[handlerName]
const XLINK_NAMESPACE = 'http://www.w3.org/1999/xlink'
const wideContentStates = new WeakMap()

let outgoingSequence = 0
let incomingSequence = 0
let view = null
let book = null
let prefetchChapter = null
let preferences = null
let lastPosition = null
let lastRelocationReason = null
let pendingRendererRelocationReason = null
let lastSelection = null
let lastVisibleRange = null
let autoScrollFrame = 0
let autoScrollSpeed = 0
let autoScrollPreviousTime = 0
let selectionTimer = 0
let initialized = false
let activeFootnote = null
let footnoteClosedAt = -Infinity
const ttsAnnotationKey = 'enve-tts-current'
const readAlongAnnotationKey = 'enve-readalong-current'
const readAlongWordAnnotationKey = 'enve-readalong-word'
// Overlayer -> drawn narration highlights (TTS and linked read-along), keyed by annotation key.
const narrationHighlights = new WeakMap()
let ttsLocatorJSON = null
let readAlongLocatorJSON = null
let readAlongColor = null
let readAlongWordLocatorJSON = null
let readAlongWordColor = null
const annotationByCFI = new Map()
const drawnAnnotationCFIs = new Set()
const selectionCleanups = []
const ttsBlockTags = new Set([
    'article', 'aside', 'audio', 'blockquote', 'caption',
    'details', 'dialog', 'div', 'dl', 'dt', 'dd',
    'figure', 'footer', 'form', 'figcaption',
    'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'header', 'hgroup', 'hr', 'li',
    'main', 'math', 'nav', 'ol', 'p', 'pre', 'section', 'tr',
])

const isRecord = value =>
    value !== null && typeof value === 'object' && !Array.isArray(value)

const hasExactKeys = (value, keys) =>
    isRecord(value)
    && Object.keys(value).length === keys.length
    && keys.every(key => Object.hasOwn(value, key))

const boundedNumber = (value, minimum, maximum) => {
    if (typeof value !== 'number' || !Number.isFinite(value)) {
        throw new TypeError('Expected a finite number')
    }
    return Math.min(maximum, Math.max(minimum, value))
}

const optionalString = value => {
    if (value === null) return null
    if (typeof value !== 'string') throw new TypeError('Expected a string or null')
    return value
}

const post = (type, payload) => {
    if (!nativeHandler || !capability || !handlerName) return
    nativeHandler.postMessage({
        version: BRIDGE_VERSION,
        capability,
        sequence: ++outgoingSequence,
        type,
        payload,
    })
}

const postError = error => {
    const message = error instanceof Error ? error.message : String(error)
    post('error', { message: message.slice(0, 500) })
}

const normalizeHref = href => {
    const path = String(href ?? '').split('#', 1)[0]
    const relative = path.startsWith('./') ? path.slice(2) : path
    try {
        return decodeURIComponent(relative)
    } catch {
        return relative
    }
}

const htmlIDFromFragment = value => {
    if (typeof value !== 'string') return null
    const trimmed = value.trim()
    if (!trimmed || trimmed.startsWith('epubcfi(')) return null
    const fragment = trimmed.startsWith('#') ? trimmed.slice(1) : trimmed
    if (!fragment || /[\s=]/u.test(fragment)) return null
    try {
        return decodeURIComponent(fragment)
    } catch {
        return fragment
    }
}

const cssPath = element => {
    if (!element || element.nodeType !== Node.ELEMENT_NODE) return null
    if (element.id) return `#${CSS.escape(element.id)}`
    const parts = []
    let current = element
    while (current && current.nodeType === Node.ELEMENT_NODE) {
        const name = current.localName
        if (!name) return null
        const parent = current.parentElement
        if (!parent) {
            parts.unshift(name)
            break
        }
        const siblings = Array.from(parent.children)
            .filter(sibling => sibling.localName === name)
        const suffix = siblings.length > 1
            ? `:nth-of-type(${siblings.indexOf(current) + 1})`
            : ''
        parts.unshift(`${name}${suffix}`)
        current = parent
    }
    return parts.join(' > ')
}

const nearestTTSBlock = node => {
    let element = node?.nodeType === Node.ELEMENT_NODE
        ? node
        : node?.parentElement
    const fallback = element
    while (element && element !== element.ownerDocument?.body) {
        if (ttsBlockTags.has(element.localName?.toLowerCase())) return element
        element = element.parentElement
    }
    return fallback
}

const domPoint = (container, offset) => {
    if (container?.nodeType !== Node.TEXT_NODE) return null
    const parent = container.parentElement
    const selector = cssPath(parent)
    if (!parent || !selector) return null
    const textNodeIndex = Array.from(parent.childNodes).indexOf(container)
    if (textNodeIndex < 0) return null
    return {
        cssSelector: selector,
        textNodeIndex,
        charOffset: Math.max(0, Math.min(container.data.length, offset)),
    }
}

const contextForRange = range => {
    const body = range?.startContainer?.ownerDocument?.body
    if (!body || !range || range.collapsed) {
        return { exact: null, prefix: null, suffix: null }
    }
    try {
        const before = body.ownerDocument.createRange()
        before.selectNodeContents(body)
        before.setEnd(range.startContainer, range.startOffset)
        const after = body.ownerDocument.createRange()
        after.selectNodeContents(body)
        after.setStart(range.endContainer, range.endOffset)
        const exact = range.toString()
        return {
            exact: exact || null,
            prefix: before.toString().slice(-32) || null,
            suffix: after.toString().slice(0, 32) || null,
        }
    } catch {
        return { exact: null, prefix: null, suffix: null }
    }
}

const firstTextRange = (visibleRange, forSpeech = false) => {
    const doc = visibleRange?.startContainer?.ownerDocument
        ?? (visibleRange?.startContainer?.nodeType === Node.DOCUMENT_NODE
            ? visibleRange.startContainer
            : null)
    if (!doc?.body || !visibleRange) return null
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
    let startNode = null
    let startOffset = 0
    while (walker.nextNode()) {
        const node = walker.currentNode
        try {
            if (!visibleRange.intersectsNode(node)) continue
        } catch {
            continue
        }
        const boundary = node === visibleRange.startContainer
            ? visibleRange.startOffset
            : 0
        const whitespaceOffset = node.data.slice(boundary).search(/\S/)
        if (whitespaceOffset < 0) continue
        if (forSpeech) {
            const end = node === visibleRange.endContainer ? visibleRange.endOffset : node.length
            if (!/[\p{L}\p{N}]/u.test(node.data.slice(boundary, end))) continue
        }
        startNode = node
        startOffset = boundary + whitespaceOffset
        break
    }
    if (!startNode) return null

    const result = doc.createRange()
    result.setStart(startNode, startOffset)
    let remaining = 160
    let endNode = startNode
    let endOffset = startOffset
    const tail = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
    tail.currentNode = startNode
    while (endNode) {
        const available = endNode.data.length - endOffset
        if (available >= remaining) {
            result.setEnd(endNode, endOffset + remaining)
            return result
        }
        remaining -= Math.max(0, available)
        const next = tail.nextNode()
        if (!next) {
            result.setEnd(endNode, endNode.data.length)
            return result
        }
        endNode = next
        endOffset = 0
    }
    return result
}

const sectionIndexForDocument = doc =>
    view?.renderer?.getContents?.().find(item => item.doc === doc)?.index

const sectionHref = index =>
    normalizeHref(book?.sections?.[index]?.id ?? '')

const resourceProgression = (index, totalProgression) => {
    const fractions = view?.getSectionFractions?.() ?? []
    const start = fractions[index]
    const end = fractions[index + 1]
    if (Number.isFinite(totalProgression)
        && Number.isFinite(start)
        && Number.isFinite(end)
        && end > start) {
        return boundedNumber((totalProgression - start) / (end - start), 0, 1)
    }
    const renderer = view?.renderer
    if (renderer?.scrolled
        && Number.isFinite(renderer.start)
        && Number.isFinite(renderer.viewSize)
        && renderer.viewSize > 0) {
        return boundedNumber(renderer.start / renderer.viewSize, 0, 1)
    }
    if (Number.isFinite(renderer?.page)
        && Number.isFinite(renderer?.pages)
        && renderer.pages > 2) {
        return boundedNumber((renderer.page - 1) / (renderer.pages - 2), 0, 1)
    }
    return null
}

const totalProgressionFor = (index, resourceProgression) => {
    const fractions = view.getSectionFractions()
    const start = fractions[index]
    const end = fractions[index + 1]
    if (!Number.isFinite(start) || !Number.isFinite(end)) return null
    return boundedNumber(start + (end - start) * (resourceProgression ?? 0), 0, 1)
}

const positionForRange = (
    range,
    index,
    totalProgression,
    chapterTitle = '',
    preservesRange = false,
    resourceProgressionOverride = null
) => {
    const semanticRange = preservesRange ? range : firstTextRange(range) ?? range
    const cfi = semanticRange ? view?.getCFI?.(index, semanticRange) : null
    const quote = contextForRange(semanticRange)
    const start = semanticRange
        ? domPoint(semanticRange.startContainer, semanticRange.startOffset)
        : null
    const end = semanticRange
        ? domPoint(semanticRange.endContainer, semanticRange.endOffset)
        : null
    const selector = start?.cssSelector ?? null
    return {
        href: sectionHref(index),
        cfi: typeof cfi === 'string' && cfi.startsWith('epubcfi(') ? cfi : null,
        resourceProgression: resourceProgressionOverride
            ?? resourceProgression(index, totalProgression),
        totalProgression: boundedNumber(totalProgression, 0, 1),
        chapterTitle: String(chapterTitle ?? ''),
        visibleStart: null,
        exact: quote.exact,
        prefix: quote.prefix,
        suffix: quote.suffix,
        cssSelector: selector,
        domRange: start ? { start, end } : null,
    }
}

const currentSectionIndex = detail =>
    detail?.section?.current
        ?? detail?.index
        ?? view?.renderer?.primaryIndex
        ?? view?.renderer?.getContents?.()?.[0]?.index
        ?? 0

const updateChapterPrefetch = detail => {
    if (!prefetchChapter) return
    const renderer = view?.renderer
    const remaining = renderer?.scrolled
        ? (renderer.viewSize - renderer.end) / renderer.size
        : renderer?.pages - 2 - renderer?.page
    const index = currentSectionIndex(detail)
    const next = Number.isFinite(remaining) && remaining <= 10
        ? book.sections.find((section, nextIndex) => nextIndex > index && section && section.linear !== 'no')
        : null
    prefetchChapter(next?.id ?? null)
}

const relocationPosition = detail => {
    const index = currentSectionIndex(detail)
    const suppliedTotalProgression = Number.isFinite(detail?.fraction)
        ? boundedNumber(detail.fraction, 0, 1)
        : null
    // Foliate reports the end of the spread, while the CFI starts at its first visible text.
    const currentResourceProgression = resourceProgression(index, null)
        ?? resourceProgression(index, suppliedTotalProgression)
    const totalProgression = suppliedTotalProgression
        ?? totalProgressionFor(index, currentResourceProgression)
        ?? 0
    const position = positionForRange(
        detail?.range,
        index,
        totalProgression,
        detail?.tocItem?.label ?? '',
        false,
        currentResourceProgression
    )
    position.visibleStart = totalProgressionFor(index, currentResourceProgression)
    return position
}

const isNetworkURL = value => {
    try {
        const protocol = new URL(value, location.href).protocol
        return protocol === 'http:' || protocol === 'https:'
    } catch {
        return false
    }
}

const hasRemoteScheme = value =>
    /(?:^|[\s("'=])(?:https?|wss?|ftp):/iu.test(String(value ?? ''))

const sanitizeCSS = source => String(source)
    .replace(
        /@import\s+(?:url\()?["']?(?:https?|wss?|ftp):[^;)"']+["']?\)?\s*;?/giu,
        ''
    )
    .replace(
        /url\(\s*["']?(?:https?|wss?|ftp):[^)"']+["']?\s*\)/giu,
        'url("")'
    )

const markupParserType = (source, mediaType, name) => {
    const type = String(mediaType ?? '').toLowerCase()
    const path = String(name ?? '').toLowerCase()
    if (type.includes('svg') || path.endsWith('.svg')
        || /^\s*<svg(?:\s|>)/iu.test(source)) return 'image/svg+xml'
    if (type.includes('html') && !type.includes('xhtml')
        || path.endsWith('.html') || path.endsWith('.htm')) return 'text/html'
    return 'application/xhtml+xml'
}

const sanitizeMarkup = (source, mediaType, name = '', requiresCSP = false, original = null) => {
    const parser = new DOMParser()
    const parserType = markupParserType(source, mediaType, name)
    let doc = parser.parseFromString(source, parserType)
    if (doc.querySelector('parsererror') && parserType === 'application/xhtml+xml') {
        doc = parser.parseFromString(source, 'text/html')
    }
    if (doc.querySelector('parsererror')) {
        throw new Error('Publication markup could not be sanitized')
    }
    const imageSources = original == null ? [] : Array.from(
        parser.parseFromString(original, doc.contentType).querySelectorAll('img, image'),
        element => element.getAttribute('src') ?? element.getAttribute('href')
            ?? element.getAttributeNS(XLINK_NAMESPACE, 'href')
    )
    const markImages = imageSources.length === doc.querySelectorAll('img, image').length
    let imageIndex = 0
    for (const script of doc.querySelectorAll('script')) {
        script.setAttribute('type', 'application/x-enve-blocked')
        script.removeAttribute('src')
        script.removeAttribute('href')
    }
    for (const element of doc.querySelectorAll('*')) {
        for (const attribute of Array.from(element.attributes)) {
            const name = attribute.name.toLowerCase()
            const value = attribute.value.trim()
            if (name.startsWith('on')) {
                element.removeAttribute(attribute.name)
                continue
            }
            if (name === 'style') {
                element.setAttribute(attribute.name, sanitizeCSS(attribute.value))
                continue
            }
            if ((name === 'href' || name === 'src' || name === 'xlink:href'
                || name === 'action' || name === 'formaction')
                && /^javascript:/i.test(value)) {
                element.setAttribute(attribute.name, '#')
            }
            if ((name === 'srcset' || name === 'poster' || name === 'background')
                && hasRemoteScheme(value)) {
                element.removeAttribute(attribute.name)
            }
        }
        const localName = element.localName?.toLowerCase()
        if (markImages && (localName === 'img' || localName === 'image')) {
            const source = imageSources[imageIndex++]
            if (source) element.setAttribute('data-enve-src', source)
        }
    }
    for (const meta of doc.querySelectorAll('meta[http-equiv]')) {
        if (meta.getAttribute('http-equiv')?.toLowerCase() === 'refresh') meta.remove()
    }
    for (const base of doc.querySelectorAll('base')) base.remove()
    for (const element of doc.querySelectorAll('iframe, frame, object, embed, applet')) {
        element.removeAttribute('src')
        element.removeAttribute('srcdoc')
        element.removeAttribute('data')
        element.setAttribute('hidden', '')
        element.setAttribute('aria-hidden', 'true')
    }
    for (const link of doc.querySelectorAll('link[href]')) {
        if (isNetworkURL(link.getAttribute('href'))) {
            link.removeAttribute('href')
        }
    }
    for (const style of doc.querySelectorAll('style')) {
        style.textContent = sanitizeCSS(style.textContent ?? '')
    }
    const root = doc.documentElement
    if (root?.localName === 'html') {
        const namespace = root.namespaceURI
        const makeElement = name => namespace
            ? doc.createElementNS(namespace, name)
            : doc.createElement(name)
        let head = doc.querySelector('head')
        if (!head) {
            // Trailing, so the body keeps the CFI step it has in the unsanitized document.
            head = makeElement('head')
            root.append(head)
        }
        const meta = makeElement('meta')
        meta.setAttribute('http-equiv', 'Content-Security-Policy')
        meta.setAttribute(
            'content',
            "default-src 'none'; style-src 'unsafe-inline' blob: data:; img-src blob: data:; font-src blob: data:; media-src blob: data:; script-src 'none'; connect-src 'none'; frame-src 'none'; child-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        )
        head.prepend(meta)
    } else if (requiresCSP) {
        throw new Error('Publication document does not have a securable root')
    } else if (root?.localName !== 'svg') {
        // Linked XML that isn't a document, such as an Adobe page template, can't render, so it is dropped
        // rather than failing the section that links it.
        return ''
    }
    return new XMLSerializer().serializeToString(doc)
}

const sourceText = async data => {
    if (typeof data === 'string') return data
    if (data instanceof Blob) return data.text()
    if (data instanceof ArrayBuffer) return new TextDecoder().decode(data)
    if (ArrayBuffer.isView(data)) {
        return new TextDecoder().decode(
            new Uint8Array(data.buffer, data.byteOffset, data.byteLength)
        )
    }
    return null
}

const transformedPublicationData = async (data, mediaType, name, requiresCSP, loadText) => {
    const resolved = await data
    const type = String(mediaType ?? '').toLowerCase()
    const path = String(name ?? '').toLowerCase()
    if (type.includes('javascript') || type.includes('ecmascript')
        || path.endsWith('.js') || path.endsWith('.mjs')) {
        return typeof resolved === 'string'
            ? ''
            : new Blob([], { type: 'text/plain' })
    }
    const text = await sourceText(resolved)
    if (text === null) return resolved
    const looksLikeMarkup = /^\s*(?:<\?xml[\s\S]*?\?>\s*)?<(?:!doctype|html|svg|[a-z][\w:.-]*\s+xmlns\s*=)/iu
        .test(text)
    const isMarkup = looksLikeMarkup
        || type.includes('html')
        || type.includes('xhtml')
        || type.includes('xml')
        || type.includes('svg')
        || /\.(?:xhtml|html?|xml|svg)$/iu.test(path)
    const isCSS = type.includes('css') || path.endsWith('.css')
    if (!isMarkup && !isCSS) return resolved
    let original = null
    if (!isCSS && typeof loadText === 'function') {
        try { original = await loadText(name) } catch {}
    }
    const transformed = isCSS
        ? sanitizeCSS(text)
        : sanitizeMarkup(text, mediaType, name, requiresCSP, original)
    return typeof resolved === 'string'
        ? transformed
        : new Blob([transformed], {
            type: isCSS ? 'text/css' : markupParserType(text, mediaType, name),
        })
}

const installPublicationTransform = openedBook => {
    const target = openedBook?.transformTarget
    if (!target?.addEventListener) {
        throw new Error('Foliate publication transformation is unavailable')
    }
    const sectionNames = new Set(
        (openedBook.sections ?? []).map(section => normalizeHref(section?.id))
    )
    target.addEventListener('data', event => {
        const detail = event.detail
        const type = String(detail?.type ?? '').toLowerCase()
        if (type.includes('javascript') || type.includes('ecmascript')) {
            detail.data = Promise.resolve(detail.data).then(data =>
                typeof data === 'string' ? '' : new Blob([], { type: 'text/plain' })
            )
            detail.type = 'text/plain'
            return
        }
        const requiresCSP = sectionNames.has(normalizeHref(detail.name))
        if (requiresCSP) detail.type = 'application/xhtml+xml'
        const source = Promise.resolve(detail.data).then(async data => {
            if (data != null || !type.startsWith('image/') || typeof openedBook.loadBlob !== 'function') return data
            let name
            try { name = decodeURIComponent(detail.name) } catch { return data }
            return name === detail.name ? data : (await openedBook.loadBlob(name)) ?? data
        })
        detail.data = transformedPublicationData(
            source,
            type,
            detail.name,
            requiresCSP,
            openedBook.loadText?.bind(openedBook)
        )
    })
    target.addEventListener('load', event => {
        if (event.detail?.isScript === true) event.detail.allow = false
    })
}

const fontStack = family => {
    switch (family) {
    case 'sansSerif':
        return '-apple-system, BlinkMacSystemFont, "Helvetica Neue", sans-serif'
    case 'openDyslexic':
        return '"Enve OpenDyslexic", sans-serif'
    case 'duospace':
        return '"iA Writer Duospace", ui-monospace, Menlo, monospace'
    default:
        return 'ui-serif, Georgia, "Times New Roman", serif'
    }
}

const clearBionic = doc => {
    try {
        doc.defaultView?.CSS?.highlights?.delete('enve-bionic')
    } catch {
        // A document can disappear while a renderer transition is completing.
    }
}

const applyBionic = doc => {
    clearBionic(doc)
    if (!preferences?.bionic) return
    const win = doc.defaultView
    if (!win?.Highlight || !win.CSS?.highlights) {
        throw new Error('CSS Highlights are unavailable')
    }
    const ranges = []
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT, {
        acceptNode(node) {
            const parent = node.parentElement
            if (!parent || parent.closest('script, style, noscript, textarea')) {
                return NodeFilter.FILTER_REJECT
            }
            return /\p{L}/u.test(node.data)
                ? NodeFilter.FILTER_ACCEPT
                : NodeFilter.FILTER_REJECT
        },
    })
    while (walker.nextNode()) {
        const node = walker.currentNode
        const matcher = /\p{L}[\p{L}\p{M}'’-]*/gu
        for (const match of node.data.matchAll(matcher)) {
            const length = match[0].length
            const boldLength = length <= 3 ? 1 : length <= 6 ? 2 : Math.ceil(length * 0.4)
            const range = doc.createRange()
            range.setStart(node, match.index)
            range.setEnd(node, match.index + boldLength)
            ranges.push(range)
        }
    }
    win.CSS.highlights.set('enve-bionic', new win.Highlight(...ranges))
}

const appearanceStyles = next => {
    const colors = next.colors
    const family = next.customFontFamily
        ? JSON.stringify(next.customFontFamily)
        : fontStack(next.fontFamily)
    const publisherReset = next.publisherStyles
        ? ''
        : `body :where(p, div, section, article, blockquote, li, h1, h2, h3, h4, h5, h6) {
            font-family: inherit !important;
            color: inherit !important;
        }`
    // Matches Readium CSS: a chosen reader font reaches inline publisher rules too, but not code.
    const readerFontReset = next.customFontFamily || next.fontFamily !== 'serif'
        ? `body *:not(code, kbd, samp, var, pre, pre *, code *) {
            font-family: inherit !important;
        }`
        : ''
    return `
        ${next.customFontCSS || ''}
        :root {
            color-scheme: ${colors.scheme};
            --theme-bg-color: ${colors.background};
            --theme-fg-color: ${colors.foreground};
            --override-color: true;
        }
        html, body {
            background: ${colors.background} !important;
            color: ${colors.foreground} !important;
            font-family: ${family} !important;
            font-size: inherit !important;
            line-height: ${next.lineHeight} !important;
            text-align: ${next.justified ? 'justify' : 'start'} !important;
            hyphens: ${next.hyphenation ? 'auto' : 'none'} !important;
            -webkit-hyphens: ${next.hyphenation ? 'auto' : 'none'} !important;
            letter-spacing: ${next.letterSpacing}em !important;
            word-spacing: ${next.wordSpacing}em !important;
            direction: ${next.direction === 'auto' ? 'inherit' : next.direction} !important;
            writing-mode: ${next.verticalWriting === null
                ? 'inherit'
                : next.verticalWriting ? 'vertical-rl' : 'horizontal-tb'} !important;
        }
        html { font-size: ${Math.round(next.fontSize * 100)}% !important; }
        body {
            padding-inline: ${Math.max(0, next.pageMargins)}rem !important;
        }
        body > :first-child,
        body > :is(div, section, article):first-child > :is(h1, h2, h3, h4, h5, h6):first-child {
            break-before: auto !important;
            -webkit-column-break-before: auto !important;
        }
        body :where(p, li, div, dd) {
            hyphens: inherit !important;
            -webkit-hyphens: inherit !important;
        }
        p {
            margin-block: ${Math.max(0, next.paragraphSpacing)}em !important;
        }
        ${next.publisherStyles ? '' : `
        p {
            text-indent: ${Math.max(0, next.paragraphIndent)}em !important;
        }
        `}
        a { color: ${colors.link} !important; }
        ::highlight(enve-resume) { background: rgba(245, 190, 60, 0.24); }
        ::highlight(enve-handoff) { background: rgba(245, 146, 26, 0.32); }
        [data-enve-spread-start] { break-before: column !important; }
        [data-enve-spread-start="skip"]::before {
            content: "";
            display: block;
            height: 1px;
            break-after: column;
        }
        ::highlight(enve-bionic) {
            text-shadow:
                -0.35px 0 currentColor,
                0.35px 0 currentColor,
                0 -0.2px currentColor,
                0 0.2px currentColor;
        }
        ${publisherReset}
        ${readerFontReset}
    `
}

const applyColumns = (renderer, next) => {
    const width = renderer.getBoundingClientRect().width || window.innerWidth
    const spread = !next.scroll && next.columns === 'two'
    const gap = spread && next.columnGap > 0
        ? next.columnGap * 100 / width
        : Math.min(7, Math.max(0, next.pageMargins) * 7)
    const measure = spread ? Math.floor(width / 2) : Math.round(720 / Math.max(0.25, next.pageMargins))
    renderer.setAttribute('gap', `${gap}%`)
    renderer.setAttribute('max-inline-size', `${Math.max(320, measure)}px`)
    renderer.setAttribute('max-column-count', spread ? '2' : '1')
}

window.addEventListener('resize', () => {
    if (view?.renderer && preferences) applyColumns(view.renderer, preferences)
})

const applyPreferences = next => {
    preferences = next
    const colors = next.colors
    document.documentElement.style.setProperty('--footnote-background', colors.background)
    document.documentElement.style.setProperty('--footnote-foreground', colors.foreground)
    document.documentElement.style.setProperty('--footnote-border', `${colors.foreground}40`)
    const renderer = view?.renderer
    if (!renderer) return
    const frame = document.querySelector('#reader')
    frame.style.boxSizing = 'border-box'
    frame.style.paddingTop = `${Math.max(0, next.topMargins) * 16}px`
    frame.style.paddingBottom = `${Math.max(0, next.bottomMargins) * 16}px`
    renderer.setStyles?.(appearanceStyles(next))
    renderer.setAttribute('margin', '0px')
    renderer.setAttribute('max-block-size', '100%')
    applyColumns(renderer, next)
    if (next.scroll) renderer.setAttribute('flow', 'scrolled')
    else renderer.removeAttribute('flow')
    for (const content of renderer.getContents?.() ?? []) {
        applyBionic(content.doc)
        globalThis.enveApplyReadingFocus(content.doc, next)
        fitWideContent(content.doc)
    }
    renderer.render?.()
    for (const { doc } of renderer.getContents?.() ?? []) alignChapters(doc)
}

const captureRendererRelocationReason = () => {
    view?.renderer?.addEventListener('relocate', event => {
        pendingRendererRelocationReason = typeof event.detail?.reason === 'string'
            ? event.detail.reason
            : null
    }, { capture: true })
}

const applyPreferenceCommand = async next => {
    const reloadLayout = preferences !== null
        && (preferences.direction !== next.direction
            || preferences.verticalWriting !== next.verticalWriting)
    if (!reloadLayout) {
        const refreshHighlights = preferences?.highlightOpacity !== next.highlightOpacity
        const refreshSpeech = preferences?.narrationStyle !== next.narrationStyle
            || preferences.narrationStrength !== next.narrationStrength
            || preferences.narrationUnit !== next.narrationUnit
            || preferences.narrationColor !== next.narrationColor
        applyPreferences(next)
        if (refreshHighlights) await renderAnnotations()
        if (refreshSpeech) {
            await drawTTSHighlight()
            await drawReadAlongHighlight()
            await drawReadAlongWordHighlight()
        }
        return
    }
    const cfi = lastPosition?.cfi
    const href = lastPosition?.href
    const fraction = lastPosition?.totalProgression
    lastVisibleRange = null
    view.close()
    await view.open(book)
    captureRendererRelocationReason()
    applyPreferences(next)
    if (typeof cfi === 'string') await view.goTo(cfi)
    else if (typeof fraction === 'number') await view.goToFraction(fraction)
    else if (typeof href === 'string' && href) await view.goTo(href)
    await renderAnnotations()
    for (const content of view.renderer?.getContents?.() ?? []) {
        attachDocumentListeners(content.doc)
    }
}

const fitWideContent = doc => {
    const win = doc?.defaultView
    if (!win || !doc.body || view?.isFixedLayout) return false
    let state = wideContentStates.get(doc)
    if (!state) {
        state = { token: 'w' + Math.random().toString(36).slice(2, 10), style: null }
        wideContentStates.set(doc, state)
    }
    const attribute = 'data-enve-fit'
    const table = `table[${attribute}="${state.token}"]`
    const pre = `pre[${attribute}="${state.token}"]`
    if (!state.style?.isConnected) {
        const style = doc.createElementNS('http://www.w3.org/1999/xhtml', 'style')
        style.textContent = `${table}{table-layout:fixed !important;width:100% !important;max-width:100% !important}`
            + `${table} td,${table} th{overflow-wrap:anywhere !important}`
            + `${pre}{white-space:pre-wrap !important;overflow-wrap:anywhere !important;max-width:100% !important}`
        const parent = doc.head ?? doc.documentElement
        parent.append(style)
        state.style = style
        if (!style.sheet) return false
    }
    const room = element => {
        const parent = element.parentElement
        if (!parent) return 0
        const computed = win.getComputedStyle(parent)
        return parent.clientWidth - parseFloat(computed.paddingLeft) - parseFloat(computed.paddingRight)
    }
    const widest = element => {
        let width = 0
        for (const rect of element.getClientRects()) width = Math.max(width, rect.width)
        if (element.localName === 'pre') {
            const range = doc.createRange()
            range.selectNodeContents(element)
            for (const rect of range.getClientRects()) width = Math.max(width, rect.width)
        }
        return width
    }
    let changed = false
    for (let pass = 0; pass < 3; pass++) {
        const elements = Array.from(doc.querySelectorAll('table, pre'))
        const had = elements.map(element => element.getAttribute(attribute) === state.token)
        elements.forEach((element, index) => {
            if (had[index]) element.removeAttribute(attribute)
        })
        let passChanged = false
        elements.forEach((element, index) => {
            const available = room(element)
            const wants = available > 0 && widest(element) > available + 1
            if (wants) element.setAttribute(attribute, state.token)
            if (wants !== had[index]) passChanged = true
        })
        if (!passChanged) break
        changed = true
    }
    return changed
}

// Keep the DOM child indices used by EPUB CFIs intact.
const alignChapters = doc => {
    for (const el of doc.querySelectorAll('[data-enve-spread-start]')) el.removeAttribute('data-enve-spread-start')
    if (!preferences.chapterSpread || preferences.scroll || view.renderer?.heads?.length !== 2) return
    const root = doc.documentElement
    const style = doc.defaultView.getComputedStyle(root)
    const stride = parseFloat(style.columnWidth) + parseFloat(style.columnGap)
    if (!(stride > 0) || style.writingMode !== 'horizontal-tb') return
    const rtl = style.direction === 'rtl'
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_ELEMENT)
    while (walker.nextNode()) {
        const el = walker.currentNode
        const type = el.getAttributeNS('http://www.idpf.org/2007/ops', 'type') || el.getAttribute('epub:type') || ''
        if (!/(^|\s)(chapter|part)(\s|$)/u.test(type)
            && !/(^|\s)doc-(chapter|part)(\s|$)/u.test(el.getAttribute('role') || '')) continue
        if (/^(inline|contents|none)/u.test(doc.defaultView.getComputedStyle(el).display)) continue
        el.dataset.enveSpreadStart = ''
        const first = el.getClientRects()[0]
        if (!first) continue
        const bounds = root.getBoundingClientRect()
        const offset = rtl ? bounds.right - first.right : first.left - bounds.left
        if (Math.floor(offset / stride) % 2 === 1) el.dataset.enveSpreadStart = 'skip'
    }
}

const attachDocumentListeners = doc => {
    if (!doc || doc.documentElement.dataset.enveListeners === '1') return
    doc.documentElement.dataset.enveListeners = '1'
    const selectionHandler = () => {
        clearTimeout(selectionTimer)
        selectionTimer = setTimeout(emitSelection, 0)
    }
    doc.addEventListener('selectionchange', selectionHandler)
    doc.addEventListener('pointerup', selectionHandler)
    doc.addEventListener('keydown', handleNavigationKeydown)
    const win = doc.defaultView
    let fitFrame = 0
    const fitHandler = () => {
        win.cancelAnimationFrame(fitFrame)
        fitFrame = win.requestAnimationFrame(() => {
            fitWideContent(doc)
            alignChapters(doc)
        })
    }
    win?.addEventListener('resize', fitHandler)
    doc.fonts?.addEventListener('loadingdone', fitHandler)
    fitHandler()
    selectionCleanups.push(() => {
        doc.removeEventListener('selectionchange', selectionHandler)
        doc.removeEventListener('pointerup', selectionHandler)
        doc.removeEventListener('keydown', handleNavigationKeydown)
        win?.removeEventListener('resize', fitHandler)
        doc.fonts?.removeEventListener('loadingdone', fitHandler)
        win?.cancelAnimationFrame(fitFrame)
    })
    applyBionic(doc)
    globalThis.enveApplyReadingFocus(doc, preferences)
    fitWideContent(doc)
}

const currentSelectionSnapshot = () => {
    for (const content of view?.renderer?.getContents?.() ?? []) {
        const selection = content.doc.getSelection()
        if (!selection || selection.isCollapsed || selection.rangeCount === 0) continue
        const range = selection.getRangeAt(0)
        if (!range.toString().trim()) continue
        const totalProgression = lastPosition?.totalProgression ?? 0
        const locator = positionForRange(
            range,
            content.index ?? 0,
            totalProgression,
            lastPosition?.chapterTitle ?? '',
            true
        )
        const rect = range.getBoundingClientRect()
        const frame = content.doc.defaultView?.frameElement?.getBoundingClientRect()
        return {
            locator,
            frame: {
                x: rect.left + (frame?.left ?? 0),
                y: rect.top + (frame?.top ?? 0),
                width: rect.width,
                height: rect.height,
            },
        }
    }
    return null
}

const annotationIdAt = (x, y) => {
    for (const content of view?.renderer?.getContents?.() ?? []) {
        const frame = content.doc?.defaultView?.frameElement?.getBoundingClientRect()
        const [value] = content.overlayer?.hitTest({ x: x - (frame?.left ?? 0), y: y - (frame?.top ?? 0) }) ?? []
        const annotation = value ? annotationByCFI.get(value) : null
        if (annotation) return annotation.id
    }
    return null
}

// WebKit does not deliver events to listeners on sandboxed, script-disabled section
// frames (webkit.org/b/218086), so Foliate's own link handling never sees a tap.
// The native tap recognizer activates the link here instead.
const activateLinkAt = (x, y) => {
    if (activeFootnote || performance.now() - footnoteClosedAt < 800) return true
    for (const content of view?.renderer?.getContents?.() ?? []) {
        const frame = content.doc?.defaultView?.frameElement?.getBoundingClientRect()
        if (!frame || x < frame.left || x > frame.right || y < frame.top || y > frame.bottom) continue
        const a = content.doc.elementFromPoint(x - frame.left, y - frame.top)?.closest?.('a[href]')
        if (!a) continue
        const rawHref = a.getAttribute('href')
        const href = book.sections[content.index]?.resolveHref?.(rawHref) ?? rawHref
        if (book.isExternal?.(href)) {
            if (isNetworkURL(href)) post('externalLink', { url: href })
            return true
        }
        const event = new CustomEvent('link', { detail: { a, href }, cancelable: true })
        if (view.dispatchEvent(event)) view.goTo(href).catch(postError)
        return true
    }
    return false
}

const illustrationText = value => {
    const trimmed = String(value ?? '').replace(/\s+/gu, ' ').trim()
    return trimmed || null
}

const illustrationAt = (x, y) => {
    if (activeFootnote || view?.isFixedLayout) return null
    for (const content of view?.renderer?.getContents?.() ?? []) {
        const frame = content.doc?.defaultView?.frameElement?.getBoundingClientRect()
        if (!frame || x < frame.left || x > frame.right || y < frame.top || y > frame.bottom) continue
        let element = content.doc.elementFromPoint(x - frame.left, y - frame.top)?.closest?.('img, image, svg')
        if (!element || element.closest('a[href]')) return null
        if (element.localName === 'svg') element = element.querySelector('image') ?? element
        const source = element.getAttribute('data-enve-src')
        if (!source) return null
        const rect = element.getBoundingClientRect()
        const figcaption = element.closest('figure')?.querySelector('figcaption')
        const label = element.closest('svg')?.querySelector(':scope > title, :scope > desc')
        return {
            src: source,
            documentHref: sectionHref(content.index),
            alt: illustrationText(
                element.getAttribute('alt') ?? element.getAttribute('aria-label') ?? element.getAttribute('title')
            ),
            caption: illustrationText(figcaption?.textContent) ?? illustrationText(label?.textContent),
            width: rect.width,
            height: rect.height,
        }
    }
    return null
}

const emitSelection = () => {
    lastSelection = currentSelectionSnapshot()
    post('selection', { selection: lastSelection })
}

const clearSelection = () => {
    view?.deselect?.()
    lastSelection = null
    post('selection', { selection: null })
}

const closeFootnote = () => {
    if (!activeFootnote) return
    activeFootnote.view.close()
    activeFootnote.overlay.remove()
    activeFootnote = null
    footnoteClosedAt = performance.now()
}

const footnotes = new FootnoteHandler()
footnotes.addEventListener('before-render', event => {
    closeFootnote()
    const noteView = event.detail.view
    const overlay = document.createElement('div')
    overlay.className = 'footnote-overlay'
    overlay.setAttribute('role', 'dialog')
    overlay.setAttribute('aria-modal', 'true')
    overlay.setAttribute('aria-label', 'Footnote')

    const panel = document.createElement('div')
    panel.className = 'footnote-panel'
    const closeButton = document.createElement('button')
    closeButton.className = 'footnote-close'
    closeButton.type = 'button'
    closeButton.setAttribute('aria-label', 'Close footnote')
    closeButton.textContent = '×'
    closeButton.addEventListener('click', closeFootnote)

    panel.append(closeButton, noteView)
    overlay.append(panel)
    overlay.addEventListener('click', event => {
        if (event.target === overlay) closeFootnote()
    })
    document.body.append(overlay)
    activeFootnote = { overlay, view: noteView }
})
footnotes.addEventListener('render', event => {
    const noteView = event.detail.view
    requestAnimationFrame(() => {
        if (activeFootnote?.view !== noteView) return
        noteView.renderer?.setAttribute('flow', 'scrolled')
        noteView.renderer?.setAttribute('margin', '20px')
        noteView.renderer?.setAttribute('max-column-count', '1')
        noteView.renderer?.setStyles?.(appearanceStyles(preferences) + (preferences.studio ?? ''))
        activeFootnote.overlay.querySelector('.footnote-close')?.focus()
    })
})

const handleNavigationKeydown = event => {
    if (event.key === 'Escape') {
        if (activeFootnote) {
            event.preventDefault()
            closeFootnote()
        }
        return
    }
    if (event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return
    if (!view || activeFootnote || lastSelection) return
    switch (event.key) {
    case 'ArrowRight':
    case 'PageDown':
    case ' ':
        event.preventDefault()
        view.next()
        break
    case 'ArrowLeft':
    case 'PageUp':
        event.preventDefault()
        view.prev()
        break
    }
}

document.addEventListener('keydown', handleNavigationKeydown)

let annotationRevision = 0
const normalizedAnnotationText = text => text.normalize('NFC').replace(/\s+/gu, ' ').trim()

const renderAnnotations = async () => {
    for (const annotation of annotationByCFI.values()) {
        try {
            await view.addAnnotation({
                value: annotation.cfi,
                color: annotation.color,
                style: annotation.style,
                hasNote: annotation.hasNote,
            })
            drawnAnnotationCFIs.add(annotation.cfi)
        } catch {}
    }
}

const drawAnnotations = async annotations => {
    const revision = ++annotationRevision
    const documents = new Map()
    const verified = []
    const results = []
    for (const annotation of annotations) {
        let resolved = false
        try {
            const locator = parseLocator(annotation.locatorJSON)
            const cfi = await mintCFIFromLocator(locator, false)
            const target = cfi ? view.resolveCFI(cfi) : null
            const section = book.sections[target?.index]
            if (section?.createDocument && typeof target.anchor === 'function') {
                if (!documents.has(target.index)) documents.set(target.index, await section.createDocument())
                const range = target.anchor(documents.get(target.index))
                const actual = normalizedAnnotationText(range?.toString() ?? '')
                const expected = normalizedAnnotationText(annotation.text)
                resolved = !!range && !range.collapsed && actual.length > 0
                    && (!expected || actual === expected)
            }
            if (resolved) verified.push({ ...annotation, cfi })
        } catch {}
        if (revision !== annotationRevision) return
        results.push({ id: annotation.id, resolved })
    }
    for (const cfi of drawnAnnotationCFIs) {
        await view.deleteAnnotation({ value: cfi }).catch(() => {})
        if (revision !== annotationRevision) return
    }
    drawnAnnotationCFIs.clear()
    annotationByCFI.clear()
    for (const annotation of verified) annotationByCFI.set(annotation.cfi, annotation)
    await renderAnnotations()
    if (revision === annotationRevision) post('annotationResolution', { results })
}

const textNodeFromPoint = (doc, point) => {
    const validKeys = hasExactKeys(point, ['cssSelector', 'textNodeIndex', 'charOffset'])
        || hasExactKeys(point, ['cssSelector', 'textNodeIndex'])
    if (!validKeys) return null
    let parent = null
    try {
        parent = doc.querySelector(point.cssSelector)
    } catch {
        return null
    }
    const node = parent?.childNodes?.[point.textNodeIndex]
    if (node?.nodeType !== Node.TEXT_NODE) return null
    const offset = point.charOffset == null
        ? 0
        : Math.min(node.data.length, Math.max(0, point.charOffset))
    return { node, offset }
}

const rangeFromDOMRange = (doc, domRange) => {
    if (!hasExactKeys(domRange, ['start', 'end'])
        && !hasExactKeys(domRange, ['start'])) return null
    const start = textNodeFromPoint(doc, domRange.start)
    if (!start) return null
    const end = domRange.end ? textNodeFromPoint(doc, domRange.end) : start
    if (!end) return null
    const range = doc.createRange()
    try {
        range.setStart(start.node, start.offset)
        range.setEnd(end.node, end.offset)
        return range
    } catch {
        return null
    }
}

const coalescedTextMap = raw => {
    let text = ''
    const rawStarts = []
    const rawEnds = []
    let pendingWhitespace = null
    let fallbackIndex = 0
    const graphemes = typeof Intl.Segmenter === 'function'
        ? Array.from(new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(raw))
        : Array.from(raw, segment => {
            const entry = { segment, index: fallbackIndex }
            fallbackIndex += segment.length
            return entry
        })
    for (const { segment, index } of graphemes) {
        const rawEnd = index + segment.length
        if (/^\s+$/u.test(segment)) {
            if (text && !text.endsWith(' ')) {
                if (pendingWhitespace) pendingWhitespace.end = rawEnd
                else pendingWhitespace = { start: index, end: rawEnd }
            }
            continue
        }
        if (pendingWhitespace !== null) {
            text += ' '
            rawStarts.push(pendingWhitespace.start)
            rawEnds.push(pendingWhitespace.end)
            pendingWhitespace = null
        }
        const normalized = segment.normalize('NFC')
        text += normalized
        for (let offset = 0; offset < normalized.length; offset++) {
            rawStarts.push(index)
            rawEnds.push(rawEnd)
        }
    }
    return { text, rawStarts, rawEnds }
}

const normalizedQuote = value =>
    typeof value === 'string'
        ? value.normalize('NFC').replace(/\s+/gu, ' ').trim()
        : ''

// Several matching occurrences are resolved by `progression` (0...1 through the root's text) when given,
// otherwise by document order.
const rangeFromTextQuote = (root, exact, prefix, suffix, progression = null) => {
    if (!root || typeof exact !== 'string' || !exact) return null
    const doc = root.ownerDocument
    const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT)
    const nodes = []
    let text = ''
    while (walker.nextNode()) {
        nodes.push({ node: walker.currentNode, start: text.length })
        text += walker.currentNode.data
    }
    const mapped = coalescedTextMap(text)
    const needle = normalizedQuote(exact)
    const normalizedPrefix = normalizedQuote(prefix)
    const normalizedSuffix = normalizedQuote(suffix)
    if (!needle) return null
    const matches = []
    let searchFrom = 0
    while (searchFrom <= mapped.text.length) {
        const index = mapped.text.indexOf(needle, searchFrom)
        if (index < 0) break
        const preceding = mapped.text.slice(
                Math.max(0, index - normalizedPrefix.length - 32),
                index
            ).trimEnd()
        const prefixMatches = !normalizedPrefix
            || preceding.endsWith(normalizedPrefix)
            || (preceding.length > 0 && normalizedPrefix.endsWith(preceding))
        const normalizedEnd = index + needle.length
        const following = mapped.text.slice(
                normalizedEnd,
                normalizedEnd + normalizedSuffix.length + 32
            ).trimStart()
        const suffixMatches = !normalizedSuffix
            || following.startsWith(normalizedSuffix)
            || (following.length > 0 && normalizedSuffix.startsWith(following))
        if (prefixMatches && suffixMatches) {
            if (typeof progression !== 'number') {
                matches.push(index)
                break
            }
            matches.push(index)
        }
        searchFrom = index + 1
    }
    if (!matches.length) return null
    const target = mapped.text.length * (progression ?? 0)
    const index = matches.reduce((best, candidate) =>
        Math.abs(candidate - target) < Math.abs(best - target) ? candidate : best
    )
    const normalizedEnd = index + needle.length
    const rawStart = mapped.rawStarts[index]
    const rawEnd = mapped.rawEnds[normalizedEnd - 1] ?? rawStart
    const startEntry = nodes.findLast(entry => entry.start <= rawStart)
    const endEntry = nodes.findLast(entry => entry.start < rawEnd) ?? startEntry
    if (!startEntry || !endEntry) return null
    const range = doc.createRange()
    range.setStart(startEntry.node, rawStart - startEntry.start)
    range.setEnd(endEntry.node, rawEnd - endEntry.start)
    return range
}

const parseLocator = locatorJSON => {
    if (typeof locatorJSON !== 'string') throw new TypeError('Locator must be a string')
    const trimmed = locatorJSON.trim()
    if (trimmed.startsWith('epubcfi(')) {
        return { cfi: trimmed, totalProgression: null }
    }
    const value = JSON.parse(trimmed)
    if (!hasExactKeys(value, ['href', 'type', 'locations', 'text'])
        && !hasExactKeys(value, ['href', 'type', 'locations'])
        && !hasExactKeys(value, ['href', 'type', 'title', 'locations', 'text'])
        && !hasExactKeys(value, ['href', 'type', 'title', 'locations'])) {
        throw new TypeError('Locator schema is invalid')
    }
    return {
        href: typeof value.href === 'string' ? value.href : '',
        cfi: typeof value.locations?.cfi === 'string'
            ? value.locations.cfi
            : Array.isArray(value.locations?.fragments)
                ? value.locations.fragments.find(fragment =>
                    typeof fragment === 'string'
                    && fragment.startsWith('epubcfi(')
                    && fragment.endsWith(')')
                ) ?? null
                : null,
        htmlID: Array.isArray(value.locations?.fragments)
            ? value.locations.fragments.map(htmlIDFromFragment).find(Boolean) ?? null
            : htmlIDFromFragment(String(value.href).split('#', 2)[1] ?? null),
        cssSelector: typeof value.locations?.cssSelector === 'string'
            ? value.locations.cssSelector
            : null,
        domRange: value.locations?.domRange ?? null,
        exact: typeof value.text?.highlight === 'string' ? value.text.highlight : null,
        prefix: typeof value.text?.before === 'string' ? value.text.before : null,
        suffix: typeof value.text?.after === 'string' ? value.text.after : null,
        resourceProgression: typeof value.locations?.progression === 'number'
            ? boundedNumber(value.locations.progression, 0, 1)
            : null,
        totalProgression: typeof value.locations?.totalProgression === 'number'
            ? boundedNumber(value.locations.totalProgression, 0, 1)
            : null,
    }
}

// `strictQuote` is for prepared read-along passages: a quote whose context does not match is not
// re-tried without context, so a repeated sentence never resolves to another occurrence.
const semanticRangeForLocator = async (locator, navigateToResource = true, strictQuote = false) => {
    if (!locator.href
        || (!locator.domRange && !locator.exact && !locator.cssSelector && !locator.htmlID)) {
        return null
    }
    const expectedIndex = book?.sections?.findIndex(section =>
        normalizeHref(section?.id) === normalizeHref(locator.href)
    ) ?? -1
    if (expectedIndex < 0) return null
    let content = view.renderer?.getContents?.()
        .find(item => item.index === expectedIndex)
    if (!content?.doc && navigateToResource) {
        await view.goTo(locator.href)
        content = view.renderer?.getContents?.()
            .find(item => item.index === expectedIndex)
    }
    if (!content?.doc && !navigateToResource) {
        const section = book.sections[expectedIndex]
        if (section?.createDocument) {
            content = { index: expectedIndex, doc: await section.createDocument() }
        }
    }
    if (!content?.doc) return null
    let selectedElement = null
    if (locator.cssSelector) {
        try {
            selectedElement = content.doc.querySelector(locator.cssSelector)
        } catch {
            selectedElement = null
        }
    }
    let range = locator.domRange
        ? rangeFromDOMRange(content.doc, locator.domRange)
        : null
    if (!range && locator.htmlID) {
        const element = content.doc.getElementById(locator.htmlID)
        if (element) {
            range = content.doc.createRange()
            range.selectNodeContents(element)
            range.collapse(true)
        }
    }
    const contextFree = (root, progression) => strictQuote && (locator.prefix || locator.suffix)
        ? null
        : rangeFromTextQuote(root, locator.exact, null, null, progression)
    if (!range && locator.exact && selectedElement) {
        range = rangeFromTextQuote(
            selectedElement,
            locator.exact,
            locator.prefix,
            locator.suffix
        ) ?? contextFree(selectedElement, null)
    }
    if (!range && locator.exact) {
        const searchRoot = content.doc.body ?? content.doc.documentElement
        range = rangeFromTextQuote(
            searchRoot,
            locator.exact,
            locator.prefix,
            locator.suffix,
            locator.resourceProgression
        ) ?? contextFree(searchRoot, locator.resourceProgression)
    }
    if (!range && selectedElement) {
        range = content.doc.createRange()
        range.selectNodeContents(selectedElement)
    }
    return range ? { content, range } : null
}

const mintCFIFromLocator = async (locator, navigateToResource = true) => {
    if (locator.cfi?.startsWith('epubcfi(')) {
        try {
            const resolved = view.resolveCFI(locator.cfi)
            if (Number.isInteger(resolved?.index)
                && resolved.index >= 0
                && resolved.index < (book?.sections?.length ?? 0)
                && (!locator.href
                    || sectionHref(resolved.index) === normalizeHref(locator.href))) {
                return locator.cfi
            }
        } catch {
            // Continue through semantic anchors.
        }
    }
    const resolved = await semanticRangeForLocator(locator, navigateToResource)
    return resolved ? view.getCFI(resolved.content.index, resolved.range) : null
}

const withNavigationAnimation = async (animated, action) => {
    if (typeof animated !== 'boolean') throw new TypeError('Animated must be a boolean')
    const renderer = view?.renderer
    const wasAnimated = renderer?.hasAttribute?.('animated') ?? false
    renderer?.toggleAttribute?.('animated', animated)
    try {
        return await action()
    } finally {
        renderer?.toggleAttribute?.('animated', wasAnimated)
    }
}

const restoreLocator = async (locatorJSON, animated = false) => {
    const locator = parseLocator(locatorJSON)
    const cfi = await mintCFIFromLocator(locator)
    if (cfi) {
        const resolved = await withNavigationAnimation(animated, () => view.goTo(cfi))
        if (Number.isInteger(resolved?.index) && resolved.index >= 0) return true
    }
    if (locator.href && locator.resourceProgression !== null) {
        const index = book?.sections?.findIndex(section =>
            normalizeHref(section?.id) === normalizeHref(locator.href)
        ) ?? -1
        const fractions = view?.getSectionFractions?.() ?? []
        const start = fractions[index]
        const end = fractions[index + 1]
        if (index >= 0
            && typeof start === 'number'
            && typeof end === 'number'
            && end >= start) {
            const fraction = start + (end - start) * locator.resourceProgression
            await withNavigationAnimation(
                animated,
                () => view.goToFraction(boundedNumber(fraction, 0, 1))
            )
            return true
        }
    }
    if (locator.totalProgression !== null) {
        await withNavigationAnimation(
            animated,
            () => view.goToFraction(locator.totalProgression)
        )
        return true
    }
    if (locator.href) {
        const resolved = await withNavigationAnimation(
            animated,
            () => view.goTo(locator.href)
        )
        if (Number.isInteger(resolved?.index) && resolved.index >= 0) return true
        const index = book?.sections?.findIndex(section =>
            normalizeHref(section?.id) === normalizeHref(locator.href)
        ) ?? -1
        return index >= 0
    }
    return false
}

// Narration highlights are the newest overlays, so Foliate's own hit test would
// report them instead of a saved highlight underneath.
function hitTestSkippingNarration(point) {
    const hit = Overlayer.prototype.hitTest.call(this, point)
    const drawn = narrationHighlights.get(this)
    if (!drawn?.has(hit[0])) return hit
    for (const key of drawn.keys()) this.remove(key)
    const saved = Overlayer.prototype.hitTest.call(this, point)
    for (const [key, { range, color, draw }] of drawn) this.add(key, range, draw, { color })
    return saved
}

const removeNarrationHighlight = key => {
    for (const content of view.renderer?.getContents?.() ?? []) {
        content.overlayer?.remove(key)
        narrationHighlights.get(content.overlayer)?.delete(key)
    }
}

const drawNarrationHighlight = async (key, locatorJSON, color, strictQuote, isCurrent) => {
    const locator = parseLocator(locatorJSON)
    locator.cfi = null
    locator.domRange = null
    const resolved = await semanticRangeForLocator(locator, false, strictQuote)
    const overlayer = resolved?.content.overlayer
    if (!isCurrent() || !overlayer || resolved.range.collapsed) return false
    const word = key === readAlongWordAnnotationKey
    if (!word && preferences.narrationUnit === 'paragraph') {
        const block = nearestTTSBlock(resolved.range.startContainer)
        if (block) resolved.range.selectNodeContents(block)
    }
    const underline = preferences.narrationStyle === 'underline' || (word && preferences.narrationUnit !== 'wordOnly')
    const draw = (rects, options) => {
        const group = underline ? Overlayer.underline(rects, options) : Overlayer.highlight(rects, options)
        group.style.opacity = String(preferences.narrationStrength)
        return group
    }
    overlayer.hitTest = hitTestSkippingNarration
    if (!narrationHighlights.has(overlayer)) narrationHighlights.set(overlayer, new Map())
    narrationHighlights.get(overlayer).set(key, { range: resolved.range, color, draw })
    overlayer.add(key, resolved.range, draw, { color })
    return resolved.range.getClientRects().length > 0
}

const emphasize = (range, key) => {
    const win = range?.startContainer.ownerDocument?.defaultView
    if (!win?.CSS?.highlights || !win.Highlight || range.collapsed) return
    const highlights = win.CSS.highlights
    const highlight = new win.Highlight(range)
    highlights.set(key, highlight)
    setTimeout(() => {
        if (highlights.get(key) === highlight) highlights.delete(key)
    }, 2000)
}

const drawTTSHighlight = async () => {
    const locatorJSON = ttsLocatorJSON
    if (locatorJSON === null) return false
    return drawNarrationHighlight(
        ttsAnnotationKey, locatorJSON, preferences.narrationColor, false, () => locatorJSON === ttsLocatorJSON
    )
}

const drawReadAlongHighlight = async () => {
    const locatorJSON = readAlongLocatorJSON
    const color = readAlongColor
    if (locatorJSON === null) return false
    return drawNarrationHighlight(
        readAlongAnnotationKey, locatorJSON, color, true,
        () => locatorJSON === readAlongLocatorJSON && color === readAlongColor
    )
}

// The word is underlined on top of the sentence highlight; it never navigates.
const drawReadAlongWordHighlight = async () => {
    const locatorJSON = readAlongWordLocatorJSON
    const color = readAlongWordColor
    if (locatorJSON === null) return false
    return drawNarrationHighlight(
        readAlongWordAnnotationKey, locatorJSON, color, true,
        () => locatorJSON === readAlongWordLocatorJSON && color === readAlongWordColor
    )
}

// The locator is retained so a section rendered later (page follow, reflow, or a
// relayout) draws the current narration highlight when its overlay is created.
const applyTTSLocator = async locatorJSON => {
    ttsLocatorJSON = locatorJSON
    removeNarrationHighlight(ttsAnnotationKey)
    if (locatorJSON === null) return { applied: true, cleared: true }
    return { applied: await drawTTSHighlight(), cleared: false }
}

const applyReadAlongLocator = async (locatorJSON, color) => {
    readAlongLocatorJSON = locatorJSON
    readAlongColor = color
    removeNarrationHighlight(readAlongAnnotationKey)
    if (locatorJSON === null) return { applied: true, cleared: true }
    return { applied: await drawReadAlongHighlight(), cleared: false }
}

const applyReadAlongWordLocator = async (locatorJSON, color) => {
    readAlongWordLocatorJSON = locatorJSON
    readAlongWordColor = color
    removeNarrationHighlight(readAlongWordAnnotationKey)
    if (locatorJSON === null) return { applied: true, cleared: true }
    return { applied: await drawReadAlongWordHighlight(), cleared: false }
}

const textPointAtOffset = (element, target) => {
    const walker = element.ownerDocument.createTreeWalker(element, NodeFilter.SHOW_TEXT)
    let consumed = 0
    while (walker.nextNode()) {
        const node = walker.currentNode
        const end = consumed + node.data.length
        if (target <= end) {
            return { node, offset: Math.max(0, target - consumed) }
        }
        consumed = end
    }
    return null
}

const ttsSentenceRange = (block, point, startsAtSentence) => {
    const before = block.ownerDocument.createRange()
    before.selectNodeContents(block)
    try {
        before.setEnd(point.node, point.offset)
    } catch {
        return null
    }

    const blockText = block.textContent ?? ''
    const language = block.lang || block.ownerDocument.documentElement.lang || 'en'
    const offset = before.toString().length
    const sentence = Array.from(
        new Intl.Segmenter(language, { granularity: 'sentence' }).segment(blockText)
    ).find(item => offset >= item.index && offset < item.index + item.segment.length)
    const startOffset = startsAtSentence ? sentence?.index ?? offset : offset
    const sentenceEnd = sentence
        ? sentence.index + sentence.segment.length
        : Math.min(blockText.length, startOffset + 160)
    const endOffset = Math.min(sentenceEnd, startOffset + 160)
    const start = textPointAtOffset(block, startOffset)
    const end = textPointAtOffset(block, Math.max(startOffset, endOffset))
    if (!start || !end) return null

    const range = block.ownerDocument.createRange()
    range.setStart(start.node, start.offset)
    range.setEnd(end.node, end.offset)
    return range
}

const ttsStartPosition = () => {
    if (!lastPosition || !lastVisibleRange) return lastPosition
    const visibleRange = firstTextRange(lastVisibleRange, true)
    if (!visibleRange) return lastPosition
    const point = {
        node: visibleRange.startContainer,
        offset: visibleRange.startOffset,
    }
    const block = nearestTTSBlock(point.node)
    const selector = cssPath(block)
    const index = sectionIndexForDocument(point.node.ownerDocument)
    if (!selector || !Number.isInteger(index)) return lastPosition
    const range = ttsSentenceRange(block, point, false) ?? visibleRange
    const position = positionForRange(
        range,
        index,
        lastPosition.totalProgression,
        lastPosition.chapterTitle,
        true,
        lastPosition.resourceProgression
    )
    position.cssSelector = selector
    return position
}

const caretPointInDocument = (doc, x, y) => {
    const position = doc.caretPositionFromPoint?.(x, y)
    if (position) return { node: position.offsetNode, offset: position.offset }
    const range = doc.caretRangeFromPoint?.(x, y)
    return range ? { node: range.startContainer, offset: range.startOffset } : null
}

const distanceToRect = (x, y, rect) => {
    const dx = x < rect.left ? rect.left - x : x > rect.right ? x - rect.right : 0
    const dy = y < rect.top ? rect.top - y : y > rect.bottom ? y - rect.bottom : 0
    return dx * dx + dy * dy
}

const nearestTextPoint = (doc, x, y) => {
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
    let bestNode = null
    let bestScore = Infinity
    while (walker.nextNode()) {
        const node = walker.currentNode
        if (!node.data.trim()) continue
        const range = doc.createRange()
        range.selectNodeContents(node)
        for (const rect of range.getClientRects()) {
            if (rect.width <= 0 || rect.height <= 0) continue
            const score = distanceToRect(x, y, rect)
            if (score < bestScore) {
                bestNode = node
                bestScore = score
            }
        }
    }
    if (!bestNode) return null

    let bestOffset = 0
    bestScore = Infinity
    for (let offset = 0; offset < bestNode.data.length; offset++) {
        const range = doc.createRange()
        range.setStart(bestNode, offset)
        range.setEnd(bestNode, offset + 1)
        for (const rect of range.getClientRects()) {
            if (rect.width <= 0 || rect.height <= 0) continue
            const score = distanceToRect(x, y, rect)
            if (score < bestScore) {
                bestOffset = offset
                bestScore = score
            }
        }
    }
    return { node: bestNode, offset: bestOffset }
}

const ttsPositionAtPoint = (x, y) => {
    if (!lastPosition) return null
    const contents = view?.renderer?.getContents?.() ?? []
    const atPoint = contents.find(content => {
        const frame = content.doc?.defaultView?.frameElement?.getBoundingClientRect?.()
        return frame
            && x >= frame.left
            && x <= frame.right
            && y >= frame.top
            && y <= frame.bottom
    })
    const primary = contents.find(content => content.index === view.renderer?.primaryIndex)
    const candidates = Array.from(new Set([atPoint, primary, ...contents].filter(Boolean)))
    for (const content of candidates) {
        const frame = content.doc?.defaultView?.frameElement?.getBoundingClientRect?.()
        const localX = x - (frame?.left ?? 0)
        const localY = y - (frame?.top ?? 0)
        const caret = caretPointInDocument(content.doc, localX, localY)
        const point = caret?.node?.nodeType === Node.TEXT_NODE
            ? caret
            : nearestTextPoint(content.doc, localX, localY)
        const block = nearestTTSBlock(point?.node)
        const selector = cssPath(block)
        if (!point || !block || !selector) continue

        const range = ttsSentenceRange(block, point, true)
        if (!range) continue
        const position = positionForRange(
            range,
            content.index,
            lastPosition.totalProgression,
            lastPosition.chapterTitle,
            true,
            lastPosition.resourceProgression
        )
        position.cssSelector = selector
        return position
    }
    return null
}

const followTTSLocator = async (locatorJSON, strictQuote = false) => {
    if (lastSelection) return
    const locator = parseLocator(locatorJSON)
    locator.cfi = null
    locator.domRange = null
    let resolved = await semanticRangeForLocator(locator, true, strictQuote)
    if (!resolved || lastSelection) return
    if (resolved.content.index !== view.renderer?.primaryIndex) {
        await view.goTo(locator.href)
        resolved = await semanticRangeForLocator(locator, false, strictQuote)
        if (!resolved) return
    }
    const { content, range } = resolved
    let isVisible = false
    if (lastVisibleRange?.startContainer?.ownerDocument === content.doc) {
        try {
            isVisible = lastVisibleRange.isPointInRange(
                range.startContainer,
                range.startOffset
            ) || lastVisibleRange.isPointInRange(
                range.endContainer,
                Math.max(0, range.endOffset - 1)
            ) || range.isPointInRange(
                lastVisibleRange.startContainer,
                lastVisibleRange.startOffset
            )
        } catch {
            isVisible = false
        }
    }
    if (!isVisible && !lastSelection) await view.renderer.scrollToAnchor?.(range)
}

const performSearch = async query => {
    const sequence = incomingSequence
    view.clearSearch?.()
    const results = []
    const anchor = lastPosition?.cfi ? collapseCFI(lastPosition.cfi) : null
    for await (const result of view.search({ query, scope: 'book' })) {
        if (incomingSequence !== sequence) return []
        const items = result?.subitems ?? (result?.cfi ? [result] : [])
        for (const item of items) {
            if (typeof item?.cfi !== 'string') continue
            let index = 0
            try {
                index = view.resolveCFI(item.cfi)?.index ?? 0
            } catch {
                continue
            }
            const excerpt = item.excerpt ?? {}
            const exact = String(excerpt.match ?? query)
            const locator = {
                href: sectionHref(index),
                cfi: item.cfi,
                resourceProgression: null,
                totalProgression: totalProgressionFor(index, 0) ?? 0,
                chapterTitle: String(result.label ?? ''),
                visibleStart: null,
                exact,
                prefix: typeof excerpt.pre === 'string' ? excerpt.pre : null,
                suffix: typeof excerpt.post === 'string' ? excerpt.post : null,
                cssSelector: null,
                domRange: null,
            }
            const side = anchor ? compareCFI(collapseCFI(item.cfi), anchor) : null
            results.push({ locator, side })
        }
    }
    return results
}

const passage = visibleRange => {
    if (!visibleRange?.startContainer?.isConnected) return ''
    const range = visibleRange.cloneRange()
    const { startContainer: a, startOffset: i, endContainer: b, endOffset: j } = range
    if (a.nodeType === 3 && i > 0) {
        const before = a.data.slice(Math.max(0, i - 400), i)
        const tail = before.match(/[^.?!。？！\n]*$/u)[0]
        if (tail.length < 400) range.setStart(a, i - tail.length)
    }
    if (b.nodeType === 3 && j < b.length && !/[.?!。？！]\s*$/u.test(b.data.slice(0, j))) {
        const extra = b.data.slice(j, j + 400).match(/^[^.?!。？！\n]*[.?!。？！]/u)
        if (extra) range.setEnd(b, j + extra[0].length)
    }
    const copy = range.cloneContents()
    for (const el of copy.querySelectorAll('script,style,[hidden],[aria-hidden="true"]')) el.remove()
    for (const el of copy.querySelectorAll('p,div,li,br,h1,h2,h3,h4,h5,h6,blockquote,tr')) el.after('\n')
    return copy.textContent.trim().slice(0, 16000)
}

const currentPageText = () => passage(lastVisibleRange)

const runAutoScroll = timestamp => {
    if (!autoScrollSpeed || !view?.renderer) {
        autoScrollFrame = 0
        return
    }
    const delta = autoScrollPreviousTime
        ? Math.min(50, timestamp - autoScrollPreviousTime)
        : 0
    autoScrollPreviousTime = timestamp
    const distance = autoScrollSpeed * delta / 1000
    view.renderer.scrollBy?.(distance, distance)
    if (view.renderer.atEnd) view.next?.()
    autoScrollFrame = requestAnimationFrame(runAutoScroll)
}

const setAutoScroll = speed => {
    autoScrollSpeed = Math.max(0, speed)
    autoScrollPreviousTime = 0
    if (autoScrollFrame) cancelAnimationFrame(autoScrollFrame)
    autoScrollFrame = autoScrollSpeed ? requestAnimationFrame(runAutoScroll) : 0
}

const validatePreferences = value => {
    const keys = [
        'colors', 'narrationStyle', 'narrationStrength', 'narrationColor', 'narrationUnit',
        'fontFamily', 'customFontFamily', 'customFontCSS', 'columns', 'columnGap', 'chapterSpread',
        'fontSize', 'lineHeight', 'pageMargins', 'topMargins', 'bottomMargins',
        'paragraphSpacing', 'paragraphIndent', 'scroll', 'publisherStyles', 'justified', 'hyphenation',
        'wordSpacing', 'letterSpacing', 'bionic', 'direction', 'verticalWriting', 'dialogue', 'blend', 'filter',
        'studio', 'fontTags', 'highlightOpacity',
    ]
    if (!hasExactKeys(value, keys)) throw new TypeError('Preference schema is invalid')
    const colors = value.colors
    if (!isRecord(colors) || !hasExactKeys(colors, ['background', 'foreground', 'link', 'scheme'])
        || !['light', 'dark'].includes(colors.scheme)
        || ![colors.background, colors.foreground, colors.link, value.narrationColor]
            .every(color => typeof color === 'string' && /^#[0-9a-f]{6}$/iu.test(color))) {
        throw new TypeError('Reader colors are invalid')
    }
    if (!['fill', 'underline'].includes(value.narrationStyle)
        || !['auto', 'sentenceOnly', 'paragraph', 'wordOnly'].includes(value.narrationUnit)
        || !Number.isFinite(value.narrationStrength) || value.narrationStrength < 0.15 || value.narrationStrength > 0.8) {
        throw new TypeError('Narration focus is invalid')
    }
    if (!['serif', 'sansSerif', 'openDyslexic', 'duospace'].includes(value.fontFamily)) {
        throw new TypeError('Font family is invalid')
    }
    if (!Number.isFinite(value.columnGap) || value.columnGap < 0 || value.columnGap > 80) throw new TypeError('Invalid column gap')
    if (typeof value.chapterSpread !== 'boolean' || !['auto', 'one', 'two'].includes(value.columns)) {
        throw new TypeError('Column mode is invalid')
    }
    if (!['auto', 'ltr', 'rtl'].includes(value.direction)) {
        throw new TypeError('Direction is invalid')
    }
    for (const key of [
        'fontSize', 'lineHeight', 'pageMargins', 'topMargins', 'bottomMargins',
        'paragraphSpacing', 'paragraphIndent', 'wordSpacing', 'letterSpacing',
    ]) boundedNumber(value[key], -1000, 1000)
    for (const key of ['scroll', 'publisherStyles', 'justified', 'hyphenation', 'bionic']) {
        if (typeof value[key] !== 'boolean') throw new TypeError(`${key} must be a boolean`)
    }
    optionalString(value.customFontFamily)
    optionalString(value.customFontCSS)
    if (![null, 'multiply', 'screen'].includes(value.blend)
        || !['none', 'dim', 'invert'].includes(value.filter)
        || (value.dialogue !== null && (typeof value.dialogue !== 'string'
            || !/^rgba\(\d{1,3},\d{1,3},\d{1,3},0\.\d{2}\)$/.test(value.dialogue)))) {
        throw new TypeError('Reading focus is invalid')
    }
    if (!Number.isFinite(value.highlightOpacity) || value.highlightOpacity < 0.1 || value.highlightOpacity > 0.9
        || typeof value.fontTags !== 'boolean'
        || (value.studio !== null && (typeof value.studio !== 'string' || value.studio.length > 12000
            || /url\(|@import|@namespace|@font-face|expression\(|javascript:|behavior:|-moz-binding|image-set\(|<\/|<!--|\\/i
                .test(value.studio.replace(/\s+/g, ''))))) {
        throw new TypeError('Reader studio is invalid')
    }
    if (value.verticalWriting !== null && typeof value.verticalWriting !== 'boolean') {
        throw new TypeError('Vertical writing must be a boolean or null')
    }
    return value
}

const validateAnnotations = value => {
    if (!Array.isArray(value)) throw new TypeError('Annotations must be an array')
    return value.map(annotation => {
        if (!hasExactKeys(annotation, ['id', 'locatorJSON', 'text', 'color', 'style', 'hasNote'])) {
            throw new TypeError('Annotation schema is invalid')
        }
        if (typeof annotation.id !== 'string'
            || typeof annotation.locatorJSON !== 'string'
            || typeof annotation.text !== 'string'
            || typeof annotation.color !== 'string'
            || typeof annotation.hasNote !== 'boolean'
            || !['highlight', 'underline', 'strikethrough', 'squiggly'].includes(annotation.style)) {
            throw new TypeError('Annotation value is invalid')
        }
        return annotation
    })
}

const command = async envelope => {
    if (!hasExactKeys(envelope, ['version', 'capability', 'sequence', 'type', 'payload'])
        || envelope.version !== BRIDGE_VERSION
        || envelope.capability !== capability
        || !Number.isSafeInteger(envelope.sequence)
        || envelope.sequence <= incomingSequence
        || typeof envelope.type !== 'string'
        || !isRecord(envelope.payload)) {
        throw new TypeError('Command envelope is invalid')
    }
    incomingSequence = envelope.sequence
    const payload = envelope.payload
    switch (envelope.type) {
    case 'restore':
        if (!hasExactKeys(payload, ['locatorJSON', 'animated'])
            || typeof payload.animated !== 'boolean') {
            throw new TypeError('Restore payload is invalid')
        }
        return {
            restored: await restoreLocator(payload.locatorJSON, payload.animated),
        }
    case 'next':
        if (!hasExactKeys(payload, ['animated'])
            || typeof payload.animated !== 'boolean') {
            throw new TypeError('Next payload is invalid')
        }
        await withNavigationAnimation(payload.animated, () => view.next())
        return { moved: true }
    case 'previous':
        if (!hasExactKeys(payload, ['animated'])
            || typeof payload.animated !== 'boolean') {
            throw new TypeError('Previous payload is invalid')
        }
        await withNavigationAnimation(payload.animated, () => view.prev())
        return { moved: true }
    case 'pageDragEnd':
        if (!hasExactKeys(payload, ['velocityX', 'velocityY'])) {
            throw new TypeError('Page-drag-end payload is invalid')
        }
        if (preferences.scroll || lastSelection) return { completed: false }
        {
            const renderer = view.renderer
            const wasAnimated = renderer.hasAttribute('animated')
            renderer.setAttribute('animated', '')
            renderer.snap(
                boundedNumber(payload.velocityX, -5, 5),
                boundedNumber(payload.velocityY, -5, 5)
            )
            renderer.toggleAttribute('animated', wasAnimated)
            return { completed: true }
        }
    case 'href':
        if (!hasExactKeys(payload, ['href', 'animated'])
            || typeof payload.href !== 'string'
            || typeof payload.animated !== 'boolean') {
            throw new TypeError('Href payload is invalid')
        }
        {
            const resolved = await withNavigationAnimation(
                payload.animated,
                () => view.goTo(payload.href)
            )
            return {
                moved: Number.isInteger(resolved?.index) && resolved.index >= 0,
            }
        }
    case 'fraction':
        if (!hasExactKeys(payload, ['fraction', 'animated'])
            || typeof payload.animated !== 'boolean') {
            throw new TypeError('Fraction payload is invalid')
        }
        await withNavigationAnimation(
            payload.animated,
            () => view.goToFraction(boundedNumber(payload.fraction, 0, 1))
        )
        return { moved: true }
    case 'preferences':
        if (!hasExactKeys(payload, ['preferences'])) {
            throw new TypeError('Preferences payload is invalid')
        }
        await applyPreferenceCommand(validatePreferences(payload.preferences))
        return { applied: true }
    case 'clearSelection':
        if (!hasExactKeys(payload, [])) throw new TypeError('Clear-selection payload is invalid')
        clearSelection()
        return { cleared: true }
    case 'tapAt':
        if (!hasExactKeys(payload, ['x', 'y']) || !Number.isFinite(payload.x) || !Number.isFinite(payload.y)) {
            throw new TypeError('Tap payload is invalid')
        }
        if (activateLinkAt(payload.x, payload.y)) {
            return { linkHandled: true, annotationId: null, illustration: null }
        }
        {
            const annotationId = annotationIdAt(payload.x, payload.y)
            if (annotationId !== null) return { linkHandled: false, annotationId, illustration: null }
        }
        return { linkHandled: false, annotationId: null, illustration: illustrationAt(payload.x, payload.y) }
    case 'refreshSelection':
        if (!hasExactKeys(payload, [])) throw new TypeError('Refresh-selection payload is invalid')
        emitSelection()
        return { available: lastSelection !== null }
    case 'annotations':
        if (!hasExactKeys(payload, ['annotations'])) {
            throw new TypeError('Annotations payload is invalid')
        }
        await drawAnnotations(validateAnnotations(payload.annotations))
        return { applied: true }
    case 'search':
        if (!hasExactKeys(payload, ['query']) || typeof payload.query !== 'string') {
            throw new TypeError('Search payload is invalid')
        }
        return { results: await performSearch(payload.query.trim()) }
    case 'clearSearch':
        if (!hasExactKeys(payload, [])) throw new TypeError('Clear-search payload is invalid')
        view.clearSearch?.()
        return { cleared: true }
    case 'autoScroll':
        if (!hasExactKeys(payload, ['pointsPerSecond'])) {
            throw new TypeError('Auto-scroll payload is invalid')
        }
        setAutoScroll(boundedNumber(payload.pointsPerSecond, 0, 500))
        return { applied: true }
    case 'pageText':
        if (!hasExactKeys(payload, [])) throw new TypeError('Page-text payload is invalid')
        return { text: currentPageText() }
    case 'flush':
        if (!hasExactKeys(payload, [])) throw new TypeError('Flush payload is invalid')
        return { locator: lastPosition }
    case 'ttsStart':
        if (!hasExactKeys(payload, [])) throw new TypeError('TTS-start payload is invalid')
        return { locator: ttsStartPosition() }
    case 'ttsAt':
        if (!hasExactKeys(payload, ['x', 'y'])) throw new TypeError('TTS-at payload is invalid')
        return {
            locator: ttsPositionAtPoint(
                boundedNumber(payload.x, 0, 10000),
                boundedNumber(payload.y, 0, 10000)
            ),
        }
    case 'handoff': {
        if (!hasExactKeys(payload, ['locatorJSON']) || typeof payload.locatorJSON !== 'string') {
            throw new TypeError('Handoff payload is invalid')
        }
        const match = await semanticRangeForLocator(parseLocator(payload.locatorJSON), false, true)
        emphasize(match?.range, 'enve-handoff')
        return { applied: true }
    }
    case 'tts':
        if (!hasExactKeys(payload, ['locatorJSON'])) throw new TypeError('TTS payload is invalid')
        optionalString(payload.locatorJSON)
        return await applyTTSLocator(payload.locatorJSON)
    case 'ttsFollow':
        if (!hasExactKeys(payload, ['locatorJSON']) || typeof payload.locatorJSON !== 'string') {
            throw new TypeError('TTS follow payload is invalid')
        }
        await followTTSLocator(payload.locatorJSON)
        return { applied: true }
    case 'readAlong':
        if (!hasExactKeys(payload, ['locatorJSON', 'color'])
            || typeof payload.color !== 'string'
            || !/^#[0-9a-f]{6}$/iu.test(payload.color)) {
            throw new TypeError('Read-along payload is invalid')
        }
        optionalString(payload.locatorJSON)
        return await applyReadAlongLocator(payload.locatorJSON, payload.color)
    case 'readAlongWord':
        if (!hasExactKeys(payload, ['locatorJSON', 'color'])
            || typeof payload.color !== 'string'
            || !/^#[0-9a-f]{6}$/iu.test(payload.color)) {
            throw new TypeError('Read-along word payload is invalid')
        }
        optionalString(payload.locatorJSON)
        return await applyReadAlongWordLocator(payload.locatorJSON, payload.color)
    case 'readAlongFollow':
        if (!hasExactKeys(payload, ['locatorJSON']) || typeof payload.locatorJSON !== 'string') {
            throw new TypeError('Read-along follow payload is invalid')
        }
        await followTTSLocator(payload.locatorJSON, true)
        return { applied: true }
    case 'teardown':
        if (!hasExactKeys(payload, [])) throw new TypeError('Teardown payload is invalid')
        setAutoScroll(0)
        lastVisibleRange = null
        for (const cleanup of selectionCleanups.splice(0)) cleanup()
        prefetchChapter?.(null)
        prefetchChapter = null
        view?.close?.()
        book?.destroy?.()
        view = null
        book = null
        return { closed: true }
    default:
        throw new TypeError('Unknown command')
    }
}

// Drag steps arrive fire-and-forget from the native pan gesture, outside the sequenced command envelope.
const pageDrag = (suppliedCapability, deltaX, deltaY) => {
    if (suppliedCapability !== capability || !initialized || preferences.scroll || lastSelection) return
    view.renderer.scrollBy(boundedNumber(deltaX, -2000, 2000), boundedNumber(deltaY, -2000, 2000))
}

Object.defineProperty(globalThis, 'EnveFoliateRuntime', {
    configurable: false,
    enumerable: false,
    writable: false,
    value: Object.freeze({ command, pageDrag }),
})

const openLocalEPUB = async ({ size, chunkSize }) => {
    const read = async (start, end) => {
        const bytes = new Uint8Array(end - start)
        for (let offset = start; offset < end; offset += chunkSize) {
            const count = Math.min(chunkSize, end - offset)
            const response = await fetch(`/book/epub-range/${offset}/${count}`, { cache: 'no-store', credentials: 'omit' })
            if (!response.ok) throw new Error('Local EPUB range could not be read')
            const chunk = await response.arrayBuffer()
            if (chunk.byteLength !== count) throw new Error('Local EPUB range is incomplete')
            bytes.set(new Uint8Array(chunk), offset - start)
        }
        return bytes.buffer
    }
    // Foliate's ZIP loader only needs the file size and BlobReader's byte-slice interface.
    const file = {
        size,
        slice: (start = 0, end = size) => ({ arrayBuffer: () => read(start, Math.min(end, size)) }),
        arrayBuffer: () => read(0, size),
    }
    const { configure, ZipReader, BlobReader, TextWriter, BlobWriter } = await import('./foliate/vendor/zip.js')
    configure({ useWebWorkers: false })
    const zip = new ZipReader(new BlobReader(file))
    const entries = new Map((await zip.getEntries()).map(entry => [entry.filename, entry]))
    const readText = path => entries.get(path)?.getData(new TextWriter()) ?? null
    const scheduleIdle = window.requestIdleCallback?.bind(window) ?? (work => setTimeout(work, 150))
    const cancelIdle = window.cancelIdleCallback?.bind(window) ?? clearTimeout
    let warm = null
    prefetchChapter = path => {
        if ((warm?.path ?? null) === path) return
        if (warm?.ticket != null) cancelIdle(warm.ticket)
        warm?.controller.abort()
        warm = null
        performance.clearMarks('enve-next-chapter-ready')
        const entry = entries.get(path)
        if (!(entry?.uncompressedSize > 0 && entry.uncompressedSize <= 512 * 1024) || document.hidden) return
        const request = { path, controller: new AbortController(), ticket: null, text: null }
        warm = request
        request.ticket = scheduleIdle(() => {
            request.ticket = null
            if (document.hidden) {
                warm = null
                return
            }
            request.text = entry.getData(new TextWriter(), { signal: request.controller.signal })
                .then(text => {
                    if (warm === request && text != null) performance.mark('enve-next-chapter-ready')
                    return text
                })
                .catch(() => null)
        })
    }
    return new EPUB({
        loadText: async path => {
            if (warm?.path !== path) return readText(path)
            if (warm.ticket != null) {
                cancelIdle(warm.ticket)
                warm.ticket = null
                warm.text = readText(path)
            }
            return (await warm.text) ?? readText(path)
        },
        loadBlob: (path, type) => entries.get(path)?.getData(new BlobWriter(type)) ?? null,
        getSize: path => entries.get(path)?.uncompressedSize ?? 0,
    }).init()
}

const loadSessionBook = async (streaming, fileExtension, localEPUB) => {
    if (streaming === null) {
        if (fileExtension === 'epub') {
            if (!hasExactKeys(localEPUB, ['size', 'chunkSize'])
                || !Number.isSafeInteger(localEPUB.size) || localEPUB.size <= 0
                || !Number.isSafeInteger(localEPUB.chunkSize) || localEPUB.chunkSize <= 0) {
                throw new Error('Local EPUB session is invalid')
            }
            return openLocalEPUB(localEPUB)
        }
        if (!['fb2', 'azw3'].includes(fileExtension)) {
            throw new Error('Reader file type is invalid')
        }
        const bookResponse = await fetch(`/book/current.${fileExtension}`, { cache: 'no-store', credentials: 'omit' })
        if (!bookResponse.ok) {
            throw new Error('Local reader resources could not be loaded')
        }
        const blob = await bookResponse.blob()
        const mediaType = {
            fb2: 'application/x-fictionbook+xml',
            azw3: 'application/vnd.amazon.mobi8-ebook',
        }[fileExtension]
        const file = new File([blob], `current.${fileExtension}`, { type: mediaType })
        return makeBook(file)
    }
    if (!isRecord(streaming) || !hasExactKeys(streaming, ['sizes']) || !isRecord(streaming.sizes)) {
        throw new Error('Reader session schema is invalid')
    }
    const sizes = streaming.sizes
    const resourceURL = path =>
        '/book/resource/' + String(path).split('/').map(encodeURIComponent).join('/')
    const loadText = async path => {
        if (!Object.hasOwn(sizes, path)) return null
        const response = await fetch(resourceURL(path), { cache: 'no-store', credentials: 'omit' })
        return response.ok ? response.text() : null
    }
    const loadBlob = async path => {
        if (!Object.hasOwn(sizes, path)) return null
        const response = await fetch(resourceURL(path), { cache: 'no-store', credentials: 'omit' })
        return response.ok ? response.blob() : null
    }
    const getSize = path => Number(sizes[String(path)]) || 0
    return new EPUB({ loadText, loadBlob, getSize }).init()
}

const boot = async () => {
    if (!nativeHandler || !capability || !handlerName) {
        throw new Error('Native bridge configuration is unavailable')
    }
    const sessionResponse = await fetch('/session.json', { cache: 'no-store', credentials: 'omit' })
    if (!sessionResponse.ok) {
        throw new Error('Local reader resources could not be loaded')
    }
    const session = await sessionResponse.json()
    if (!hasExactKeys(session, [
        'version', 'initialLocatorJSON', 'initialProgression', 'preferences', 'annotations', 'fileExtension', 'streaming', 'localEPUB',
    ]) || session.version !== BRIDGE_VERSION) {
        throw new Error('Reader session schema is invalid')
    }
    preferences = validatePreferences(session.preferences)
    const annotations = validateAnnotations(session.annotations)
    book = await loadSessionBook(session.streaming, session.fileExtension, session.localEPUB)
    if (session.fileExtension !== 'fb2') installPublicationTransform(book)

    view = document.createElement('foliate-view')
    document.querySelector('#reader').replaceChildren(view)
    view.addEventListener('relocate', event => {
        lastVisibleRange = event.detail?.range ?? null
        lastPosition = relocationPosition(event.detail)
        lastRelocationReason = pendingRendererRelocationReason
        pendingRendererRelocationReason = null
        if (initialized) {
            post('relocate', {
                locator: lastPosition,
                reason: lastRelocationReason,
            })
            updateChapterPrefetch(event.detail)
        }
    })
    view.addEventListener('load', event => attachDocumentListeners(event.detail?.doc))
    view.addEventListener('create-overlay', () => {
        for (const content of view.renderer?.getContents?.() ?? []) {
            attachDocumentListeners(content.doc)
        }
        renderAnnotations().catch(postError)
        // The renderer publishes the new section's contents after this event returns.
        Promise.resolve().then(drawTTSHighlight).catch(postError)
        Promise.resolve().then(drawReadAlongHighlight).then(drawReadAlongWordHighlight).catch(postError)
    })
    view.addEventListener('draw-annotation', event => {
        const { annotation, draw } = event.detail
        const style = annotation.style
        const renderer = style === 'underline'
            ? Overlayer.underline
            : style === 'strikethrough'
                ? Overlayer.strikethrough
                : style === 'squiggly'
                    ? Overlayer.squiggly
                    : Overlayer.highlight
        const rendererWithNote = (rects, options) => {
            const group = renderer(rects, options)
            if (style === 'highlight') group.style.opacity = String(preferences.highlightOpacity)
            if (!annotation.hasNote || !rects.length) return group
            const first = rects[0]
            const badge = group.ownerDocument.createElementNS(
                'http://www.w3.org/2000/svg',
                'circle'
            )
            badge.setAttribute('cx', String(first.left + first.width))
            badge.setAttribute('cy', String(first.top))
            badge.setAttribute('r', '4')
            badge.setAttribute('fill', annotation.color)
            badge.setAttribute('stroke', '#000000')
            badge.setAttribute('stroke-width', '1')
            group.append(badge)
            return group
        }
        draw(rendererWithNote, { color: annotation.color })
    })
    view.addEventListener('show-annotation', event => {
        const annotation = annotationByCFI.get(event.detail?.value)
        if (annotation) post('annotationActivated', { id: annotation.id })
    })
    view.addEventListener('external-link', event => {
        event.preventDefault()
        const href = event.detail?.href
        if (typeof href === 'string' && isNetworkURL(href)) {
            post('externalLink', { url: href })
        }
    })
    view.addEventListener('link', event => {
        const handled = footnotes.handle(book, event)
        if (!handled) {
            if (lastPosition) post('internalLink', { locator: lastPosition })
            return
        }
        handled.catch(error => {
            console.error('Footnote popup failed', error)
            closeFootnote()
            if (lastPosition) post('internalLink', { locator: lastPosition })
            view.goTo(event.detail?.href)
        })
    })

    await view.open(book)
    captureRendererRelocationReason()
    applyPreferences(preferences)
    await drawAnnotations(annotations)
    if (typeof session.initialLocatorJSON === 'string' && session.initialLocatorJSON) {
        const restored = await restoreLocator(session.initialLocatorJSON)
        if (!restored) await view.goToFraction(session.initialProgression)
        else emphasize(firstTextRange(lastVisibleRange), 'enve-resume')
    } else {
        await view.goToFraction(session.initialProgression)
    }
    for (const content of view.renderer?.getContents?.() ?? []) {
        attachDocumentListeners(content.doc)
    }
    initialized = true
    const renderedContents = view.renderer?.getContents?.() ?? []
    const supportsBionic = renderedContents.length > 0 && renderedContents.every(content => {
        const win = content.doc.defaultView
        return Boolean(win?.Highlight && win.CSS?.highlights)
    })
    if (!supportsBionic
        || typeof view.next !== 'function'
        || typeof view.prev !== 'function'
        || typeof view.goTo !== 'function'
        || typeof view.goToFraction !== 'function'
        || typeof view.getCFI !== 'function'
        || typeof view.resolveCFI !== 'function'
        || typeof view.getSectionFractions !== 'function'
        || typeof view.addAnnotation !== 'function'
        || typeof view.deleteAnnotation !== 'function'
        || typeof view.search !== 'function'
        || typeof view.clearSearch !== 'function'
        || typeof view.deselect !== 'function'
        || typeof view.close !== 'function'
        || typeof view.renderer?.setStyles !== 'function'
        || typeof view.renderer?.getContents !== 'function'
        || typeof view.renderer?.scrollBy !== 'function'
        || typeof view.renderer?.snap !== 'function'
        || typeof view.renderer?.render !== 'function'
        || !Array.isArray(book.sections)
        || (session.fileExtension === 'epub'
            && typeof book.transformTarget?.addEventListener !== 'function')) {
        throw new Error('The Foliate runtime does not provide the required reader capabilities')
    }
    if (lastPosition) {
        post('relocate', {
            locator: lastPosition,
            reason: lastRelocationReason,
        })
    }
    post('ready', { capabilities: REQUIRED_CAPABILITIES })
    updateChapterPrefetch()
}

boot().catch(postError)
