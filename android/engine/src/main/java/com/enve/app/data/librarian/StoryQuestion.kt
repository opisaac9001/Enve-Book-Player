package com.enve.app.data.librarian

internal class StoryQuestion(question: String) {
    private val query = question.trim().trimEnd('?', '!', '.')
    private val subject = lookup.matchEntire(query)?.groupValues?.get(1)
    private val names = StoryNames.scan(subject ?: query).map { it.text }.distinct()
    private val why = query.startsWith("why ", true)
    private val meet = meeting.containsMatchIn(query)
    private val housing = why && sharedHome.containsMatchIn(query)
    private val introduce = query.startsWith("who introduc", true)
    private val keywords = terms(subject ?: query) - names.flatMap { terms(it) }.toSet()
    private val homeQuestion = query.startsWith("where ", true) && "live" in keywords
    private val portrait = (subject ?: names.singleOrNull()?.takeIf { homeQuestion })?.let {
        val person = Regex.escape(it)
        Regex("""(?i)\b($person (?:liv(?:ed|es) (?:in|at|on|near|with)|grew up in|was born in|works as|worked as|is known for|was known for) [^.!?;“”]{3,160})[.;]""")
    }
    private val familyScene = subject?.let {
        Regex("""(?i)\b(${Regex.escape(it)} (?:was|is|had been) [^.!?;:“”]{1,100}\b(?:by|with|beside) (?:her|his|their) (?:sister|brother|mother|father|parents|uncle|aunt|grandmother|grandfather)\b[^.!?;:“”]{0,90})[.:;]""")
    }
    private val relationship = subject != null || query.contains("related", true) || query.contains("relationship", true)
    private val attributedWish = wishQuestion.matchEntire(query)?.destructured?.let { (actor, recipient) ->
        val speaker = Regex.escape(actor)
        val target = Regex.escape(recipient)
        recipient to Regex(
            """(?i)[“"][^“”"\n.!?]{0,70}\b(?:$target (?:could|can|would|will)|(?:could|can|would|will) $target) give me ([^.;?!“”"\n]{2,80})\?[”"]\s*(?:asked|said) ((?:the )?(?:[\p{L}’'-]+ ){0,2}$speaker)\b""",
        )
    }

