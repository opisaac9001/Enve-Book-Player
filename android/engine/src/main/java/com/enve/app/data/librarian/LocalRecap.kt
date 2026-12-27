package com.enve.app.data.librarian

internal object LocalRecap {
    private val speech = Regex("""[”"] (said|asked|cried|answered|replied|interrupted|declared|whispered|shouted|called|admitted|exclaimed) ((?:(?:Mr|Dr|Mrs)\. |the (?:little |young |old |poor )?)?[\p{L}-]+(?: \p{Lu}\p{Ll}+)?)""")
    private val action = Regex("""\b(?:took|threw|added|told|ran|struck|broke|left|gave|came|brought|went|fell|opened|hit|pulled|seized|saw|set|crossed|carried|grabbed|saved|stopped|rushed|slapped|stepped|reached|picked|turned|walked|helped|met|found|drew|started|began|asked|agreed|heard|sent|lost|handed|made|decided|returned|killed|stood|changed|noticed|called|freed|unlocked|tipped|cried|hoped|had hope)\b""")
    private val result = Regex("""\b(?:so that|because|therefore|at last|no longer|instead|to save|in order to|refusal|refused|danger|fear(?:ing)?|promised|killed|died|lost|free|suddenly|at once|immediately|threatened|discovered|admitted|offer of|afraid of|death)\b""")
    private val opener = Regex("""^(?:And with these words|And then|And|Then|But|For|At length|Thereafter|In the meantime|With these words|At that moment|In an instant)\b,? +""")
    private val pronoun = Regex("""^(?:He|She|They|It|His|Her|Their|There) """)
    private val capital = Regex("""\b\p{Lu}{4,}\b""")
    private val dialogue = Regex("""[“"]([^”"\n]+)[”"]""")
    private val aside = Regex("""—[^—\n]{2,40}—""")
    private val breakPoint = Regex("""(?<=[!?])\s+|(?<=[.!?][”"])\s+(?=\p{Lu})|(?<!Mr\.)(?<!Mrs\.)(?<!Dr\.)(?<!\b\p{Lu}\.)(?<=[.!?])\s+(?=[“"‘\p{Lu}])""")
    private val author = Regex("""\b(?:I|we|myself|my|our|you|your|me)\b""", RegexOption.IGNORE_CASE)
    private val actionClause = Regex("""[,;] (?:and |when |but )?((?:the |The )?\p{Lu}\p{Ll}+(?: \p{Lu}\p{Ll}+)?)(?:, [^,]{3,40},(?: and [^,]{2,36},)?)? ([a-z]+(?:ed|s) .+)""")
    private val report = Regex("""(?:, | and )(?:[a-z]+ ){0,3}(?:cried out|said|shouted|whispered|called)(?: in [^:]+)?:$""")
    private val unfinishedThought = Regex("""\b(?:only|one) thing [^.!?]{0,35}I (?:am |’m )?(afraid of|worried about|looking for|waiting for|thinking about|hoping for|dreaming of)\b""")
    private val motive = Regex(""", (fearing|hoping|trying|wanting|needing) ([^,]{3,50}),""")
    private val directed = Regex("""looked (?:for a moment )?at ((?:(?:Mr|Mrs)\. )?\p{Lu}\p{Ll}+)""")
    private val contextClause = Regex(""", (?:which |who )[^,]{15,100}, (?=(?:[a-z]+ed|stood|went|saw|was|had|is|has)\b)""")
    private val called = Regex("""[”"] ((?:(?:Mr|Mrs)\. |the )?\p{Lu}\p{Ll}+) (asked|said|replied|cried|answered|whispered|shouted|ordered)\b""")
    private val consequence = Regex("""[;.] (?:and |but )?(?:this time |then )?(it|he|she|they) ([a-z]+ed\b[^“”"]{8,170}\.)$""")
    private val reaction = Regex("""(?:[.!?] |^)((?:Nobody|No one|Everybody|Everyone|Nothing) [^.“”"]{3,50}\.)$""")
    private val parenthesis = Regex("""\([^()]{20,160}\) """)
    private val commentary = Regex("""^(?:So |And so )?it was (?:indeed|true): """, RegexOption.IGNORE_CASE)
    private val introduction = Regex("""[\p{Lu}][\p{Ll}]+\..*, .*""")
    private val firstPersonQuestion = Regex("""[”"] I asked\b[^“"]*?[“"]([^”"]+\?)""")
    private val quotedReply = Regex("""\b(?:said|answered|replied), [“"]([^”"]+)""")
    private val denial = Regex("""I (?:didn’t|didn't|did not) (take|give|write|bite|leave|make|steal|break|hurt|kill|tell|touch|send|open|call|ask|know) ([\p{L} ]{2,50}),?\.?""")
    private val acknowledgement = Regex("""^(?:I know|Yes|No|Of course|Oh|Exactly|Well)\b""")

