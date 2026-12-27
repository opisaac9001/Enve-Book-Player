package com.enve.app.webimport

import kotlin.math.abs

internal object StoryLibraryMerge {
    fun merge(
        local: StoryArchive,
        incoming: StoryArchive,
        base: StoryArchive? = null,
        conflicts: MutableList<StoryConflict>? = null,
    ): StoryArchive {
        val books = local.books.associateByTo(linkedMapOf()) { it.id }
        val previous = base?.books.orEmpty().associateBy { it.id }
        val recovered = mutableListOf<PortableStory>()
        val hasRecovery = local.books.any { it.title.startsWith("Recovered · ") }
        for (book in incoming.books) {
            if (conflicts != null && book.id !in books && book.id !in incoming.shelf &&
                book.title.startsWith("Recovered · ") &&
                local.books.any { "Recovered · " + it.title == book.title && recovery(it) == book }
            ) continue
            books[book.id] = books[book.id]?.let { current ->
                if (conflicts == null) return@let mergeBook(current, book, previous[book.id], null)
                try {
                    if (current.chapters != book.chapters) {
                        if (book.id !in previous) check(!divergent(current, book))
                        if (hasRecovery) check(recovery(book).id !in books)
                    }
                    mergeBook(current, book, previous[book.id], conflicts)
                } catch (e: IllegalStateException) {
                    val copy = recovery(book)
                    recovered += copy
                    conflicts += StoryConflict.of(current, copy.id,
                        "Your copy was kept. The other version is available as “${copy.title}”.", maxOf(current.modified, book.modified))
                    current
                }
            } ?: book
        }
        for (copy in recovered) {
            val saved = books[copy.id]
            if (saved == null) books[copy.id] = copy
            else if (saved.chapters == copy.chapters) books[copy.id] = mergeBook(saved, copy, null, conflicts)
        }
        return local.copy(books = books.values.toList(), rules = mergeRules(local.rules, incoming.rules, base?.rules))
    }

    private fun divergent(local: PortableStory, other: PortableStory): Boolean {
        val ids = local.chapters.map { it.id }.intersect(other.chapters.map { it.id }.toSet())
        val a = local.chapters.filter { it.id in ids }
        val b = other.chapters.filter { it.id in ids }
        return a.zip(b).any { (x, y) -> x.id != y.id || x.text != y.text || x.title != y.title }
    }

    private fun recovery(story: PortableStory): PortableStory {
        val seed = buildString {
            fun field(value: String) { append(value.toByteArray().size).append(':').append(value) }
            field(story.id)
            for (chapter in story.chapters) {
                field(chapter.id)
                field(chapter.title)
                field(chapter.text)
            }
        }
        val id = "book:" + StoryArchiveCodec.stableID("recovery:$seed")
        return story.copy(
            id = id,
            title = "Recovered · " + story.title,
            follow = null,
            source = null,
            marks = story.marks.map {
                if (it.kind == "progress") it else it.copy(id = StoryArchiveCodec.stableID("mark:$id:" + it.id))
            },
            rules = story.rules.map { it.copy(id = StoryArchiveCodec.stableID("rule:$id:" + it.id)) },
        )
    }

    private fun mergeRules(local: List<StoryRule>, other: List<StoryRule>, base: List<StoryRule>?): List<StoryRule> {
        val rules = local.toMutableList()
        for (rule in other) {
            val index = rules.indexOfFirst { it.id == rule.id }
            if (index >= 0) {
                if (base?.contains(rules[index]) == true) rules[index] = rule
            } else if (rules.none { it.from == rule.from && it.matchCase == rule.matchCase }) {
                rules += rule
            }
        }
        return rules
    }

