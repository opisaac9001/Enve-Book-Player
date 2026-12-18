package com.enve.app.ui.screens.reader

import kotlin.math.abs

internal data class PdfTextLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

internal enum class PdfPageFlag(val label: String) {
    COLUMNS("Columns reordered"),
    SPARSE("Sparse text"),
    NEEDS_OCR("Needs OCR"),
    COMPLEX("Original regions kept"),
    RECOGNIZED("Text recognized"),
}

internal data class PdfBand(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

internal sealed interface PdfReflowBlock {
    val page: Int

    data class Boundary(override val page: Int) : PdfReflowBlock
    data class Paragraph(override val page: Int, val text: String, val band: PdfBand? = null) : PdfReflowBlock
    data class Region(override val page: Int, val top: Float, val bottom: Float, val caption: String) : PdfReflowBlock
}

internal data class PdfReflowPage(val page: Int, val blocks: List<PdfReflowBlock>, val flags: Set<PdfPageFlag>)

internal enum class PdfView { ORIGINAL, REFLOW }

internal data class PdfReflowUiState(
    val view: PdfView = PdfView.ORIGINAL,
    val supported: Boolean = true,
    val sample: List<PdfReflowPage>? = null,
    val convertedCount: Int = 0,
    val blocks: List<PdfReflowBlock> = emptyList(),
    val complete: Boolean = false,
    val converting: Boolean = false,
    val failed: String? = null,
    val derivedBytes: Long = 0,
    val anchor: Int = 0,
    val returnAnchor: Int? = null,
    val extractionAllowed: Boolean = true,
    val focus: Int? = null,
    val focusSerial: Int = 0,
) {
    val readable: Boolean get() = complete || (converting && blocks.isNotEmpty())
}

internal object PdfReflow {
    private const val SPARSE_CHARS = 250
    private const val FIGURE_GAP = 0.12f
    private const val CAPTION_GAP = 0.05f
    private const val TABLE_MIN_CELLS = 3
    private const val TABLE_CELL_WIDTH = 0.35f
    private const val TABLE_GUTTER = 0.015f
    private const val TABLE_CELL_CHARS = 24
    private val captionPattern = Regex("^(fig\\.?|figure|table|equation|eq\\.|chart|plate)\\s*[\\dIVX]", RegexOption.IGNORE_CASE)
    private val folioPattern = Regex("^(page\\s*)?[\\dIVXLCivxlc]{1,6}$")
    private val mathSymbols = "∑∫√±≤≥≠∞∂∆∇∈∉⊂⊆∪∩≈≡→⇒×÷^_=<>|"

    fun samplePages(pageCount: Int): List<Int> = when {
        pageCount <= 0 -> emptyList()
        pageCount <= 2 -> List(pageCount) { it }
        else -> listOf(pageCount / 3, pageCount * 2 / 3).distinct()
    }

    fun page(index: Int, lines: List<PdfTextLine>, geometric: Boolean, imageCount: Int): PdfReflowPage {
        val clean = lines.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() && !folioPattern.matches(it.text) }
        val chars = clean.sumOf { it.text.length }
        if (chars == 0) return keepOriginal(index, PdfPageFlag.NEEDS_OCR)
        val flags = mutableSetOf<PdfPageFlag>()
        if (chars < SPARSE_CHARS) flags += PdfPageFlag.SPARSE
        if (!geometric) return PdfReflowPage(index, listOf(PdfReflowBlock.Boundary(index)) + paragraphs(index, clean, false), flags)
        val tables = tables(clean)
        val tableLines = tables.flatten().toSet()
        val (ordered, columns) = orderColumns(clean.filterNot { it in tableLines }) ?: return keepOriginal(index, PdfPageFlag.COLUMNS)
        if (columns) flags += PdfPageFlag.COLUMNS
        val blocks = mutableListOf<PdfReflowBlock>(PdfReflowBlock.Boundary(index))
        val prose = mutableListOf<PdfTextLine>()
        val pendingTables = ArrayDeque(tables.sortedBy { table -> table.minOf { it.top } })
        fun emitTable(table: List<PdfTextLine>) {
            val caption = prose.lastOrNull()?.takeIf { captionPattern.containsMatchIn(it.text) }?.also { prose.removeAt(prose.lastIndex) }
            blocks += paragraphs(index, prose, true).also { prose.clear() }
            blocks += PdfReflowBlock.Region(index, table.minOf { it.top }, table.maxOf { it.bottom }, caption?.text.orEmpty())
            flags += PdfPageFlag.COMPLEX
        }
        var i = 0
        while (i < ordered.size) {
            val line = ordered[i]
            while (pendingTables.isNotEmpty() && pendingTables.first().minOf { it.top } <= line.top) emitTable(pendingTables.removeFirst())
            val trailing = blocks.lastOrNull() as? PdfReflowBlock.Region
            if (prose.isEmpty() && trailing != null && trailing.caption.isEmpty() && captionPattern.containsMatchIn(line.text) &&
                line.top - trailing.bottom in 0f..CAPTION_GAP
            ) {
                blocks[blocks.lastIndex] = trailing.copy(caption = line.text)
                i++
                continue
            }
            val previous = ordered.getOrNull(i - 1)
            val coveredGap = prose.isEmpty() && (blocks.last() as? PdfReflowBlock.Region)?.let { it.bottom > line.top - FIGURE_GAP } == true
            if (imageCount > 0 && previous != null && !coveredGap && line.top - previous.bottom > FIGURE_GAP) {
                blocks += paragraphs(index, prose, true).also { prose.clear() }
                val caption = line.text.takeIf { captionPattern.containsMatchIn(it) }
                blocks += PdfReflowBlock.Region(index, previous.bottom, line.top, caption.orEmpty())
                flags += PdfPageFlag.COMPLEX
                if (caption != null) { i++; continue }
            }
            if (isComplex(line.text)) {
                var end = i
                while (end + 1 < ordered.size && isComplex(ordered[end + 1].text)) end++
                val group = ordered.subList(i, end + 1)
                val captionLine = ordered.getOrNull(end + 1)?.takeIf { captionPattern.containsMatchIn(it.text) }
                    ?: prose.lastOrNull()?.takeIf { captionPattern.containsMatchIn(it.text) }?.also { prose.removeAt(prose.lastIndex) }
                blocks += paragraphs(index, prose, true).also { prose.clear() }
                blocks += PdfReflowBlock.Region(index, group.minOf { it.top }, group.maxOf { it.bottom }, captionLine?.text.orEmpty())
                flags += PdfPageFlag.COMPLEX
                i = end + if (captionLine != null && captionLine === ordered.getOrNull(end + 1)) 2 else 1
                continue
            }
            prose += line
            i++
        }
        while (pendingTables.isNotEmpty()) emitTable(pendingTables.removeFirst())
        blocks += paragraphs(index, prose, true)
        return PdfReflowPage(index, blocks, flags)
    }

    private fun tables(lines: List<PdfTextLine>): List<List<PdfTextLine>> {
        if (lines.size < TABLE_MIN_CELLS * 2) return emptyList()
        val height = lines.map { it.bottom - it.top }.sorted()[lines.size / 2].coerceAtLeast(0.002f)
        val rows = mutableListOf<MutableList<PdfTextLine>>()
        lines.sortedBy { it.top }.forEach { line ->
            val row = rows.lastOrNull()
            if (row != null && abs(line.top - row.first().top) < height * 0.5f) row += line else rows += mutableListOf(line)
        }
        val result = mutableListOf<List<PdfTextLine>>()
        val run = mutableListOf<PdfTextLine>()
        var runRows = 0
        rows.forEach { row ->
            if (tabular(row)) {
                run += row
                runRows++
            } else {
                if (runRows >= 2) result += run.toList()
                run.clear()
                runRows = 0
            }
        }
        if (runRows >= 2) result += run.toList()
        return result
    }

    private fun tabular(row: List<PdfTextLine>): Boolean {
        if (row.size < TABLE_MIN_CELLS) return false
        val cells = row.sortedBy { it.left }
        return cells.all { it.right - it.left < TABLE_CELL_WIDTH } &&
            cells.zipWithNext().all { (a, b) -> b.left - a.right > TABLE_GUTTER } &&
            cells.count { it.text.length <= TABLE_CELL_CHARS } * 2 >= cells.size
    }

    fun recognized(index: Int, lines: List<PdfTextLine>): PdfReflowPage {
        val page = page(index, lines, geometric = true, imageCount = 0)
        return if (PdfPageFlag.NEEDS_OCR in page.flags) page else page.copy(flags = page.flags + PdfPageFlag.RECOGNIZED)
    }

    fun merge(pages: List<PdfReflowPage>, recognized: Map<Int, PdfReflowPage>): List<PdfReflowPage> = pages.map { page ->
        recognized[page.page]?.takeIf { PdfPageFlag.NEEDS_OCR in page.flags || textLength(it) > textLength(page) } ?: page
    }

    private fun textLength(page: PdfReflowPage): Int = page.blocks.sumOf { (it as? PdfReflowBlock.Paragraph)?.text?.length ?: 0 }

    fun blockAt(blocks: List<PdfReflowBlock>, page: Int, x: Float, y: Float): Int? = blocks.indexOfFirst { block ->
        block.page == page && when (block) {
            is PdfReflowBlock.Paragraph -> block.band?.contains(x, y) == true
            is PdfReflowBlock.Region -> y in block.top..block.bottom
            is PdfReflowBlock.Boundary -> false
        }
    }.takeIf { it >= 0 }

    fun isComplex(text: String): Boolean {
        if (text.length < 3) return false
        val letters = text.count { it.isLetter() }
        val math = text.count { it in mathSymbols }
        return math >= 2 || letters.toFloat() / text.count { !it.isWhitespace() } < 0.45f
    }

    private fun keepOriginal(index: Int, flag: PdfPageFlag) =
        PdfReflowPage(index, listOf(PdfReflowBlock.Boundary(index), PdfReflowBlock.Region(index, 0f, 1f, "")), setOf(flag))

    private fun orderColumns(lines: List<PdfTextLine>): Pair<List<PdfTextLine>, Boolean>? {
        val byTop = lines.sortedBy { it.top }
        val left = byTop.filter { it.right <= 0.52f && it.right - it.left < 0.5f }
        val right = byTop.filter { it.left >= 0.48f && it.right - it.left < 0.5f }
        if (left.size < 4 || right.size < 4 || left.size + right.size < lines.size * 0.6f) return byTop to false
        val spanning = byTop - (left + right).toSet()
        val columnTop = minOf(left.first().top, right.first().top)
        val columnBottom = maxOf(left.last().bottom, right.last().bottom)
        if (spanning.any { it.top > columnTop && it.bottom < columnBottom }) return null
        return spanning.filter { it.top <= columnTop } + left + right + spanning.filter { it.top > columnTop } to true
    }

    private fun paragraphs(index: Int, lines: List<PdfTextLine>, geometric: Boolean): List<PdfReflowBlock> {
        if (lines.isEmpty()) return emptyList()
        val lineHeight = lines.map { it.bottom - it.top }.sorted()[lines.size / 2]
        val fullWidth = lines.maxOf { it.right - it.left }
        val result = mutableListOf<PdfReflowBlock>()
        val current = StringBuilder()
        var band: PdfBand? = null
        lines.forEachIndexed { i, line ->
            if (current.isNotEmpty()) {
                if (current.endsWith('-') && line.text.first().isLowerCase()) current.setLength(current.length - 1) else current.append(' ')
            }
            current.append(line.text)
            if (geometric) {
                band = band?.let { PdfBand(minOf(it.left, line.left), minOf(it.top, line.top), maxOf(it.right, line.right), maxOf(it.bottom, line.bottom)) }
                    ?: PdfBand(line.left, line.top, line.right, line.bottom)
            }
            val next = lines.getOrNull(i + 1)
            val gapBreak = geometric && next != null && next.top - line.bottom > lineHeight * 0.9f
            val shortEnd = line.text.last() in ".?!:\"”’)" && line.right - line.left < fullWidth * 0.85f
            if (next == null || gapBreak || shortEnd) {
                result += PdfReflowBlock.Paragraph(index, current.toString(), band)
                current.clear()
                band = null
            }
        }
        return result
    }

    fun encode(pages: List<PdfReflowPage>): String = buildString {
        pages.forEach { page ->
            page.blocks.forEach { block ->
                when (block) {
                    is PdfReflowBlock.Boundary -> append("B\t${block.page}\t${page.flags.joinToString(",") { it.name }}")
                    is PdfReflowBlock.Paragraph -> {
                        append("P\t${block.page}\t${escape(block.text)}")
                        block.band?.let { append("\t${it.left}\t${it.top}\t${it.right}\t${it.bottom}") }
                    }
                    is PdfReflowBlock.Region -> append("R\t${block.page}\t${block.top}\t${block.bottom}\t${escape(block.caption)}")
                }
                append('\n')
            }
        }
    }

    fun decode(data: String): List<PdfReflowPage> {
        val pages = mutableListOf<PdfReflowPage>()
        data.lineSequence().filter { it.isNotEmpty() }.forEach { row ->
            val parts = row.split('\t')
            val page = parts[1].toInt()
            when (parts[0]) {
                "B" -> pages += PdfReflowPage(
                    page,
                    listOf(PdfReflowBlock.Boundary(page)),
                    parts[2].split(',').filter { it.isNotEmpty() }.map { PdfPageFlag.valueOf(it) }.toSet(),
                )
                "P" -> pages[pages.lastIndex] = pages.last().let {
                    val band = if (parts.size >= 7) PdfBand(parts[3].toFloat(), parts[4].toFloat(), parts[5].toFloat(), parts[6].toFloat()) else null
                    it.copy(blocks = it.blocks + PdfReflowBlock.Paragraph(page, unescape(parts[2]), band))
                }
                "R" -> pages[pages.lastIndex] = pages.last().let {
                    it.copy(blocks = it.blocks + PdfReflowBlock.Region(page, parts[2].toFloat(), parts[3].toFloat(), unescape(parts[4])))
                }
            }
        }
        return pages
    }

    fun escape(text: String) = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    fun unescape(text: String) = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                append(when (text[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> text[i + 1] })
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}
