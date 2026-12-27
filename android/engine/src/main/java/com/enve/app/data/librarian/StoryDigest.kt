package com.enve.app.data.librarian

internal object StoryDigest {
    private val setup = Regex("""(?i)\b(?:was sent to|came to live|lived (?:with|in|on)|was supposed to|in search of|orphan|instead of|wished to|in danger|was missing|threatened|looking for|wanted to|hoped to|turned out|in love with|had to leave)\b""")
    private val priority = Regex("""(?i)\b(?:murdered|married|died|proposed to|betrayed|shot|escaped|set out for|friendship|injured|went missing|was sent to|had been carried|lost (?:his|her|their)|decided to keep|saved (?:his|her|their)|refused to|in love with|rescue[ds]?|discovered that|gave up|was forced to)\b""")
    private val purpose = Regex("""\bWe (?:want|wanted|need|needed) (a [\p{L} -]{2,24}) to ([^.!?,;”]{3,85})\.""")
    private val adoption = Regex("""\b(\p{Lu}\p{Ll}+ and \p{Lu}\p{Ll}+(?: \p{Lu}\p{Ll}+)?) (?:of all people )?adopting (a \p{Ll}+)\b""")
    private val mission = Regex("""\b(?:[Tt]he )?(\p{Lu}[\p{L}-]+) wants (?:him|her|them) to\b""")
    private val sent = Regex("""\b(\p{Lu}\p{Ll}+(?: \p{Lu}\p{Ll}+)?) was sent to """)
    private val action = Regex("""(?i)\b(?:left|set out|travelled|became|entered|agreed|arrived|promised|brought|helped|found|learned|lost|discovered|decided|sent|took|opened|went|planned|followed|believed|climbed|began|tried|wanted|realized)\b""")
    private val personal = Regex("""(?i)\b(?:I|me|my|we|us|you|your|our)\b""")
    private val hesitation = Regex("""(?i)^(?:yet|if|though|as|but|then|now|so|how|what|he|she|they|it|that|this|the next|who)\b""")
    private val decision = Regex("""\b(\p{Lu}\p{Ll}+) and I (?:have |had )?(?:decided|agreed) to (keep|adopt|help|protect|hire|take|rescue|save|trust|join) you\b""")
    private val speaker = Regex("""\b(?:said|asked|answered|replied|cried|whispered|explained) (\p{Lu}\p{Ll}+)\b""")
    private val proposal = Regex("""\boffer of marriage from ((?:Mr\. )?\p{Lu}\p{Ll}+)\b""")
    private val arrival = Regex("""\b(?:He|She) was (?:finally )?standing inside (the [\p{L} -]{3,40})\.""")
    private val journey = Regex("""\bMy name is (\p{Lu}\p{Ll}+)\b.{1,64}\bI am going to ([^.!?,”]{2,55}),? to ([^.!?”]{5,94})[.!]""")
    private val relation = Regex("""\bmy (?:best |bosom |dear )?(?:friend|brother|sister|mother|father|uncle|aunt|cousin),? (\p{Lu}[\p{L}’-]+(?: \p{Lu}[\p{L}’-]+)?)""")
    private val pronoun = Regex("""\b(?:her|him|them|she|he|they|his|their)\b""")
    data class Event(val text: String, val sources: List<ReadingPassage>, val order: Int, val score: Int)

