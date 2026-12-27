package com.enve.app.data.librarian

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class StoryEntry(
    val name: String,
    val kind: String,
    val aliases: List<String>,
    val portrait: StoryEvidence,
    val timeline: List<StoryEvidence>,
    val connections: List<StoryConnection>,
    val recent: Boolean,
)

data class StoryConnection(
    val name: String,
    val relationship: String? = null,
    val evidence: StoryEvidence? = null,
    val meeting: StoryEvidence? = null,
    val action: String? = null,
    val event: StoryEvidence? = null,
)
data class StoryEvidence(val chapter: String, val text: String)

object StoryEncyclopedia {
    private const val NAME = """\p{Lu}[\p{L}\p{M}’'-]+(?: +\p{Lu}[\p{L}\p{M}’'-]+){0,2}"""
    private val aliases = Regex("""($NAME),? +(?:also known as|known as|nicknamed|called herself|called himself) +[“"]?($NAME)""")
    private val person = Regex("""^(?:said|replied|asked|whispered|laughed|answered|walked|shouted|smiled|waved|nodded|turned|spoke|cried|looked)\b""", RegexOption.IGNORE_CASE)
    private val identity = Regex("""^(?:, +(?:a|an|the|who|known|also) | +(?:is|was|became|serves as) +(?:a|an|the) )""", RegexOption.IGNORE_CASE)
    private val place = Regex("""\b(?:in|at|near|toward|outside|inside|from|across|entered|visited) +(?:the +)?$""", RegexOption.IGNORE_CASE)
    private val regions = setOf("City", "River", "Island", "Bay", "House", "Forest", "Mountain", "Castle", "Keep", "Tower", "Sea", "Valley", "Lake", "Village")
    private val societies = setOf("Guild", "Order", "Council", "Clan", "Company", "Legion", "Brotherhood", "Army", "Society", "Alliance")

    private class Notes(val name: String) {
        var portrait: StoryEvidence? = null
        var best = 0
        val scores = mutableMapOf<Int, Int>()
        var count = 0
        var people = 0
        var places = 0
        var last = -1
        val chapters = linkedMapOf<Int, StoryEvidence>()
        val links = linkedMapOf<String, StoryConnection>()
        val aliases = linkedSetOf<String>()

        fun record(index: Int, evidence: StoryEvidence, score: Int) {
            if (score > best) {
                best = score
                portrait = evidence
            }
            if (score > (scores[index] ?: 0)) {
                scores[index] = score
                chapters[index] = evidence
            }
        }

        fun connect(other: Notes, index: Int, evidence: StoryEvidence, role: String? = null, action: String? = null) {
            people++
            record(index, evidence, if (role != null) 3 else 2)
            val prior = links[other.name] ?: StoryConnection(other.name)
            links[other.name] = when {
                role != null -> prior.copy(relationship = role, evidence = evidence)
                action != null && (prior.action == null || prior.action == "Together" && action == "In conversation" || action.startsWith(name + " ") || action.startsWith(other.name + " ")) -> prior.copy(action = action, event = evidence)
                action == null && prior.meeting == null -> prior.copy(meeting = evidence)
                else -> prior
            }
        }
    }

    private val breaks = Regex("""(?<=[.!?])\s+(?=[“"‘\p{Lu}])""")
    private val honorific = Regex("""\b(?:Mr|Mrs|Ms|Dr|Prof|Rev|Col|St)\.$""")
    private val speech = Regex("""\b(?:said|asked|cried|answered|replied|whispered|returned|exclaimed|remarked|called|continued|shouted|told) +$""")
    private val clue = Regex("""^(?:was|had|went|felt|took|replied|thought|seemed|came|stood|looked|found|began|knew|saw|wished|tried|sat|turned|went|gave|spoke)\b""")

    internal fun sentences(text: String): List<StoryLine> = buildList {
        fun append(text: String, paragraph: Int) {
            val value = text.trim().take(720)
            if (value.length > 2) add(StoryLine(value, StoryNames.scan(value), paragraph))
        }
        for ((paragraph, line) in text.lineSequence().withIndex()) {
            var from = 0
            for (match in breaks.findAll(line)) {
                val at = match.range.first
                if (honorific.containsMatchIn(line.substring(maxOf(from, at - 10), at))) continue
                append(line.substring(from, at), paragraph)
                from = match.range.last + 1
            }
            append(line.substring(from), paragraph)
        }
    }