    private val label = Regex("""(?i)^[“"]?you(?:’re|'re| are) (an? [a-z-]+)[.!]$""")
    private val refusal = Regex("""(?i)\b(?:my refusal|I (?:refuse|decline)|I (?:will not|won't|won’t|cannot) accept)\b""")
    private val marriage = Regex("""(?i)\b(?:marry (?:me|you)|lead you to the altar|offer of marriage|propose to you)\b""")
    private val objection = Regex("""^[“"]I (?:won’t|won't|will not|refuse)[.!][”"]""")

    private fun exchange(lines: List<String>): String? {
        if (lines.size < 2) return null
        val last = lines.last()
        val previous = lines[lines.lastIndex - 1]
        if (listOf(previous, last).any { !it.startsWith('“') && !it.startsWith('"') }) return null
        fun speaker(line: String): String? = (speech.find(line)?.groupValues?.get(2) ?: called.find(line)?.groupValues?.get(1))
            ?.takeIf { it != "I" && (it.startsWith("the ") || it.first().isUpperCase()) }
        val first = speaker(previous) ?: return null
        val second = speaker(last) ?: return null
        if (first == second) return null
        val subject = first.replaceFirstChar(Char::uppercase)
        val reply = second.replaceFirstChar(Char::uppercase)
        val claim = dialogue.findAll(previous).lastOrNull()?.groupValues?.get(1)?.let(label::matchEntire)
        val answer = dialogue.findAll(last).lastOrNull()?.groupValues?.get(1) ?: return null
        if (claim != null) {
            val role = claim.groupValues[1]
            if (answer.trimEnd('.', '!') in listOf("I am $role", "I’m $role", "I'm $role")) {
                return "$subject called $second $role. $reply admitted it."
            }
        }
        if (refusal.containsMatchIn(last) && marriage.containsMatchIn(previous) &&
            lines.takeLast(3).any { it.contains("proposal", true) }) {
            return "$reply turned down $first’s marriage proposal."
        }
        val outcome = reaction.find(last)
        if (objection.containsMatchIn(previous) && outcome != null && answer.length in 5..110) {
            val order = called.find(last) ?: return null
            val request = lines.getOrNull(lines.lastIndex - 2)?.takeIf { speaker(it) == second }
            val words = request?.let { dialogue.find(it)?.groupValues?.get(1) }
            val lead = if (words != null && words.length in 6..70 && words.endsWith('!')) {
                "$reply said, “$words” $subject refused."
            } else "$subject refused."
            return "$lead $reply " + order.groupValues[2] + ", “$answer” " + outcome.groupValues[1]
        }
        return null
    }

    private data class Beat(val text: String, val score: Int, val spoken: Boolean)

