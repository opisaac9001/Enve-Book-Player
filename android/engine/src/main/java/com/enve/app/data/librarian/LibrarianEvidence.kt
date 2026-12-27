package com.enve.app.data.librarian

internal object LibrarianEvidence {
    enum class Intent(val instruction: String) {
        RECAP("Describe the latest change, who is present and what is happening when the text stops."),
        SUMMARY("Cover the opening situation, major turning points and last known outcome in order. Do not predict a sequel."),
        PEOPLE("Name only people who participate. Explain each person's role or action with one concrete detail."),
        DETAILS("Select distinct decisions, discoveries and consequences. Explain why each matters when shown."),
        THREADS("Identify explicit unanswered questions or pending plans. Do not claim they remain unresolved beyond these excerpts."),
        LOOKUP("Identify the requested subject, then give a relevant action or relationship. Do not list unrelated people."),
        QUESTION("Answer the specific question directly. Preserve names, times, places, motives and uncertainty when supported."),
    }

    data class Hit(val source: Int, val text: String)

    private val lookup = Regex("""(?i)^(?:who (?:or what )?(?:is|was)|tell me about|what do we know about) (.+)$""")
    private val word = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val stop = "the a an and or to for why where when which how that these those who what was were is are be by do does did would could should in of have had has on with from about his her their they he she it this there you please me tell know happened happens book story so far".split(' ').toSet()
    private val identity = Regex("""(?i)(?:, (?:who|a |an |the |his |her )| (?:is|was|had been|became|works as) (?:a |an |the |his |her |my )|\b(?:sister|brother|daughter|son|father|mother|wife|husband|friend|companion|partner|neighbour|neighbor|servant|client|teacher|owner)\b)""")
    internal val change = Regex("""(?i)\b(?:agreed|decided|decides|determined|promised|refused|accepted|engaged|married|adopt(?:ed|ing)?|confessed|admitted|revealed|discovered|realized|learnt|learned|found|proved|explained|recognized|rescued|arrested|accused|escaped|died|killed|murdered|returned|arrived|departed|sent for|settled|offered|proposed|invited|warned|resolved|introduced|introducing|suspected|evidence|clue|proof|secret|crime|victim|murder|death|wedding|marriage|engagement|decision|fortune|inheritance|we shall|we will|going to)\b""")
    internal val reason = Regex("""(?i)\b(?:because|therefore|so that|in order to|as a result|for this reason|consequently|that is why|in consequence|to meet|to find|to get)\b""")
    private val thread = Regex("""(?i)\b(?:not yet (?:know|known|found|seen|decided|discovered)|still (?:unknown|missing|unclear|unexplained|unanswered|undecided)|remains? (?:a mystery|unknown|unclear)|no one (?:knew|knows)|(?:do not|don’t|cannot) (?:know|understand|explain) (?:whether|who|where)|still wonder(?:ed|ing)? (?:whether|who|where)|mystery of|yet to (?:be|find|learn)|unanswered|unsolved|unexplained|unaccounted for)\b""")
    private val resolution = Regex("""(?i)\b(?:solved|explained|discovered|settled|revealed|found out|at last knew|no longer)\b""")
    private val meeting = Regex("""(?i)\b(?:met|meet|introduc(?:tion|ed|ing)|acquainted)\b""")
    private val venue = Regex("""(?i)\b(?:laboratory|hospital|street|station|school|garden|market|store|library|office|inn|hotel|ball|party|shop|bridge|hall|park|church|house|river)\b""")
    private val time = Regex("""(?i)\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|morning|evening|afternoon|midnight|night|yesterday|tomorrow|tonight|\d+)\b""")
    private val introduction = Regex("""(?i)\b(?:introducing|introduced|first met)\b""")
    private val greeting = Regex("""(?i)^(?:[“"‘])?(?:hello|hi|good (?:morning|evening|night)|goodbye|thank you|yes|no|oh|ah|well)[,!.? "”]""")
    private val hypothetical = Regex("""(?i)^(?:[“"])?(?:if|suppose|imagine|had .*? been|perhaps|maybe)\b""")
    private val tenancy = Regex("""(?i)\b(?:rent(?:ed|s)?|lease[ds]?|tenant|taken by|let to|take possession)\b""")
    private val named = Regex("""(?i)\b(?:his|her|their|the) name\b""")
    internal val turningPoint = Regex("""(?i)\b(?:proposed to|proposal of marriage|engaged to|in love with|married|marriage of|wedding|adopt(?:ed|ing)?|orphan|saved|rescued|betrayed|murder(?:er|ed)?|arrested|confessed|confession|found dead|died|death of|guilty|innocent|revenge|solved|discovered|decided to|agreed to|refused to|gave up|sacrifice|became|won|awarded|forgiven|forgave|friendship|promised to|was to be|was going to|shall stay)\b""")
    private val background = Regex("""(?i)\b(?:adopt(?:ed|ing)?|orphan|asylum|daughter|son|boy|girl|child|passenger|train|arriv(?:e|ed|ing)|sent for|had asked|wanted|appointed|expected|promised|was coming|due to|would be)\b""")
    private val speculation = Regex("""(?i)\b(?:wish(?:ed)?|hope(?:d)?|would|should|might|imagined|expectation|suppos(?:e|ed)|if)\b""")
    private val relative = Regex("""(?i), who (?:had been|was|is|works|served|lived|used to)\b""")