    suspend fun build(sections: List<Pair<String, String>>): List<StoryEntry> {
        val chapters = sections.map {
            currentCoroutineContext().ensureActive()
            sentences(it.second)
        }
        val labels = StoryNames.resolve(chapters.asSequence().flatten().flatMap { it.names }).toMutableMap()
        val found = linkedMapOf<String, Notes>()
        for (chapter in chapters) for (line in chapter) {
            for (match in aliases.findAll(line.text)) {
                val (name, alias) = match.destructured
                val key = labels[name] ?: continue
                if (alias in labels && alias != key) labels[alias] = key
            }
        }
        fun resolve(name: String) = labels[name] ?: name
        for ((index, lines) in chapters.withIndex()) {
            val title = sections[index].first
            for (line in lines) {
                currentCoroutineContext().ensureActive()
                val text = line.text
                val evidence = StoryEvidence(title, text)
                for (mention in line.names) {
                    val key = resolve(mention.text)
                    val notes = found.getOrPut(key) { Notes(key) }
                    if (mention.text != key) notes.aliases += mention.text
                    val left = text.take(mention.start).takeLast(36)
                    val context = text.drop(mention.end).take(50)
                    val right = context.trimStart(' ', ',', '”', '"')
                    val speaks = person.containsMatchIn(right) || speech.containsMatchIn(left)
                    val location = place.containsMatchIn(left) || key.substringAfterLast(' ') in regions
                    if (mention.titled || speaks || clue.containsMatchIn(right) && !location) notes.people++
                    if (location) notes.places++
                    if (left.any { it.isLetter() } || mention.titled || ' ' in key) notes.count++
                    val score = when {
                        identity.containsMatchIn(context) && !text.contains('“') -> 5
                        StoryScenes.smallTalk.containsMatchIn(text) -> 0
                        text.length in 40..250 && !text.contains('“') -> 2
                        else -> 1
                    }
                    notes.last = index
                    notes.record(index, evidence, score)
                }
            }
        }
        val shared = mutableMapOf<Pair<String, String>, MutableList<Pair<Int, StoryScene>>>()
        val people = found.values.filter { it.people >= 2 && it.people > it.places }.map { it.name }.toSet()
        for ((index, lines) in chapters.withIndex()) {
            for (i in lines.indices) {
                currentCoroutineContext().ensureActive()
                val scenes = StoryScenes.find(lines, i, ::resolve, people::contains)
                for (scene in scenes) {
                    if (scene.action == "Shared scene") {
                        val pair = minOf(scene.first, scene.second) to maxOf(scene.first, scene.second)
                        shared.getOrPut(pair) { mutableListOf() }.add(index to scene)
                        continue
                    }
                    val a = found.getValue(scene.first)
                    val b = found.getValue(scene.second)
                    val evidence = StoryEvidence(sections[index].first, scene.text)
                    a.connect(b, index, evidence, scene.role, scene.action)
                    b.connect(a, index, evidence, scene.role, scene.action)
                }
            }
        }
        for ((pair, passages) in shared) {
            if (passages.size < 2) continue
            val a = found.getValue(pair.first)
            val b = found.getValue(pair.second)
            if (b.name in a.links) continue
            val (index, scene) = passages.maxBy { StoryScenes.relevance(it.second) }
            val evidence = StoryEvidence(sections[index].first, scene.text)
            a.connect(b, index, evidence, action = scene.action)
            b.connect(a, index, evidence, action = scene.action)
        }
        val kept = found.filterValues {
            it.portrait != null && (it.links.isNotEmpty() || it.people > 0 && it.count > 0 ||
                it.places > 0 || it.count >= 3 || it.name.substringAfterLast(' ') in societies)
        }
        return kept.values.sortedWith(compareByDescending<Notes> { it.last }.thenByDescending { it.count }.thenBy { it.name }).map { notes ->
            val kind = when {
                notes.name.substringAfterLast(' ') in societies -> "Groups"
                notes.places > notes.people && notes.links.isEmpty() -> "Places"
                notes.people > 0 || notes.links.isNotEmpty() -> "People"
                else -> "Terms"
            }
            StoryEntry(notes.name, kind, notes.aliases.toList(),
                requireNotNull(notes.portrait), notes.chapters.toSortedMap().values.toList(),
                notes.links.values.filter { it.name in kept }.sortedByDescending { listOfNotNull(it.meeting, it.evidence, it.event).size }.take(24),
                notes.last >= sections.size - 2)
        }
    }
}