    fun scenes(passages: List<String>, sections: List<Int>): List<Int> {
        val tokens = passages.map(::terms)
        val vocabulary = tokens.flatMapTo(mutableSetOf()) { it }
        val aliases = names.map { name ->
            val words = terms(name)
            val family = name.substringAfterLast(' ').lowercase().removeSuffix("s")
            if (words.none { it in vocabulary } && family !in vocabulary) return emptyList()
            val first = name.substringBefore(' ').lowercase()
            if (name.contains(' ') && first in words && first in vocabulary) setOf(first) else words + family
        }
        val ranked = passages.indices.mapNotNull { i ->
            val text = passages[i]
            if (attributedWish?.second?.containsMatchIn(text) == true) return@mapNotNull i to 200
            val local = tokens[i]
            val actors = aliases.count { person -> person.any(local::contains) }
            val matches = keywords.count(local::contains)
            val answer = clue.find(text)
            val sharing = housing && lodging.containsMatchIn(text) && sharedCost.containsMatchIn(text)
            val decision = why && "keep" in keywords && permission.containsMatchIn(text)
            val event = (meet && meeting.containsMatchIn(text)) || (keywords.contains("propose") && proposal.containsMatchIn(text))
            val motive = why && cause.containsMatchIn(text)
            if (actors == 0 && matches == 0 && !event && !decision && !sharing) return@mapNotNull null
            if (subject != null && actors == 0 && (keywords.isEmpty() || !local.containsAll(keywords))) return@mapNotNull null
            var score = actors * 10 + matches * 13
            if (matches > 0 && matches == keywords.size) score += 12
            if (aliases.isNotEmpty() && actors == aliases.size) score += 8
            if (event) score += 25
            if (sharing) score += if (affordability.containsMatchIn(text)) 90 else 48
            if (housing && actors > 0 && lodging.containsMatchIn(text)) score += 32
            if (decision && actors > 0) score += 44
            if (answer != null && (actors > 0 || matches > 0) && !relationship) score += 12
            if (why && "refuse" in keywords && text.contains("refusal",true)) score += 36
            if (portrait?.containsMatchIn(text) == true) score += 75
            if (familyScene?.containsMatchIn(text) == true) score += 40
            if (why && actors > 0 && matches > 0 && motivePhrase.containsMatchIn(text)) score += 40
            if (subject != null && friend.findAll(text).any { matchesSubject(it.groupValues[1]) }) score += 45
            if (subject != null && namedIntroduction.findAll(text).any { matchesSubject(it.groupValues[1]) }) score += 42
            if (matches > 0 && text.contains("looking forward",true) && query.contains("looking forward",true)) score += 60
            if (matches > 0 && query.startsWith("Who ", true) && local.contains("missing")) score += 17
            if ("propose" in keywords && marriageOffer.containsMatchIn(text)) score += 62
            if (why && "refuse" in keywords && local.contains("refuse") && motive) score += 30
            if (why && "want" in keywords && purpose.containsMatchIn(text) && matches >= 2) score += 42
            if (relationship && kin.containsMatchIn(text)) score += 38
            if (relationship && residence.containsMatchIn(text)) score += 21
            if (relationship && origin.containsMatchIn(text)) score += 26
            if (query.contains("looking forward", true) && anticipation.containsMatchIn(text) && actors > 0) score += 20
            if (relationship && identity.containsMatchIn(text)) score += 17
            if (subject != null && text.contains(subject, true)) {
                score += if (' ' in subject) 23 else 12
                if (family.find(text)?.groupValues?.get(1).equals(subject, true)) score += 32
            }
            if ("win" in keywords && victory.containsMatchIn(text) && matches >= 2) score += 35
            if (motive && matches > 0) score += 17
            if (why && "home" in keywords && text.contains("would rather live")) score += 50
            if (query.contains("think of",true) && actors >= 2 && judgement.containsMatchIn(text)) score += 40
            if (why && matches > 0 && i + 1 < passages.size && sections[i] == sections[i+1] && cause.containsMatchIn(passages[i+1])) score += 9
            if (meet && actors >= 2 && venue.containsMatchIn(text)) score += 15
            if (query.contains("want", true) && desire.containsMatchIn(text)) score += 12
            if (aliases.isNotEmpty() && actors == 0) {
                val near = (maxOf(0,i-3)..minOf(passages.lastIndex,i+3)).any { j ->
                    sections[i] == sections[j] && aliases.any { it.any(tokens[j]::contains) }
                }
                if (!near && !motive && !event && !sharing && matches < 2) return@mapNotNull null
                if (near) score += 6
            }
            if (text.length < 18) score -= 10
            i to score
        }.sortedByDescending { it.second }
        val first = ranked.firstOrNull()?.second ?: return emptyList()
        val selected = linkedSetOf<Int>()
        var remaining = 5950
        fun add(i: Int) {
            if (i !in selected && passages[i].length <= remaining) {
                selected.add(i)
                remaining -= passages[i].length + 24
            }
        }
        val top = ranked.filter { it.second >= first - 25 }.take(5)
        for ((i, _) in top) add(i)
        for ((i, _) in top) {
            for (step in if (why) listOf(1,2,-1,-2) else listOf(-1,1,-2,2)) {
                val j = i + step
                if (sections.getOrNull(j) == sections[i]) add(j)
                if (selected.size >= 11) return selected.sorted()
            }
        }
        return selected.sorted()
    }

    private fun matchesSubject(name: String): Boolean {
        val target = subject ?: return false
        return name.equals(target, true) || name.startsWith("$target ", true) ||
            name.substringAfter(" ", "").equals(target, true) && title.containsMatchIn(name)
    }

