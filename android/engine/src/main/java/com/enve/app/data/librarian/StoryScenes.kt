package com.enve.app.data.librarian

internal data class StoryLine(val text: String, val names: List<StoryName>, val paragraph: Int)
internal data class StoryScene(val first: String, val second: String, val text: String, val role: String? = null, val action: String? = null)

internal object StoryScenes {
    private const val ROLE = "mother|father|brother|sister|daughter|son|wife|husband|friend|mentor|uncle|aunt|cousin|rival|teacher|partner|apprentice|enemy|guardian|ally|companion|fiancé|fiancée|niece|nephew|secretary|assistant|employer"
    private val possessive = Regex("""^['’]s (?:elder |older |younger |best |dearest |only |little )?($ROLE)\b(?![’'])""")
    private val namedRole = Regex("""^(?:['’]s |,? ?(?:met|found|joined|visited|called|followed|and|with|to) (?:his|her|their) )(?:elder |older |younger |best |dearest |only |little )?($ROLE),?$""")
    private val action = Regex("""^(?:had |has )?(rescued|saved|betrayed|protected|defended|married|adopted|trained|mentored|taught|arrested|captured|freed|killed|wounded|attacked|defeated|accused|blackmailed|forgave|abandoned|trusted|warned|confided in|begged|persuaded|refused|invited|embraced|accompanied|proposed to|apologized to|quarrelled with|danced with|wrote to|engaged to|fell in love with|comforted|congratulated|followed|sacrificed herself for|sacrificed himself for)$""")
    private val met = Regex("""^(?:had )?(?:first )?(?:met|ran into|crossed paths with|was introduced to|became acquainted with)$""")
    private val joint = Regex("""^ (?:had )?(?:first )?(?:met|crossed paths)\b""")
    private val setting = Regex("""\b(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|morning|afternoon|evening|night|noon|midnight|yesterday|during|while|when|at|inside|outside|near|in the|on the|on a|for the first time|first met|was \p{L}+ing|were \p{L}+ing|had gone|had come|went to|stopped by|came to)\b""", RegexOption.IGNORE_CASE)
    private val venue = Regex("""\b(?:at|in|into|inside|outside|to|near|through|from) (?:the |a |an )?[^,.;:!?\n]{0,52}\b(?:laboratory|hospital|shop|school|station|market|inn|hotel|bridge|garden|store|library|park|hall|lake|river|court|church|street|office|restaurant|theatre|ball|party)\b""", RegexOption.IGNORE_CASE)
    private val activity = Regex("""\b(?:holding|carrying|working|trying|examining|bending|running|discover(?:y|ed)|reading|experiment|studying|looking for|searching|waiting|buying|selling)\b""", RegexOption.IGNORE_CASE)
    private val continuation = Regex("""^(?:He|She|They|It|Both|That|There|While|At the time|The two)\b""")
    private val uncertain = Regex("""\b(?:if|perhaps|maybe|rumou?red|allegedly|dreamed|wished|pretended|might|could|would|unless)\b|\?""", RegexOption.IGNORE_CASE)
    val smallTalk = Regex("""\b(?:hello|hi|greeted|waved|nodded|smiled|smile|goodbye|good morning|good evening)\b""", RegexOption.IGNORE_CASE)
    private val pronoun = Regex("""^(He|She) (?:had )?([a-z ]{3,26}) $""")
    private val motion = Regex("""\b(?:was|went|stood|arrived|came|walked|hurried|rushed|ran|rode|stepped|entered|found|took)\b""")
    private val encounter = Regex("""\b(?:at each other|to each other|each other’s eyes|face to face|one another)\b""")
    private val sharedAction = Regex("""^ (?:had |were |both |had both |were both )?(?:watched|promoted|refused|travelled|traveled|investigated|discovered|agreed|decided|fled|escaped|fought|arrived|quarrelled|attended|rescued)\b""")
    private val interaction = Regex("""\b(?:each other|one another|together|looked at|turned to|went with|walked|danced|met|offered|gave|led|took|refused|invited|left|told|brought|called on|kissed|advised|spoke to|joined|parted from|followed|helped|confessed|watched|exchanged|sent|carried|reached|sat|stood|recognized|handed|love|friend|sister|brother|mother|father|daughter|marriage|wedding|married)\b""")
    private val statedRole = Regex("""^(?:is|was|became|will (?:soon )?be) (?:the |a |an )?($ROLE) of$""")
    private val speech = Regex("""[,”"] (?:said|replied|cried|whispered|answered|declared|promised|begged) $""")
    private val subject = Regex("""\b(?:friends?|friendship|marry|marriage|love|sisters?|brothers?|rescue|promise|danger|death|wedding|confession|award|leave|win|won|passed)\b""", RegexOption.IGNORE_CASE)
    private val addressing = Regex("""[“"](?:I|you|we|it|what|how|where|why|will|do|can|would|could|please|oh|have|are|did|let|don|tell)\b""", RegexOption.IGNORE_CASE)
    private val attribution = Regex("""\b(?:thought|believed|suspected|imagined|claimed|convinced|persuaded|denied|heard|hoped|wondered|feared)\b""", RegexOption.IGNORE_CASE)
    private val possession = Regex("""^[’']s (?:[a-z-]+ ){0,2}(?:purse|letter|key|money|ring|sword|passport|watch|diary|wallet|photograph)\b""")
    private val paired = Regex("""\b(?:each other|one another|together|arm in arm|dancing|parted|hand in hand)\b""")
    private val dialogue = Regex("""^[,!][”"] (?:said|asked|cried|whispered|replied|pleaded|answered|exclaimed|begged)$""")
    private val introduction = Regex("""\b(?:introducing (?:us|them|the two)|introduced (?:us|them|the two)|let me introduce|meet my)\b""", RegexOption.IGNORE_CASE)