    fun tell(text: String, window: ReturnWindow): String {
        val lines = text.lines().filter(String::isNotBlank)
        exchange(lines)?.let { return it }
        val beats = mutableListOf<Beat>()
        for (paragraph in lines) {
            if (paragraph.length < 20) continue
            val speaker = speech.find(paragraph)
            val quoted = paragraph.startsWith('“') || paragraph.startsWith('"')
            if (quoted) {
                val question = firstPersonQuestion.find(paragraph)
                val reply = quotedReply.find(paragraph)
                val target = directed.find(paragraph)?.groupValues?.get(1)
                val tag = called.find(paragraph)
                val statement = when {
                    question != null -> "The narrator asked, “" + question.groupValues[1].replaceFirstChar(Char::uppercase) + "”"
                    reply != null && target != null -> {
                        val words = reply.groupValues[1].substringBefore(';').substringBefore(". ")
                        "The verdict on $target was “$words…”"
                    }
                    tag != null -> {
                        val words = dialogue.find(paragraph)?.groupValues?.get(1)?.trimEnd(',')
                        if (words != null && words.length in 6..145) {
                            val subject = tag.groupValues[1].replaceFirstChar(Char::uppercase)
                            val quote = if (words.last() in ".!?") words else "$words."
                            val response = reaction.find(paragraph)?.groupValues?.get(1)?.let { " " + it }.orEmpty()
                            subject + " " + tag.groupValues[2] + ", “$quote”" + response
                        } else null
                    }
                    speaker != null -> reported(paragraph, speaker)
                    else -> null
                }
                if (statement != null && statement.substringAfter('“').any { it.isLowerCase() } &&
                    !introduction.matches(statement.substringAfter('“'))) {
                    val decisive = statement.contains(" suggested ") || reaction.containsMatchIn(statement)
                    beats += Beat(statement, (if (decisive) 12 else 4) + (if (question != null || reply != null) 5 else 0) +
                        (if (result.containsMatchIn(paragraph)) 3 else 0), true)
                }
                if (paragraph.length < 320) continue
            }
            for (raw in breakPoint.split(paragraph)) {
                if (raw.length < 18 || !raw.first().isUpperCase() || raw.last() !in ".!?。！？:”\"") continue
                if (raw.contains('”') && !raw.contains('“') || author.containsMatchIn(raw.substringBefore('“'))) continue
                val detail = shorten(raw)
                if (detail.length !in 20..260 || StoryScenes.smallTalk.containsMatchIn(detail) && !action.containsMatchIn(detail)) continue
                val names = StoryNames.scan(detail)
                val score = (if (raw.contains(", so ") || raw.contains("” so ") || raw.contains(" because ")) 5 else 0) +
                    (if (names.isNotEmpty()) 4 else 0) + (if (names.size >= 2) 4 else 0) +
                    (if (result.containsMatchIn(raw)) 5 else 0) + action.findAll(raw).take(3).count() * 2 +
                    (if (LibrarianEvidence.turningPoint.containsMatchIn(raw)) 4 else 0) -
                    (if (pronoun.containsMatchIn(detail)) 2 else 0)
                beats += Beat(detail, score, false)
            }
        }
        if (beats.isEmpty()) return ""
        val end = beats.lastIndex
        val lastSpeech = beats[end]
        val thought = unfinishedThought.find(text.takeLast(420))
        if (thought != null && lastSpeech.spoken && lastSpeech.text.contains(" answered, “It’s ")) {
            val speaker = lastSpeech.text.substringBefore(" answered")
            val response = lastSpeech.text.substringAfter(" answered, “It’s ").trimEnd('”', '.')
            if (!response.contains("…") && response.length < 65 && text.takeLast(500).contains(speaker, true)) {
                return speaker + " said the one thing they were " + thought.groupValues[1] + " was " + response + "."
            }
        }
        val setup = (maxOf(0, end - 6) until end).reversed().maxByOrNull { beats[it].score - (end - it) / 3 }
        val chosen = mutableListOf(end)
        if (setup != null && beats[setup].score >= 2 && (!lastSpeech.spoken || beats[setup].spoken || beats[setup].score >= 6)) {
            chosen.add(setup)
            if (window == ReturnWindow.EXTENDED && !beats[end].spoken && end - setup > 1) {
                (setup + 1 until end).lastOrNull { beats[it].score >= 7 }?.let(chosen::add)
            }
        }
        return chosen.sorted().map { beats[it].text }.distinct().joinToString(" ")
    }