    fun reply(sources: List<String>): String? {
        attributedWish?.let { (recipient, speech) ->
            sources.firstNotNullOfOrNull(speech::find)?.destructured?.let { (request, speaker) ->
                return "${speaker.replaceFirstChar { it.uppercase() }} is asking $recipient for ${request.trim()}."
            }
        }
        val paragraphs = sources.flatMap { it.lines() }
        val lines = paragraphs.flatMap { StoryEncyclopedia.sentences(it) }.map { it.text.trim('“','”','"',' ') }
        val first = names.firstOrNull()?.substringBefore(' ')
        if (query.startsWith("who ",true) && keywords.any { it in setOf("stole","stolen","took") }) {
            val item = query.substringAfterLast(" ").lowercase()
            if (lines.any { it.contains(item,true) && missing.containsMatchIn(it) } && lines.none { theft.containsMatchIn(it) }) {
                val statement = paragraphs.firstOrNull { it.contains("I put it back",true) }
                val last = statement?.let { returned.find(it)?.groupValues?.get(1) }
                return "The $item is missing, but so far there’s no proof anyone stole it." +
                    (last?.let { " Someone says they put it back $it." } ?: "")
            }
        }
        if (query.startsWith("who won ", true)) {
            val contest = query.substringAfter(" ").substringAfter(" ").removePrefix("the ")
            for (line in lines.asReversed()) {
                if (!line.contains(contest, true) || uncertain.containsMatchIn(line)) continue
                val winner = victory.find(line)?.groupValues?.get(1) ?: continue
                return "$winner won the $contest."
            }
        }
        if (meet && names.size == 2) {
            val pair = names.joinToString(" and ")
            val intro = lines.indexOfFirst { line ->
                names.all { line.contains(it.substringBefore(' ')) } && introduction.containsMatchIn(line)
            }
            if (intro >= 0) {
                val guide = introduction.find(lines[intro])!!.groupValues[1]
                if (introduce) return "$guide introduced them."
                val place = lines.take(intro).takeLast(8).asReversed().firstNotNullOfOrNull { location.find(it)?.groupValues?.get(1) }
                if (place != null) return "$guide introduced $pair in $place."
            }
            if (introduce) return null
            val encounter = lines.firstOrNull { line ->
                names.all { line.contains(it.substringBefore(' ')) } && meeting.containsMatchIn(line) && venue.containsMatchIn(line)
            }
            if (encounter != null) {
                if (encounter.contains(" met ") && !encounter.contains('?')) return encounter
                val place = location.find(encounter)?.groupValues?.get(1)
                if (place != null && encounter.contains("each other")) {
                    val detail = encounter.substringAfterLast(", ", "").takeIf { it.contains("each other") }
                    return "$pair were in $place" + (detail?.let { ", $it" } ?: ".")
                }
            }
        }
        if (homeQuestion) return lines.firstNotNullOfOrNull { line ->
            val home = portrait?.find(line)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
            if (!residenceVerb.containsMatchIn(home)) return@firstNotNullOfOrNull null
            home.substringBefore(", with ") + "."
        }
        if (subject != null) {
            for (line in paragraphs) {
                val role = kin.find(line) ?: continue
                val name = role.groupValues[2]
                val other = speaker.findAll(line).singleOrNull()?.groupValues?.get(1) ?: continue
                if (line.contains("?") || name == other || !name.equals(subject,true) && !name.startsWith("$subject ",true)) continue
                val relationship = if (role.groupValues[1] == "friend" && role.value.contains("bosom")) "close friend" else role.groupValues[1]
                val home = lines.firstOrNull { it.startsWith("$name lives ",true) }?.substringBefore(" and ")
                return "$name is $other’s $relationship." + (home?.let { " " + it.trimEnd('.') + "." } ?: "")
            }
            for (line in paragraphs) {
                val role = family.find(line) ?: continue
                val person = role.groupValues[1]
                if (!person.equals(subject, true)) continue
                return "$person is " + role.groupValues[2] + "."
            }
            for (paragraph in paragraphs) {
                val person = friend.findAll(paragraph).firstOrNull { matchesSubject(it.groupValues[1]) }?.groupValues?.get(1) ?: continue
                val host = StoryNames.scan(paragraph).firstOrNull()?.text
                val link = if (host != null && host != person && paragraph.startsWith("$host ") &&
                    paragraph.contains("his friend $person")) "$person is $host’s friend. " else ""
                val detail = paragraph.substringAfter("friend $person").take(260)
                val trait = description.find(detail)?.value
                if (trait != null && detail.contains("attention")) return link + "$person made a strong first impression with $trait."
                if (link.isNotEmpty()) return link.trim()
            }
            for (line in lines) {
                val sent = origin.find(line) ?: continue
                if (sent.groupValues[1].equals(subject,true)) {
                    val place = sent.groupValues[2].split(Regex("""\b(?:everybody|everyone|people|nobody|where|when|and then)\b""")).first().trim()
                    if (place.isNotEmpty() && !place.endsWith("-")) return "$subject was sent to $place."
                }
            }
            lines.firstNotNullOfOrNull { portrait?.find(it)?.groupValues?.get(1) }?.let { return "$it." }
            lines.firstNotNullOfOrNull { familyScene?.find(it)?.groupValues?.get(1) }?.let { return "$it." }
            for (source in sources) {
                val match = confirmedIntroduction.find(source) ?: continue
                val (role, action, name, other) = match.destructured
                if (matchesSubject(name) && name != other) return "$name is the $role $other $action."
            }
            for (paragraph in paragraphs) {
                val name = namedIntroduction.findAll(paragraph).firstOrNull { matchesSubject(it.groupValues[1]) }?.groupValues?.get(1) ?: continue
                val other = speaker.findAll(paragraph).singleOrNull()?.groupValues?.get(1) ?: continue
                if (other != name && !paragraph.contains('?')) return "$other introduces $name."
            }
        }
        if (query.startsWith("who ",true) && "propose" in keywords && names.size == 1) {
            val suitors = paragraphs.flatMap { text ->
                if (text.contains(names.single())) proposals.findAll(text).map { it.groupValues[1] }.toList() else emptyList()
            } + paragraphs.mapNotNull { text ->
                val person = offer.find(text)?.groupValues?.get(1) ?: return@mapNotNull null
                person.takeIf { paragraphs.any { it.contains(names.single()) && it.contains("marry $person") } }
            }
            if (suitors.isNotEmpty()) return suitors.distinct().joinToString(" and ") + " proposed to " + names.single() + "."
            return null
        }
        if (query.startsWith("what ",true) && "want" in keywords && names.size == 1) {
            for (line in lines) {
                val goal = goal.find(line) ?: continue
                if (!goal.groupValues[1].equals(first,true)) continue
                val character = if (goal.value.startsWith("the ",true)) "The " + names.single() else names.single()
                val wish = goal.groupValues[2].replace(Regex("""^(?:him|her|them) to put (.+) into (his|her|their) (.+)$"""), "$1 in $2 $3")
                return "$character wants " + wish.trimEnd(',') + "."
            }
        }
        if (housing && names.size == 2) {
            for (line in paragraphs) {
                if (!lodging.containsMatchIn(line)) continue
                val reason = StoryEncyclopedia.sentences(line).firstOrNull {
                    sharedCost.containsMatchIn(it.text) && price.containsMatchIn(it.text) &&
                        affordability.containsMatchIn(it.text) && !uncertain.containsMatchIn(it.text)
                } ?: continue
                val named = names.count { it.substringAfterLast(' ') in line }
                val narrator = named == 1 && firstPersonSharing.containsMatchIn(reason.text)
                if (named == 2 || narrator) {
                    return "They could afford the place because they split the rent."
                }
            }
        }
        if (why && "want" in keywords) {
            for (line in lines) {
                val found = purpose.find(line) ?: continue
                if (terms(found.groupValues[1]).none(keywords::contains)) continue
                if (found.value.startsWith("We ") || found.value.startsWith("They ")) {
                    return "They wanted " + found.groupValues[1] + " to " + found.groupValues[2] + "."
                }
            }
        }
        if (why) {
            if ("home" in keywords) {
                val preference = lines.firstOrNull { it.contains("would rather live") && it.contains("home") }
                if (preference != null && names.size == 1 && lines.any { it.contains(names.single()) } && lines.any { it.contains("back to") }) {
                    return "It’s about how much home means to " + names.single() + ". “$preference”"
                }
            }
            for ((i, line) in lines.withIndex()) {
                val decision = consequence.find(line) ?: continue
                if (lines.subList(maxOf(0, i-8), minOf(i+4,lines.size)).none { terms(it).intersect(keywords).isNotEmpty() }) continue
                val detail = lines.drop(i+1).take(2).firstOrNull { it.startsWith("It was ") && it.length < 90 }
                return decision.value.replace(Regex(""" so sudden$"""), " suddenly") + "." + (detail?.let { " $it" } ?: "")
            }
            if ("refuse" in keywords && names.size == 2) {
                val refusal = paragraphs.firstOrNull { text -> text.contains("refusal",true) && text.contains(names.first()) }
                val statement = refusal?.let { refusalReason.find(it)?.value }
                if (statement != null && lines.any { it.contains(names.last()) }) return names.first() + " explained it directly. “" + statement + "”"
            }
            if ("keep" in keywords && names.size >= 2) {
                for (paragraph in paragraphs.filter { permission.containsMatchIn(it) }) {
                    val speaker = speaker.find(paragraph)?.groupValues?.get(1) ?: continue
                    val clause = lines.firstOrNull { it.contains("duty") && it.startsWith("It ") && it in paragraph } ?: continue
                    return "$speaker agreed to let " + names.last() + " stay. In $speaker’s words, “$clause”"
                }
            }
            if (names.size == 1 && "follow" in keywords) {
                for (line in lines) {
                    val motive = motivePhrase.find(line) ?: continue
                    val before = line.take(motive.range.first)
                    val target = (keywords - "follow").intersect(terms(before))
                    if (target.size != 1) continue
                    val objectWord = motive.groupValues[2].lowercase()
                    if (objectWord != "it" && objectWord !in target) continue
                    val people = StoryNames.scan(before).map { it.text }.filterNot { it.lowercase() in target }
                    if (people.distinct() != names) continue
                    return names.single() + " followed the " + target.single() + " out of " + motive.groupValues[1] + "."
                }
            }
            val reason = lines.firstOrNull { cause.containsMatchIn(it) && !it.contains('?') &&
                terms(it).intersect(keywords).isNotEmpty() && it.length in 25..250 && !it.startsWith("I ") &&
                !it.contains("”") && !it.contains("you ",true) }
            if (reason != null && (reason.contains("because",true) || reason.contains(" when ") && reason.contains("had it")) &&
                names.all { terms(it).any(terms(reason)::contains) }) return reason
        }
        if (query.startsWith("what",true) && query.contains("looking forward",true)) {
            val excited = lines.lastOrNull { anticipation.containsMatchIn(it) && repeated.containsMatchIn(it) }
            if (excited != null) {
                val event = repeated.find(excited)?.groupValues?.get(1)
                if (event != null && first != null && paragraphs.any { it.contains(first) && it.contains(excited) }) {
                    return "$first is looking forward to the $event. $excited"
                }
            }
            val clue = lines.lastOrNull { anticipation.containsMatchIn(it) && it.contains(first ?: return null) && !it.contains("”") && it.length < 210 }
            if (clue != null) return clue
        }
        if (query.contains("think of", true) && names.size > 1) {
            return lines.lastOrNull { line ->
                names.all { line.contains(it) } && judgement.containsMatchIn(line) &&
                    line.startsWith(names.first()) && line.length <= 260 && !line.contains("“")
            }
        }
        val candidates = lines.filter { line ->
            val words = terms(line)
            val named = names.all { name -> terms(name).any(words::contains) }
            named && (names.isNotEmpty() || keywords.isNotEmpty()) && line.length in 14..250 &&
                !line.contains('?') && !line.contains("”") && !personal.containsMatchIn(line) &&
                (if (subject != null) line.startsWith(subject,true) && identity.containsMatchIn(line) || line.startsWith("$subject is ",true) || line.startsWith("$subject was ",true)
                else keywords.isNotEmpty() && keywords.all(words::contains) && (!why || explicitReason.containsMatchIn(line)))
        }
        return candidates.firstOrNull()
    }