    fun relevance(scene: StoryScene): Int =
        (if (subject.containsMatchIn(scene.text)) 5 else 0) +
            (if (paired.containsMatchIn(scene.text)) 4 else 0) +
            (if (venue.containsMatchIn(scene.text)) 2 else 0) +
            (if (setting.containsMatchIn(scene.text)) 1 else 0)

    private fun context(lines: List<StoryLine>, i: Int, introduction: Boolean): String {
        val line = lines[i]
        fun nearby(at: Int): String? {
            val text = lines.getOrNull(at)?.text ?: return null
            if (text.length > 300 || smallTalk.containsMatchIn(text) || !setting.containsMatchIn(text)) return null
            return text.takeIf { continuation.containsMatchIn(it) || line.names.any { n -> text.startsWith(n.text + " ") } }
        }
        val before = nearby(i - 1)
        val earlier = before?.let { nearby(i - 2) }
        val after = nearby(i + 1)
        if (!introduction) return listOfNotNull(earlier, before, line.text, after).joinToString(" ")
        val prior = lines.subList(maxOf(0, i - 12), i).map { it.text }.filter { it.length <= 320 }
        val where = prior.lastOrNull { !venue.containsMatchIn(line.text) && venue.containsMatchIn(it) }
        val doing = prior.lastOrNull { activity.containsMatchIn(it) && !uncertain.containsMatchIn(it) }
        return (prior.filter { it == where || it == doing }.distinct() + line.text).joinToString(" … ")
    }