    fun intent(question: String): Intent {
        val q = question.trim().trimEnd('.', '?', '!').lowercase().replace("’", "'")
        return when {
            q in setOf("catch me up", "catch up", "where was i", "where did i leave off", "recap", "give me a recap",
                "what did i miss", "what's been happening", "what did i read last time", "recap my last session", "what happened last session",
                "what's the story so far", "story so far") ||
                Regex("""what(?:'s| has)? (?:just )?happened(?: recently| so far| last time| in my last session)?""").matches(q) -> Intent.RECAP
            q == "who was involved" || q == "who is involved" || q == "who are the characters" -> Intent.PEOPLE
            q in setOf("important details", "key details", "what are the important details") -> Intent.DETAILS
            q in setOf("open threads", "unresolved threads", "what is still unresolved") -> Intent.THREADS
            q == "summary" || q.startsWith("summarize the entire book") || q in setOf("summarize", "summarize this chapter", "summarize the book", "summarize the story so far") -> Intent.SUMMARY
            lookup.matches(q) -> Intent.LOOKUP
            else -> Intent.QUESTION
        }
    }

    private fun words(text: String): Set<String> = word.findAll(text.lowercase()).map { it.value }
        .filter { it.length > 1 && it !in stop }.toSet()

    private val claimBreak = Regex("""(?<!Mr\.)(?<!Mrs\.)(?<!Dr\.)(?<=[.!?;])\s+|\n+""")
    private val attributionVerbs = setOf("adopted", "married", "rescued", "arrested", "killed", "arrived", "recognized", "gave", "met", "promised", "invited")

    fun supported(answer: String, sources: List<String>): Boolean {
        val excerpts = sources.flatMap { it.lines() }.map { it to words(it) }
        if (excerpts.isEmpty() || answer.isBlank()) return false
        val mentioned = excerpts.flatMap { it.second }.toSet()
        return answer.split(claimBreak).all { claim ->
            val terms = words(claim)
            if (terms.size < 2) return@all terms.all { it in mentioned }
            val actors = StoryNames.scan(claim)
            val subjects = actors.flatMap { words(it.text) }
            val details = terms.filter { time.matches(it) || venue.matches(it) || it == "not" || it == "never" }
            excerpts.any { (text, tokens) ->
                tokens.containsAll(subjects) && tokens.containsAll(details) && terms.count { it in tokens } * 5 >= terms.size * 3 && actors.all { actor ->
                    val verb = claim.drop(actor.end).trimStart().substringBefore(' ').lowercase()
                    val name = actor.text.substringAfterLast(' ').lowercase()
                    if (verb !in attributionVerbs || name !in tokens || verb !in tokens) true
                    else {
                        val before = text.substringBefore(" $verb ")
                        val nearest = StoryNames.scan(before).lastOrNull()
                        nearest == null || nearest.text.endsWith(name, true) || before.endsWith(" and " + nearest.text)
                    }
                }
            }
        }
    }

    private data class Candidate(val source: Int, val line: StoryLine, val index: Int, val score: Int)