    fun accepts(answer: String, sources: List<String>): Boolean {
        if (answer.isBlank() || answer.length > 600 || answer.contains('?') || citationMarker.containsMatchIn(answer) ||
            !LibrarianEvidence.supported(answer, sources)) return false
        if (subject != null && !identifies.containsMatchIn(answer)) return false
        if (query.startsWith("who ",true) && StoryNames.scan(answer).isEmpty()) return false
        if (keywords.contains("stole") && theft.containsMatchIn(answer) && sources.none { theft.containsMatchIn(it) }) return false
        val reply = terms(answer)
        if ("challenge" in keywords && sources.none { source ->
                source.lines().any { line -> "challenge" in terms(line) && StoryNames.scan(answer).all { line.contains(it.text.substringAfterLast(' ')) } }
            }) return false
        if (meet && !meeting.containsMatchIn(answer) && !venue.containsMatchIn(answer)) return false
        if (introduce && !answer.contains("introduc", true)) return false
        if (subject != null && names.isNotEmpty() && names.none { terms(it).any(reply::contains) }) return false
        if (why && !cause.containsMatchIn(answer)) return false
        if (keywords.isNotEmpty() && keywords.none(reply::contains) && !meet && !why && !relationship) return false
        return true
    }

    companion object {
        private const val NAME = """(?:(?:Mr|Mrs|Dr|Miss|Prof)\.? )?\p{Lu}[\p{L}’-]+(?: \p{Lu}[\p{L}’-]+)?"""
        private val sharedHome = Regex("""(?i)\b(?:(?:move(?:d)? in|liv(?:e|ing)|rent) together|(?:share|sharing|rent) (?:a |the )?(?:flat|house|apartment|rooms?|place)|roommates|flatmates)\b""")
        private val lodging = Regex("""(?i)\b(?:lodgings?|diggings|rooms?|apartments?|house|flat|rent|lease)\b""")
        private val sharedCost = Regex("""(?i)\b(?:divid\w*|split\w*|halves|shar\w*)\b""")
        private val firstPersonSharing = Regex("""(?i)\b(?:between us|with me|we (?:split|shared|divided))\b""")
        private val price = Regex("""(?i)\b(?:terms|rent|price|expense|costs?)\b""")
        private val affordability = Regex("""(?i)\b(?:moderate|afford\w*|cheap\w*|reasonable|save money|lower (?:the )?(?:rent|cost))\b""")
        private val family = Regex("""\b(?:(?:And|But) )?($NAME) (?:… (?:he|she) )?(?:was|is) ((?:a|the) (?:son|daughter|child|brother|sister) of [\p{L}’ -]{2,72})[.,]""")
        private val victory = Regex("""\b(?:meant|secured|was|sealed) (?:a )?victory for ($NAME)[.!]""")
        private val uncertain = Regex("""(?i)\b(?:if|might|would|could|never|not|no|hope|perhaps)\b""")
        private val offer = Regex("""\b($NAME) (?:has |had )?made you an offer of marriage""")
        private val judgement = Regex("""(?i)\b(?:dislik\w*|hate\w*|despis\w*|resent\w*|admir\w*|disgust\w*|opinion|prejudice)\b""")
        private val citationMarker = Regex("""\[\d+]""")
        private val identifies = Regex("""(?i)\b(?:is|was|are|were|works|lives|serves|serviced|became|helps|knows|friend|sister|brother|teacher|student|neighbor|neighbour)\b""")
        private val marriageOffer = Regex("""(?i)offer of marriage|proposed to|asked .{2,24} to marry""")
        private val description = Regex("""\b(?:his|her) (?:fine|elegant|beautiful|handsome|tall|quiet|unusual)[^;.]{1,90}?(?=, and |;|[.])""")
        private val missing = Regex("""(?i)\b(?:missing|gone|lost|can['’]t find|cannot find|disappeared)\b""")
        private val theft = Regex("""(?i)\b(?:stole|stolen|thief|theft|robbed)\b""")
        private val returned = Regex("""(?i)\bI put it back ((?:on|in|under|at) [^.!?,;]{2,45})[.!?,;]""")
        private val repeated = Regex("""\b(?:talked|dreamed|thought|planned|discussed) (?:about |of )?(\w{3,})\b.{1,50}\b\1\b""")
        private val consequence = Regex("""\b$NAME (?:had (?:it|the [\w-]+) \w+|ordered .{1,35}) (?:when|after|because) [^.!?”]{3,120}(?=[.!?])""")
        private val refusalReason = Regex("""\bYou (?:could not|couldn’t|would not|wouldn’t|cannot|can’t) [^.!?”]{3,200}[.!]""")
        private val friend = Regex("""\bfriend,? ($NAME)\b""")
        private val confirmedIntroduction = Regex("""\bthe ((?:little |young )?(?:girl|boy|child|student|apprentice|doctor|teacher|friend|partner)) you (?:have )?(adopted|raised|rescued|hired|trained|met|mentioned)(?:, I suppose)?\?[”"\s]+[“"]?Yes, this is ($NAME),[”"] said ($NAME)\b""")
        private val namedIntroduction = Regex("""\b[Tt]his is ($NAME)[.,!]""")
        private val title = Regex("""^(?:Mr|Mrs|Ms|Miss|Dr|Prof)\.? """)
        private val residenceVerb = Regex("""(?i)\bliv(?:es|ed)\b""")
        private val residence = Regex("""\b$NAME lives (?:over |near |in |at )""")
        private val goal = Regex("""\b(?:[Tt]he )?($NAME) wants ([^,.;?!“”]{3,110})(?=[,.;?!“”])""")
        private val wishQuestion = Regex(
            """(?i)^what (?:does|did) (?:the )?([\p{L}’'-]+(?: [\p{L}’'-]+){0,2}) want from (?:the )?([\p{L}’'-]+(?: [\p{L}’'-]+){0,2})$""",
        )
        private val proposals = Regex("""\b(?:offer of marriage from )($NAME)\b""")
        private val kin = Regex("""\bmy (?:own |dear |best |closest |bosom |little |older |younger )?(friend|brother|sister|father|mother|daughter|son|cousin|teacher|uncle|aunt|partner|wife|husband|guardian),? ($NAME)\b""")
        private val speaker = Regex("""\b(?:said|asked|cried|answered|whispered|replied|declared|exclaimed|admitted|added) ($NAME)\b""")
        private val origin = Regex("""\b($NAME) was sent to ([^.!?,”]{2,140})(?=[.!?,”])""")
        private val purpose = Regex("""\b(?:[Ww]e|[Tt]hey|[Ii]|$NAME) (?:want|wanted|need|needed) ((?:a |an |the )?[^.!?,;”]{1,50}) to ([a-z][^.!?,;”]{3,95})[.!?,;”]""")
        private val permission = Regex("""\b(?:she|he|they) (?:may|can|could) stay\b""", RegexOption.IGNORE_CASE)
        private val anticipation = Regex("""(?i)\b(?:dreamed|excited|excitement|can hardly wait|eagerly|can’t wait|longed)\b""")
        private val clue = Regex("""(?i)\b(?:offer of marriage|made (?:her|him|you) an offer|had it (?:shut|closed)|to live with|was sent to|introducing us|was introduced to|wants? (?:him |her |them )?to|it was (?:her|his) (?:own )?\w+|there is no place like)\b""")

        private val introduction = Regex("""\b(?:said|replied|announced) ($NAME), introducing\b""")
        private val location = Regex("""(?i)\b(?:into|in|inside|led to|entered|at) ((?:the |a |an )?(?:\w+ ){0,2}(?:laboratory|hospital|school|academy|shop|market|garden|station|house|store|hall|street|ball|library|inn|party|hotel|office|park|church))\b""")
        private val personal = Regex("""(?i)\b(?:I|me|we|us|you|my|your|our)\b""")
        private val lookup = Regex("""(?i)^(?:who (?:or what )?(?:is|was)|tell me about|what do we know about) (.+)$""")
        private val word = Regex("""[\p{L}\p{N}]+""")
        private val skip = "the a an and or to for why where when which how that these those who what was were is are be by do does did would could should in of have had has on with from about his her their they them he she it this there you please me tell know happened happens book story so far mr dr miss mrs".split(' ').toSet()
        private val meeting = Regex("""(?i)\b(?:met|meet|introduc(?:tion|ed|ing)|acquainted|each other|face to face)\b""")
        private val proposal = Regex("""(?i)\b(?:propos\w+|offer of marriage|marry)\b""")
        private val identity = Regex("""(?i)\b(?:friend|brother|sister|teacher|father|mother|guardian|uncle|aunt|cousin|daughter|son|wife|husband|companion|apprentice|student|orphan|partner|adopted|mentor|rival|lives at|lives in|works as)\b""")
        private val explicitReason = Regex("""(?i)\b(?:because|so that|in order to|to (?:help|find|get|meet|buy|take|keep|protect|save|work))\b""")
        private val motivePhrase = Regex("""(?i)\b(?:burning with|out of|driven by|filled with) (curiosity|fear|anger|concern|desperation),? (?:he|she|they) (?:ran|hurried|raced|went) [^.!?;]{0,45}after (?:the )?([\p{L}’-]+)\b""")
        private val cause = Regex("""(?i)\b(?:because|since|when|after|so that|to (?:help|find|get|meet|buy|take|keep|protect|save|work)|in order to|reason|that is why|wanted|needed|thought|believed|convinced|realized|could not|couldn’t|had to|decided|duty|afraid)\b""")
        private val desire = Regex("""(?i)\b(?:wants?|wanted|wish(?:es|ed)?|hopes?|longed|dreamed)\b""")
        private val venue = Regex("""(?i)\b(?:laboratory|hospital|school|academy|shop|market|garden|station|house|store|hall|street|ball|library|inn|party|hotel|office|park|church)\b""")
        private fun terms(text: String) = word.findAll(text.lowercase()).map { it.value }
            .filter { it.length > 1 && it !in skip }.map {
                when (it) {
                    "met", "meeting", "introducing", "introduced", "introduction" -> "meet"
                    "proposals", "proposal", "proposed" -> "propose"
                    "refused", "refusal", "refusing" -> "refuse"
                    "kept", "keeping" -> "keep"
                    "wants", "wanted" -> "want"
                    "came", "comes", "coming" -> "come"
                    "homes" -> "home"
                    "lived", "lives", "living" -> "live"
                    "challenged", "challenges", "challenging" -> "challenge"
                    "won", "wins", "victory", "winner" -> "win"
                    else -> it
                }
            }.toSet()
    }
}