    fun find(lines: List<StoryLine>, i: Int, resolve: (String) -> String, person: (String) -> Boolean): List<StoryScene> {
        val line = lines[i]
        val text = line.text
        val names = line.names
        if (names.isEmpty()) return emptyList()
        val tentative = uncertain.containsMatchIn(text) || attribution.containsMatchIn(text)
        val previous = lines.getOrNull(i - 1)
        val next = lines.getOrNull(i + 1)?.takeIf { it.paragraph == line.paragraph && it.text.length <= 220 }
        fun withContext(): String {
            val before = previous?.takeIf { it.paragraph == line.paragraph && it.text.length <= 200 &&
                (encounter.containsMatchIn(text) || setting.containsMatchIn(it.text)) }?.text
            val after = next?.text?.takeIf { continuation.containsMatchIn(it) || it.startsWith("Neither ") }
            return listOfNotNull(before, text, after).joinToString(" ")
        }
        val result = mutableListOf<StoryScene>()
        if (!tentative && names.size == 1 && previous != null && previous.names.size == 1 && previous.names.first().start == 0 &&
            motion.containsMatchIn(previous.text) && !previous.text.contains('“') && !uncertain.containsMatchIn(previous.text)) {
            val verb = pronoun.matchEntire(text.take(names.first().start))?.groupValues?.get(2)
            val a = resolve(previous.names.first().text)
            val b = resolve(names.first().text)
            if (a != b && verb != null && !text.drop(names.first().end).let { it.startsWith("’s") || it.startsWith("'s") }) {
                val source = previous.text + " " + text
                if (met.matches(verb) && setting.containsMatchIn(source)) result += StoryScene(a, b, source)
                else if (action.matches(verb)) result += StoryScene(a, b, source, action = "Key event")
            }
        }
        if (names.size == 1 && previous?.names?.size == 1 && text.startsWith('“') &&
            text.take(names[0].start).endsWith(", ") && names[0].end == text.length - 1 &&
            speech.containsMatchIn(previous.text.take(previous.names[0].start)) &&
            subject.containsMatchIn(text) && !smallTalk.containsMatchIn(text)) {
            val a = resolve(previous.names[0].text)
            val b = resolve(names[0].text)
            if (a != b && person(a) && person(b)) {
                result += StoryScene(a, b, previous.text + " " + text, action = "In conversation")
            }
        }
        for (j in 1 until names.size) {
            val left = names[j - 1]
            val right = names[j]
            val a = resolve(left.text)
            val b = resolve(right.text)
            if (a == b) continue
            val bridge = text.substring(left.end, right.start).trim()
            val tail = text.drop(right.end)
            val direct = possessive.find(tail)?.groupValues?.get(1)
            val role = namedRole.matchEntire(bridge)?.groupValues?.get(1)
            val introPair = j == 1 && bridge == "," && introduction.containsMatchIn(text)
            val mutual = bridge == "and" && encounter.containsMatchIn(tail) && venue.containsMatchIn(text) &&
                lines.subList(maxOf(0, i - 12), i).any { it.text.contains("introduc", ignoreCase = true) || it.text.contains("caller") }
            val deed = action.matchEntire(bridge)?.groupValues?.get(1)
            val known = names.size == 2 && person(a) && person(b) && !smallTalk.containsMatchIn(text)
            when {
                known && dialogue.matches(bridge) && left.start <= 6 && tail.length in 48..290 && addressing.containsMatchIn(tail) &&
                    (subject.containsMatchIn(tail) || tail.length > 90) ->
                    result += StoryScene(a, b, text + (next?.text?.takeIf { it.endsWith('”') }?.let { " $it" } ?: ""), action = "In conversation")
                tentative -> continue
                direct != null && bridge in setOf("is", "was", "became", ",") ->
                    result += StoryScene(a, b, text, role = "$a · $direct of $b")
                role != null -> result += StoryScene(a, b, text, role = "$b · $role of $a")
                introPair || mutual || met.matches(bridge) || bridge == "and" && joint.containsMatchIn(tail) -> {
                    val evidence = context(lines, i, introPair || mutual)
                    if (introPair || mutual || setting.containsMatchIn(evidence)) result += StoryScene(a, b, evidence)
                }
                known && bridge in setOf("held", "took", "had", "carried", "found", "stole", "returned") && possession.containsMatchIn(tail) ->
                    result += StoryScene(a, b, text, action = "Key event")
                tail.startsWith("’s") || tail.startsWith("'s") -> continue
                known && statedRole.matches(bridge) ->
                    result += StoryScene(a, b, text, action = if (bridge.startsWith("will ")) "Plans" else "Key event")
                deed != null -> result += StoryScene(a, b, text, action = "$a $deed $b")
                known && bridge == "and" && sharedAction.containsMatchIn(tail) && text.length in 70..300 ->
                    result += StoryScene(a, b, withContext(), action = "Together")
                known -> {
                    if (interaction.containsMatchIn(text) && text.length in 65..385 && !bridge.startsWith("’s") &&
                        (interaction.containsMatchIn(bridge) && bridge.length < 60 || paired.containsMatchIn(text) && bridge.length < 40 || bridge == "and" || bridge == "with")) {
                        val passage = withContext()
                        if (!encounter.containsMatchIn(text) || passage != text || text.length >= 100) {
                            result += StoryScene(a, b, passage, action = "Shared scene")
                        }
                    }
                }
            }
        }
        return result
    }
}
