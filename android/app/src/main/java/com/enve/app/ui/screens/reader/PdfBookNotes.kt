package com.enve.app.ui.screens.reader

internal enum class PdfDirectionChoice(val label: String) {
    AUTO("Automatic"),
    LEFT_TO_RIGHT("Left to right"),
    RIGHT_TO_LEFT("Right to left"),
    ;

    fun rightToLeft(document: Boolean): Boolean = when (this) {
        AUTO -> document
        LEFT_TO_RIGHT -> false
        RIGHT_TO_LEFT -> true
    }
}

internal enum class PdfMarkKind { BOOKMARK, HIGHLIGHT }

internal data class PdfMarkPlacement(val page: Int, val ordinal: Int)

internal data class PdfMark(
    val id: String,
    val kind: PdfMarkKind,
    val page: Int,
    val quote: String,
    val createdAt: Long,
    val band: PdfBand? = null,
    val placement: PdfMarkPlacement? = null,
    val kept: Boolean = false,
)

internal data class PdfScanRange(val first: Int, val last: Int, val deskew: Boolean, val trim: Boolean, val recognize: Boolean) {
    operator fun contains(page: Int): Boolean = page in first..last
}

internal data class PdfBookNotes(
    val direction: PdfDirectionChoice = PdfDirectionChoice.AUTO,
    val marks: List<PdfMark> = emptyList(),
    val scans: List<PdfScanRange> = emptyList(),
) {
    fun scanFor(page: Int): PdfScanRange? = scans.lastOrNull { page in it }

    fun bookmark(page: Int): PdfMark? = marks.firstOrNull { it.kind == PdfMarkKind.BOOKMARK && it.page == page }
}

internal enum class PdfMarkMatch(val label: String) {
    MATCHED("Matched"),
    AMBIGUOUS("Needs review · several matches"),
    UNMATCHED("Needs review · not found in text"),
}

internal data class PdfMarkMapping(val mark: PdfMark, val match: PdfMarkMatch, val block: Int?, val candidates: List<Int>) {
    val needsReview: Boolean get() = match != PdfMarkMatch.MATCHED && !mark.kept
}

internal object PdfMarks {
    const val QUOTE_LIMIT = 400
    private const val KEY_CHARS = 80
    private val space = Regex("\\s+")
    private val brokenWord = Regex("(\\p{L})-\\s+(\\p{Ll})")

    fun map(mark: PdfMark, blocks: List<PdfReflowBlock>): PdfMarkMapping {
        if (mark.kind == PdfMarkKind.BOOKMARK) {
            val boundary = blocks.indexOfFirst { it is PdfReflowBlock.Boundary && it.page == mark.page }.takeIf { it >= 0 }
            return PdfMarkMapping(mark, if (boundary == null) PdfMarkMatch.UNMATCHED else PdfMarkMatch.MATCHED, boundary, listOfNotNull(boundary))
        }
        val quote = normalize(mark.quote)
        if (quote.isEmpty()) return PdfMarkMapping(mark, PdfMarkMatch.UNMATCHED, null, emptyList())
        val key = quote.take(KEY_CHARS)
        val candidates = blocks.indices.filter { index ->
            val block = blocks[index] as? PdfReflowBlock.Paragraph ?: return@filter false
            if (block.page !in mark.page - 1..mark.page + 1) return@filter false
            val text = normalize(block.text)
            text.contains(key) || (text.length >= KEY_CHARS / 2 && quote.contains(text))
        }
        val onAnchor = candidates.filter { blocks[it].page == mark.page }
        val reviewed = mark.placement?.let { indexOf(blocks, it) }?.takeIf { it in candidates }
        return when {
            reviewed != null -> PdfMarkMapping(mark, PdfMarkMatch.MATCHED, reviewed, candidates)
            candidates.isEmpty() -> PdfMarkMapping(mark, PdfMarkMatch.UNMATCHED, null, emptyList())
            candidates.size == 1 -> PdfMarkMapping(mark, PdfMarkMatch.MATCHED, candidates.single(), candidates)
            onAnchor.size == 1 -> PdfMarkMapping(mark, PdfMarkMatch.MATCHED, onAnchor.single(), candidates)
            else -> PdfMarkMapping(mark, PdfMarkMatch.AMBIGUOUS, (onAnchor.ifEmpty { candidates }).first(), candidates)
        }
    }

    fun placement(blocks: List<PdfReflowBlock>, index: Int): PdfMarkPlacement? {
        val block = blocks.getOrNull(index) as? PdfReflowBlock.Paragraph ?: return null
        val ordinal = (0 until index).count { (blocks[it] as? PdfReflowBlock.Paragraph)?.page == block.page }
        return PdfMarkPlacement(block.page, ordinal)
    }

    fun indexOf(blocks: List<PdfReflowBlock>, placement: PdfMarkPlacement): Int? {
        var ordinal = 0
        blocks.forEachIndexed { index, block ->
            if (block is PdfReflowBlock.Paragraph && block.page == placement.page) {
                if (ordinal == placement.ordinal) return index
                ordinal++
            }
        }
        return null
    }

    fun normalize(text: String): String =
        text.replace('­', ' ').replace(brokenWord, "$1$2").replace(space, " ").trim().lowercase()

    fun encode(notes: PdfBookNotes): String = buildString {
        append("D\t${notes.direction.name}\n")
        notes.scans.forEach { append("S\t${it.first}\t${it.last}\t${it.deskew}\t${it.trim}\t${it.recognize}\n") }
        notes.marks.forEach { mark ->
            val band = mark.band
            append("M\t${mark.id}\t${mark.kind.name}\t${mark.page}\t${mark.createdAt}\t")
            append("${mark.placement?.page ?: ""}\t${mark.placement?.ordinal ?: ""}\t${mark.kept}\t")
            append(if (band == null) "\t\t\t" else "${band.left}\t${band.top}\t${band.right}\t${band.bottom}")
            append("\t${PdfReflow.escape(mark.quote)}\n")
        }
    }

    fun decode(data: String): PdfBookNotes {
        var direction = PdfDirectionChoice.AUTO
        val marks = mutableListOf<PdfMark>()
        val scans = mutableListOf<PdfScanRange>()
        data.lineSequence().filter { it.isNotEmpty() }.forEach { row ->
            val parts = row.split('\t')
            when (parts[0]) {
                "D" -> direction = PdfDirectionChoice.entries.firstOrNull { it.name == parts[1] } ?: PdfDirectionChoice.AUTO
                "S" -> scans += PdfScanRange(parts[1].toInt(), parts[2].toInt(), parts[3].toBoolean(), parts[4].toBoolean(), parts[5].toBoolean())
                "M" -> {
                    val placementPage = parts[5].toIntOrNull()
                    val placementOrdinal = parts[6].toIntOrNull()
                    marks += PdfMark(
                        id = parts[1],
                        kind = PdfMarkKind.valueOf(parts[2]),
                        page = parts[3].toInt(),
                        createdAt = parts[4].toLong(),
                        placement = if (placementPage != null && placementOrdinal != null) PdfMarkPlacement(placementPage, placementOrdinal) else null,
                        kept = parts[7].toBoolean(),
                        band = parts[8].toFloatOrNull()?.let { PdfBand(it, parts[9].toFloat(), parts[10].toFloat(), parts[11].toFloat()) },
                        quote = PdfReflow.unescape(parts[12]),
                    )
                }
            }
        }
        return PdfBookNotes(direction, marks, scans)
    }
}