    private fun mergeBook(
        local: PortableStory,
        other: PortableStory,
        base: PortableStory?,
        conflicts: MutableList<StoryConflict>?,
    ): PortableStory {
        val left = local.chapters.associateBy { it.id }
        val right = other.chapters.associateBy { it.id }
        val old = base?.chapters.orEmpty().associateBy { it.id }
        val preferOther = other.modified > local.modified
        val primary = if (preferOther) other else local
        val secondary = if (preferOther) local else other
        val conflict = "Both copies of " + local.title + " changed. The originals were kept. Export the copies separately before resolving the differences."
        check(left.keys.any { it in right }) { conflict }
        var useOtherOrder = preferOther
        if (base != null) {
            val common = old.keys.intersect(left.keys).intersect(right.keys)
            val original = old.keys.filter { it in common }
            val a = left.keys.filter { it in common }
            val b = right.keys.filter { it in common }
            if (a != b) {
                check(a == original || b == original) { conflict }
                useOtherOrder = a == original && other.modified > base.modified
            }
        }
        val ordered = if (useOtherOrder) other else local
        val additional = if (useOtherOrder) local else other
        val primaryIDs = if (useOtherOrder) right.keys else left.keys
        val extras = mutableMapOf<String, MutableList<StorySection>>()
        var prior = ""
        for (chapter in additional.chapters) {
            if (chapter.id in primaryIDs) prior = chapter.id
            else extras.getOrPut(prior) { mutableListOf() } += chapter
        }
        val order = extras[""].orEmpty().toMutableList()
        for (chapter in ordered.chapters) {
            val a = left[chapter.id]
            val b = right[chapter.id]
            val before = old[chapter.id]
            var selected = chapter
            if (a != null && b != null && a.text != b.text) {
                selected = if (preferOther) b else a
                if (before != null && base != null) {
                    check(a.text == before.text || b.text == before.text) { conflict }
                    if (b.text == before.text) selected = a
                    if (a.text == before.text && other.modified > base.modified) selected = b
                } else {
                    check(base == null && local.modified != other.modified) { conflict }
                }
            }
            if (before != null && base != null && a != null && b != null &&
                local.modified > base.modified && other.modified > base.modified && a.title != b.title
            ) {
                check(a.title == before.title || b.title == before.title) { conflict }
                selected = selected.copy(title = if (a.title == before.title) b.title else a.title)
            }
            if (a != null && b != null && a.annotations != b.annotations) {
                val rich = when {
                    a.annotations.isNullOrEmpty() -> b
                    b.annotations.isNullOrEmpty() -> a
                    a.annotations == before?.annotations -> b
                    b.annotations == before?.annotations -> a
                    preferOther -> b
                    else -> a
                }
                selected = selected.copy(annotations = StoryVisuals.relocated(rich.text, selected.text, rich.annotations))
            }
            order += selected
            order += extras[chapter.id].orEmpty()
        }
        val a = local.follow
        val b = other.follow
        val follow = (primary.follow ?: secondary.follow)?.let { current ->
            val unreadA = a?.unread.orEmpty().toSet()
            val unreadB = b?.unread.orEmpty().toSet()
            val unread = order.map { it.id }.filter {
                (it in unreadA || it in unreadB) && (it !in left || a == null || it in unreadA) &&
                    (it !in right || b == null || it in unreadB)
            }
            if (a != null && b != null) current.copy(
                unread = unread,
                automatic = if (a.automatic == base?.follow?.automatic) b.automatic else a.automatic,
                filter = if (a.filter == base?.follow?.filter) b.filter else a.filter,
            ) else current.copy(unread = unread)
        }
        val destination = order.associateBy { it.id }
        val baseline = base?.marks.orEmpty().associateBy { it.id }
        val marks = local.marks.associateTo(linkedMapOf()) { it.id to relocate(it, left, destination, local.title) }
        for (original in other.marks) {
            val incoming = relocate(original, right, destination, local.title)
            val saved = marks[incoming.id]
            if (saved == null) {
                marks[incoming.id] = incoming
                continue
            }
            if (saved == incoming) continue
            val previous = baseline[saved.id]
            val progress = saved.kind == "progress"
            val differs = if (progress) !samePlace(saved, incoming) else saved.note != incoming.note
            val remoteWins = incoming.modified > saved.modified ||
                (incoming.modified == saved.modified && previous == saved && previous != incoming)
            if (differs && (previous == null || previous != saved && previous != original)) {
                val copy = if (remoteWins) saved else incoming
                val key = if (progress) copy.chapter + ":" + (copy.fraction * 1000000).toInt() else copy.note
                val id = StoryArchiveCodec.stableID("conflict:" + local.id + ":" + saved.id + ":" + key)
                val kept = if (progress) copy.copy(id = id, kind = "bookmark", title = "Previous reading position") else copy.copy(id = id)
                if (marks.putIfAbsent(id, kept) == null) {
                    val detail = if (progress) "Competing reading positions; the other one was saved as a bookmark."
                    else "A ${saved.kind} was edited on two devices; the other version was saved as a copy."
                    conflicts?.add(StoryConflict.of(local, id, detail, copy.modified))
                }
            }
            if (remoteWins) marks[incoming.id] = incoming
        }
        val recent = local.recentPlaces.map { relocate(it, left, destination, local.title) } +
            other.recentPlaces.map { relocate(it, right, destination, local.title) }
        val history = mutableListOf<StoryMark>()
        for (place in recent.sortedWith(compareByDescending<StoryMark> { it.modified }.thenByDescending { it.id })) {
            if (history.none { it.id == place.id || samePlace(it, place) }) history += place
            if (history.size == 8) break
        }
        fun layoutChanged(chapters: List<StorySection>) = chapters.size != order.size ||
            chapters.indices.any { chapters[it].id != order[it].id || chapters[it].text != order[it].text }
        if (layoutChanged(local.chapters) || layoutChanged(other.chapters)) {
            var total = 0
            val offsets = order.associate { chapter ->
                val start = total
                total += chapter.text.length.coerceAtLeast(1)
                chapter.id to start
            }
            fun reposition(mark: StoryMark): StoryMark {
                val length = destination.getValue(mark.chapter).text.length.coerceAtLeast(1)
                return mark.copy(percent = (offsets.getValue(mark.chapter) + mark.fraction * length) / total)
            }
            for (entry in marks.entries) entry.setValue(reposition(entry.value))
            for (index in history.indices) history[index] = reposition(history[index])
        }
        return primary.copy(
            recentPlaces = history, chapters = order, cover = primary.cover ?: secondary.cover, source = primary.source ?: secondary.source,
            follow = follow, rules = mergeRules(local.rules, other.rules, base?.rules), marks = marks.values.toList(),
        )
    }

