package com.enve.hearth.player

import com.enve.core.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterOutlineTest {
    private fun chapters(vararg titles: String) =
        titles.mapIndexed { i, title -> Chapter(i, title, i * 100L, (i + 1) * 100L) }

    private fun indices(nodes: List<ChapterNode>): List<Int> = nodes.flatMap { node ->
        when (node) {
            is ChapterNode.Leaf -> listOf(node.chapter.index)
            is ChapterNode.Group -> listOfNotNull(node.heading?.index) + indices(node.children)
        }
    }

    private fun assertFlat(input: List<Chapter>) {
        val outline = ChapterOutline.build(input)
        assertTrue(outline.all { it is ChapterNode.Leaf })
        assertEquals(input.map { it.title }, outline.map { (it as ChapterNode.Leaf).title })
    }

    @Test
    fun headingRowsGroupFollowingChaptersAndStayPlayable() {
        val input = chapters("Opening Credits", "Part One", "Chapter 1", "Chapter 2", "Part Two", "Chapter 3")
        val outline = ChapterOutline.build(input)
        assertEquals(input.indices.toList(), indices(outline))
        assertTrue(outline[0] is ChapterNode.Leaf)
        val first = outline[1] as ChapterNode.Group
        assertEquals("Part One", first.title)
        assertEquals(1, first.heading?.index)
        assertEquals(listOf(2, 3), indices(first.children))
        assertEquals(100L, first.startTime)
        assertEquals(listOf(5), indices((outline[2] as ChapterNode.Group).children))
    }

    @Test
    fun romanWrittenAndAbbreviatedNumbersNestByFirstAppearance() {
        val input = chapters("Book I", "Part One", "Arrival", "Part Twenty-One", "Storm", "Book II", "Part 1", "Return")
        val outline = ChapterOutline.build(input)
        assertEquals(input.indices.toList(), indices(outline))
        val book = outline[0] as ChapterNode.Group
        assertEquals(listOf("Part One", "Part Twenty-One"), book.children.map { (it as ChapterNode.Group).title })
        assertEquals(listOf("h5", "h6"), ChapterOutline.openPath(outline, 7))

        val volumes = ChapterOutline.build(chapters("Volume One", "A", "Vol. 2", "B"))
        assertEquals(2, volumes.count { it is ChapterNode.Group })
    }

    @Test
    fun repeatedDelimitedPrefixesBecomeGroupsWithLeafTitles() {
        val input = chapters("Prologue", "Part One > Chapter 1", "Part One > Chapter 2", "Part Two > Chapter 3", "Part Two > Chapter 4")
        val outline = ChapterOutline.build(input)
        assertEquals(input.indices.toList(), indices(outline))
        val part = outline[1] as ChapterNode.Group
        assertEquals("Part One", part.title)
        assertEquals(null, part.heading)
        assertEquals(listOf("Chapter 1", "Chapter 2"), part.children.map { (it as ChapterNode.Leaf).title })
    }

    @Test
    fun matchingHeadingTrackIsAbsorbedIntoDelimitedGroup() {
        val input = chapters("Part 1", "Part 1: Chapter 1", "Part 1: Chapter 2", "Part 2", "Part 2 - Chapter 3", "Part 2 - Chapter 4")
        val outline = ChapterOutline.build(input)
        assertEquals(2, outline.size)
        assertEquals(input.indices.toList(), indices(outline))
        assertEquals(listOf(0, 3), outline.map { (it as ChapterNode.Group).heading?.index })
    }

    @Test
    fun incidentalMatchesStayFlat() {
        assertFlat(chapters("The Book of Dust", "Book of Shadows", "Chapter 1: Part of the Plan"))
        assertFlat(chapters("Part 1", "Part 2", "Part 3"))
        assertFlat(chapters("Dune > Chapter 1", "Dune > Chapter 2", "Dune > Chapter 3"))
        assertFlat(chapters("Section 1", "Intro", "Chapter 1"))
        assertFlat(chapters("Part One: Arrival", "Part Two: Departure"))
        assertFlat(chapters("Part 1", "Chapter 1", "Chapter 2", "Part 2"))
        assertFlat(emptyList())
    }

    @Test
    fun rowsHideCollapsedChildrenAndOpenPathFindsCurrentGroup() {
        val outline = ChapterOutline.build(chapters("Credits", "Part One", "Chapter 1", "Part Two", "Chapter 2"))
        val rows = ChapterOutline.rows(outline, setOf("h1"))
        assertEquals(4, rows.size)
        assertEquals(false, (rows[1] as ChapterRow.Header).expanded)
        assertEquals(1, rows[3].depth)
        assertEquals(listOf("h1"), ChapterOutline.openPath(outline, 2))
        assertEquals(listOf("h3"), ChapterOutline.openPath(outline, 3))
        assertEquals(emptyList<String>(), ChapterOutline.openPath(outline, 0))
        assertEquals(5, ChapterOutline.rows(outline, emptySet()).size)
    }
}