    fun select(passages: List<String>, question: String, limit: Int = 4): List<Hit> {
        val mode = intent(question)
        val query = question.trim().trimEnd('?', '.', '!')
        val subject = lookup.matchEntire(query)?.groupValues?.get(1)
        val terms = words(subject ?: query)
        val specific = mode == Intent.LOOKUP || mode == Intent.QUESTION
        val entities = StoryNames.scan(subject ?: query).map {
            words(it.text) - setOf("tell", "summarize", "explain", "describe", "list")
        }.filter { it.isNotEmpty() }
        val names = entities.flatten().toSet()
        val meet = specific && meeting.containsMatchIn(query)
        val renting = tenancy.containsMatchIn(query)
        val why = query.startsWith("why", true)
        val lines = passages.flatMapIndexed { index, text -> StoryEncyclopedia.sentences(text).map { index to it } }
        val frequencies = lines.flatMap { it.second.names }.groupingBy { it.text }.eachCount()
        val principal = frequencies.entries.sortedByDescending { it.value }.take(8).filter { it.value >= 3 }.map { it.key }.toSet()
        if (specific && names.isNotEmpty()) {
            val missing = entities.toMutableList()
            for ((_, line) in lines) {
                val tokens = words(line.text)
                missing.removeAll { entity -> entity.any { it in tokens } }
                if (missing.isEmpty()) break
            }
            if (missing.isNotEmpty()) return emptyList()
        }
        val resolutions = if (mode == Intent.THREADS) lines.mapIndexedNotNull { i, (_, line) ->
            if (resolution.containsMatchIn(line.text)) i to words(line.text) else null
        } else emptyList()
        val candidates = lines.mapIndexedNotNull { i, (source, line) ->
            val text = line.text
            if (text.none(Char::isLetterOrDigit)) return@mapIndexedNotNull null
            val tokens = if (specific || mode == Intent.THREADS) words(text) else emptySet()
            val count = terms.count { it in tokens }
            val hasName = line.names.any { it.titled || (frequencies[it.text] ?: 0) >= 2 }
            val event = change.containsMatchIn(text)
            val role = identity.containsMatchIn(text)
            val cause = reason.containsMatchIn(text)
            val pending = thread.containsMatchIn(text)
            var score = (if (hasName) 4 else 0) + (if (text.length in 48..265) 3 else 0) +
                (if (event) 7 else 0) + (if (cause) 3 else 0) + (if (time.containsMatchIn(text)) 2 else 0)
            if (greeting.containsMatchIn(text) || StoryScenes.smallTalk.containsMatchIn(text)) score -= 9
            if (text.length < 20 || text.length > 420 || text.endsWith('?')) score -= 5
            when (mode) {
                Intent.LOOKUP, Intent.QUESTION -> {
                    if (count == 0 || names.isNotEmpty() && names.none { it in tokens }) return@mapIndexedNotNull null
                    if (mode == Intent.LOOKUP && count != terms.size) return@mapIndexedNotNull null
                    score += count * 18
                    if (subject != null) {
                        val name = line.names.firstOrNull { it.text.startsWith("$subject ", true) }?.text ?: subject
                        val index = text.indexOf(name, ignoreCase = true)
                        val descriptor = if (index >= 0) text.drop(index + name.length).take(65) else ""
                        if (descriptor.startsWith("’s ") || descriptor.startsWith("'s ")) score -= 22
                        if (descriptor.startsWith(" is ") || descriptor.startsWith(" was a ")) score += 12
                        if (identity.containsMatchIn(descriptor)) score += 12
                        if (relative.containsMatchIn(descriptor)) score += 10
                        if (index in 0..18) score += 6
                        if (index > 0 && identity.containsMatchIn(text.take(index).takeLast(25))) score += 12
                        if (text.endsWith('”') && text.length < 55 || text.startsWith("“$name,")) score -= 18
                        if (name != subject) score += 8
                        if (turningPoint.containsMatchIn(text)) score += 6
                    }
                    if (renting && tenancy.containsMatchIn(text)) score += 40
                    if (hypothetical.containsMatchIn(text)) score -= 35
                    if (mode == Intent.LOOKUP && speculation.containsMatchIn(text)) score -= 8
                    if (meet && meeting.containsMatchIn(text)) score += 25
                    if (why && cause) score += 15
                    if (why && i < lines.lastIndex && background.containsMatchIn(lines[i + 1].second.text)) score += 14
                    if (query.startsWith("when", true) && time.containsMatchIn(text)) score += 14
                    if (query.startsWith("where", true) && venue.containsMatchIn(text)) score += 9
                }
                Intent.THREADS -> {
                    if (!pending || greeting.containsMatchIn(text)) return@mapIndexedNotNull null
                    if (resolutions.any { (index, later) -> index > i && later.count { it in tokens } >= 2 }) return@mapIndexedNotNull null
                }
                Intent.PEOPLE -> {
                    if (!hasName || text.length < 20 || StoryScenes.smallTalk.containsMatchIn(text)) return@mapIndexedNotNull null
                    if (role) score += 6
                    if (introduction.containsMatchIn(text) && line.names.size > 1) score += 9
                    score += line.names.count { it.text in principal } * 5
                    score += line.names.size.coerceAtMost(3) * 3
                }
                Intent.RECAP -> {
                    score += 12 - (lines.lastIndex - i).coerceAtMost(12)
                    if (line.names.size >= 2 && venue.containsMatchIn(text)) score += 9
                }
                Intent.SUMMARY, Intent.DETAILS -> {
                    if (role) score += 2
                    if (turningPoint.containsMatchIn(text)) score += 13
                    if (hypothetical.containsMatchIn(text) || speculation.containsMatchIn(text)) score -= 12
                    score += line.names.distinctBy { it.text }.count { it.text in principal }.coerceAtMost(2) * 5
                    if (text.startsWith("“") && text.contains("you", true)) score -= 4
                }
            }
            Candidate(source, line, i, score)
        }
        if (candidates.isEmpty()) return emptyList()
        val pool = if (mode == Intent.RECAP) candidates.takeLast(22) else candidates
        val best = pool.maxOf { it.score }
        val ranked = pool.sortedWith(compareByDescending<Candidate> { it.score }.thenByDescending { it.index })
        val chosen = mutableListOf<Candidate>()
        fun add(c: Candidate) {
            if (chosen.size < limit && chosen.none { it.line.text == c.line.text }) chosen += c
        }
        if (mode == Intent.SUMMARY && lines.size > limit) {
            for (part in 0 until limit) {
                val start = if (part == limit - 1) maxOf(lines.size * part / limit, lines.size * 94 / 100) else lines.size * part / limit
                val end = if (part == 0) maxOf(1, lines.size / 10) else lines.size * (part + 1) / limit
                ranked.firstOrNull { it.index in start until end && it.line.text.length >= 24 }?.let(::add)
            }
        } else {
            for (item in ranked) {
                if (specific && item.score < best - (if (why) 10 else 15)) break
                if (mode == Intent.RECAP && item.line.text.length < 16) continue
                if (!specific && item.score < 1 && mode != Intent.RECAP && mode != Intent.THREADS) continue
                if (mode == Intent.PEOPLE && chosen.any { other ->
                        item.line.names.all { name -> other.line.names.any { it.text == name.text } }
                    }) continue
                add(item)
                if (chosen.size == limit) break
            }
        }
        val selected = chosen.map { it.index }.toMutableSet()
        if (mode == Intent.THREADS) for (item in chosen) {
            val start = maxOf(0, item.index - 4)
            val questions = (start until item.index).filter { lines[it].second.text.endsWith('?') }
            selected += questions.takeLast(2)
        }
        if (meet) {
            val intro = chosen.firstOrNull { introduction.containsMatchIn(it.line.text) }
            if (intro != null) {
                (maxOf(0, intro.index - 12) until intro.index).lastOrNull { venue.containsMatchIn(lines[it].second.text) }?.let(selected::add)
            }
        }
        if (query.startsWith("who", true) && subject == null && mode == Intent.QUESTION) {
            val index = chosen.firstOrNull()?.index
            if (index != null && index + 2 < lines.size && named.containsMatchIn(lines[index + 1].second.text)) {
                selected += index + 1
                selected += index + 2
            }
        }
        if (why || mode == Intent.RECAP) {
            if (why) for (choice in chosen) {
                val next = choice.index + 1
                if (next < lines.size && (reason.containsMatchIn(lines[next].second.text) || background.containsMatchIn(lines[next].second.text))) selected += next
                if (choice.line.text.startsWith("So ") && choice.index > 0) selected += choice.index - 1
            }
            val last = lines.last().second.text
            if (!why && last.length > 18 && !greeting.containsMatchIn(last)) selected += lines.lastIndex
        }
        return selected.sorted().map { Hit(lines[it].first, lines[it].second.text) }.distinctBy { it.text }
    }
}