    private fun samePlace(a: StoryMark, b: StoryMark) = a.chapter == b.chapter &&
        (abs(a.fraction - b.fraction) < 0.00001 || a.quote.isNotEmpty() && a.quote == b.quote && a.before == b.before)

    private fun relocate(
        mark: StoryMark, source: Map<String, StorySection>, destination: Map<String, StorySection>, title: String,
    ): StoryMark {
        val failure = "A saved passage in $title could not be matched safely. The current book was kept."
        val before = checkNotNull(source[mark.chapter]) { failure }
        val after = checkNotNull(destination[mark.chapter]) { failure }
        if (before.text == after.text) return mark
        val text = WebStoryRevision.normalize(after.text)
        if (text == WebStoryRevision.normalize(before.text)) return mark
        val quote = WebStoryRevision.normalize(mark.quote)
        check(quote.isNotEmpty()) { failure }
        val prefix = WebStoryRevision.normalize(mark.before).takeLast(32)
        val suffix = WebStoryRevision.normalize(mark.after).take(32)
        val hits = generateSequence(text.indexOf(quote).takeIf { it >= 0 }) { i ->
            text.indexOf(quote, i + 1).takeIf { it >= 0 }
        }
        val start = hits.singleOrNull() ?: hits.filter { at ->
            text.substring((at - 33).coerceAtLeast(0), at).trimEnd().endsWith(prefix) &&
                text.substring(at + quote.length, (at + quote.length + 33).coerceAtMost(text.length)).trimStart().startsWith(suffix)
        }.singleOrNull() ?: error(failure)
        return mark.copy(
            fraction = start.toDouble() / text.length, quote = quote,
            before = text.take(start).takeLast(48).dropWhile(Char::isLowSurrogate),
            after = text.drop(start + quote.length).take(48).dropLastWhile(Char::isHighSurrogate),
        )
    }
}