    fun select(chapters: List<List<ReadingPassage>>): List<Event> {
        val passages = chapters.flatten()
        val cast = passages.asSequence().flatMap { StoryNames.scan(it.excerpt) }.groupingBy { it.text }.eachCount()
            .filter { it.value >= 2 }.entries.sortedByDescending { it.value }.take(7).map { it.key }
        if (cast.isEmpty()) return emptyList()
        val events = mutableListOf<Event>()
        val plans = mutableMapOf<String, Pair<String, ReadingPassage>>()
        for ((index, passage) in passages.withIndex()) {
            for (paragraph in passage.excerpt.lines()) {
                fun add(text: String, score: Int, support: ReadingPassage? = null) {
                    if (text.isNotEmpty()) events += Event(text, listOfNotNull(support, passage), index, score)
                }
                val plan = adoption.find(paragraph)?.groupValues
                if (plan != null && cast.any { it in plan[1] }) plans[plan[2]] = plan[1] to passage
                val goal = purpose.find(paragraph)?.groupValues
                val pair = goal?.let { plans[it[1]] }
                if (goal != null && pair != null && cast.any { it in goal[2] && it in pair.first }) {
                    add(pair.first + " wanted to adopt " + goal[1] + " to " + goal[2] + ".", 40, pair.second)
                }
                val destination = sent.find(paragraph)?.groupValues?.get(1)
                if (destination != null && (destination.substringBefore(' ') in cast || destination in cast)) {
                    StoryQuestion("Who is $destination?").reply(listOf(paragraph))?.let { add(it, 36) }
                }
                val person = mission.find(paragraph)?.groupValues?.get(1)
                if (person != null && person in cast) {
                    StoryQuestion("What does the $person want?").reply(listOf(paragraph))?.let { add(it, 26) }
                }
                if (paragraph.contains("thought ") || paragraph.contains("dreamed ")) {
                    val subject = StoryNames.scan(paragraph).firstOrNull()?.text
                    if (subject in cast) StoryQuestion("What is $subject looking forward to?").reply(listOf(paragraph))
                        ?.let { add(it.substringBefore(". ").trimEnd('.') + ".", 25) }
                }
                val trip = journey.find(paragraph)?.groupValues
                if (trip != null && trip[1] in cast) {
                    val aim = trip[3].replace(" me ", " " + trip[1] + " ")
                    add(trip[1] + " planned to go to " + trip[2] + " to " + aim + ".", 30)
                }
                val kin = relation.find(paragraph)?.groupValues?.get(1)
                if (kin != null && cast.any { it in paragraph }) {
                    StoryQuestion("Who is $kin?").reply(listOf(paragraph))?.let { add(it, 26) }
                }
                if (decision.containsMatchIn(paragraph) || arrival.containsMatchIn(paragraph)) {
                    val nearby = passages.subList(maxOf(0, index - 1), minOf(index + 2, passages.size))
                        .filter { it.chunk == passage.chunk && it.label == passage.label }
                    val exchange = nearby.joinToString("\n") { it.excerpt }
                    val before = exchange.substringBefore(paragraph)
                    val after = exchange.substringAfter(paragraph)
                    val choice = decision.find(paragraph)?.groupValues
                    val from = speaker.find(paragraph)?.groupValues?.get(1)
                    val to = speaker.find(after.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty())?.groupValues?.get(1)
                    if (choice != null && from != null && to != null && from != to && to in before && from in before && to != choice[1]) {
                        val news = choice[1] + " and " + from + " decided to " + choice[2] + " " + to + "."
                        events += Event(news, nearby, index, 38)
                    }
                    val place = arrival.find(paragraph)?.groupValues?.get(1)
                    val actors = cast.filter { it in exchange }
                    if (place != null && actors.size == 1 && actors.single() in before) {
                        events += Event(actors.single() + " reached " + place + ".", nearby, index, 32)
                    }
                }
                val offer = proposal.find(paragraph)?.groupValues?.get(1)
                if (offer != null) {
                    val recipient = cast.singleOrNull { it in paragraph && it !in offer }
                    if (recipient != null && paragraph.contains("she should receive", true)) add("$offer proposed to $recipient.", 36)
                }
                for (line in StoryEncyclopedia.sentences(paragraph)) {
                    val text = line.text.substringBefore(';').let { if (it.length < line.text.length) "$it." else it }
                    if (text.length !in 29..195 || !text.endsWith('.') || !text.first().isUpperCase() || text.any { it in "“”\";:…" } ||
                        personal.containsMatchIn(text) || hesitation.containsMatchIn(text) || StoryScenes.smallTalk.containsMatchIn(text)) continue
                    val people = line.names.map { it.text }.distinct().filter { it in cast }
                    if (people.isEmpty() || line.names.first().start > 18) continue
                    var score = if (priority.containsMatchIn(text)) 15 else 0
                    if (setup.containsMatchIn(text)) score += if (index * 4 < passages.size) 18 else 12
                    if (LibrarianEvidence.turningPoint.containsMatchIn(text)) score += 9
                    if (LibrarianEvidence.change.containsMatchIn(text)) score += 6
                    if (action.containsMatchIn(text)) score += 3
                    if (score == 0 || text.contains("would have") || text.contains("said ") || text.contains("agreed to it")) continue
                    if (text.length > 140) score -= 12
                    if (LibrarianEvidence.reason.containsMatchIn(text)) score += 4
                    if (cast.first() in people) score += 5
                    if (pronoun.containsMatchIn(text) && people.size == 1) score -= 4
                    add(text, score + people.size * 3)
                }
            }
        }
        val selected = events.groupBy { it.order * 5 / passages.size }.values.mapNotNull { group ->
            group.maxByOrNull { it.score }
        }.distinctBy { it.text }
        val strongest = events.filter { it.score >= 25 && !it.text.contains("might ") && !it.text.contains("would ") }.distinctBy { it.text }.sortedByDescending { it.score }
            .distinctBy { it.order }.take(6).sortedBy { it.order }
        return if (strongest.size >= 2) strongest else selected
    }
}