    private fun reported(raw: String, match: MatchResult): String? {
        val (_, speaker) = match.destructured
        if (speaker in listOf("she", "he", "I", "it", "they")) return null
        val quotes = dialogue.findAll(raw).map { it.groupValues[1] }.toList()
        val first = quotes.firstOrNull() ?: return null
        val tail = raw.substring(match.range.last + 1).substringAfter("“", "").substringBefore("”")
        val subject = speaker.replaceFirstChar(Char::uppercase)
        val action = consequence.find(raw)
        if (action != null && raw.substring(match.range.last + 1).trimStart().startsWith(";")) {
            return subject + " " + action.groupValues[2]
        }
        if (first.startsWith("I want ") && tail.startsWith("let’s ", true) && first.length + tail.length < 155 &&
            !author.containsMatchIn(tail) && tail.endsWith('.')) {
            return subject + " wanted " + first.removePrefix("I want ").trimEnd(',') + " and suggested they " + tail.drop(6)
        }
        val statement = when {
            tail.isNotEmpty() && tail.contains("’re ") -> tail
            tail.isNotEmpty() && (tail.length > first.length || acknowledgement.containsMatchIn(first)) -> tail
            else -> first
        }.trim().trimEnd(',', '—')
        val sentences = breakPoint.split(statement)
        val phrase = sentences.firstOrNull { result.containsMatchIn(it) }
            ?: sentences.firstOrNull { it.length in 25..160 && it.contains(" to ") }
            ?: sentences.first().substringBefore("; ")
        if (phrase.length !in 10..180 || acknowledgement.containsMatchIn(phrase) && phrase.length < 25 || phrase.contains(" it.") && phrase.length < 25) return null
        val complete = when {
            phrase.last() in ".!?" -> phrase
            first == phrase + "," -> "$phrase."
            else -> phrase.substringBeforeLast('—').trimEnd() + "…"
        }
        val denied = denial.matchEntire(phrase)
        if (denied != null) {
            val verb = denied.groupValues[1].removeSuffix("e") + "ing"
            return subject + " denied " + verb + " " + denied.groupValues[2] + "."
        }
        val verb = if (complete.endsWith('?')) "asked" else match.groupValues[1]
        return "$subject $verb, “" + complete.replaceFirstChar { it.uppercase() } + "”"
    }

    private fun shorten(source: String): String {
        var text = opener.replace(source, "")
        text = commentary.replace(parenthesis.replace(text, ""), "").replaceFirstChar(Char::uppercase)
        text = capital.replace(text) { it.value.lowercase().replaceFirstChar(Char::uppercase) }
        text = aside.replace(text, " ")
        if (text.length > 245) {
            val clause = actionClause.find(text) ?: return text
            val reason = motive.find(clause.value)
            text = clause.groupValues[1].replaceFirstChar(Char::uppercase) + " " + clause.groupValues[2]
            if (reason != null && reason.value !in text) {
                text = reason.groupValues[1].replaceFirstChar(Char::uppercase) + " " + reason.groupValues[2] + ", " + text
            }
        }
        text = report.replace(text, "")
        if (text.length > 140) text = contextClause.replace(text, " ")
        text = text.replace(" had hope that ", " hoped ").replace(" as hard as she could", "")
            .replace(" as hard as he could", "").replace(" knew very well ", " knew ")
            .replace(", and therefore ", ", so ").replace(" upon ", " on ")
            .replace(" was much pleased to hear ", " was glad to hear ")
        text = text.trimEnd(':', ',')
        if (text.lastOrNull() !in ".!?。！？”\"".toList()) text += "."
        return text
    }
}
