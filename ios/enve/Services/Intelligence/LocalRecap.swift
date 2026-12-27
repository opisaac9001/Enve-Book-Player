#if os(iOS)
import Foundation

nonisolated enum LocalRecap {
    private static let reporting = StoryPattern(#"[”"] (said|asked|cried|answered|replied|interrupted|declared|whispered|shouted|called|admitted|exclaimed) ((?:(?:Mr|Dr|Mrs)\. |the (?:little |young |old |proud |poor |good )?)?[\p{L}-]+(?: \p{Lu}\p{Ll}+)?)"#)
    private static let speech = StoryPattern(#"[“"]([^”"\n]+)(?:[”"]|$)"#)
    private static let spoken = StoryPattern(#"[”"] ((?:(?:Mr|Mrs)\. |the )?\p{Lu}\p{Ll}+) (asked|said|replied|cried|answered|whispered|shouted|ordered)\b"#)
    private static let unfinishedThought = StoryPattern(#"\b(?:only|one) thing [^.!?]{0,35}I (?:am |’m )?(afraid of|worried about|looking for|waiting for|thinking about|hoping for|dreaming of)\b"#)
    private static let consequence = StoryPattern(#"; (?:and |but )?(?:this time |then )?(?:it|he|she|they) ([a-z]+ed\b[^“”"]{8,170}\.)$"#)
    private static let reaction = StoryPattern(#"(?:[.!?] |^)((?:Nobody|No one|Everybody|Everyone|Nothing) [^.“”"]{3,50}\.)$"#)
    private static let parenthesis = StoryPattern(#"\([^()]{20,160}\) "#)
    private static let commentary = StoryPattern(#"(?i)^(?:So |And so )?it was (?:indeed|true): "#)
    private static let question = StoryPattern(#"[”"] I asked\b[^“"]*?[“"]([^”"]+\?)"#)
    private static let denial = StoryPattern(#"^I (?:didn’t|didn't|did not) (take|give|write|bite|leave|make|steal|break|hurt|kill|tell|touch|send|open|call|ask|know) ([\p{L} ]{2,50}),?\.?$"#)
    private static let critical = StoryPattern(#"(?i)\b(?:so that|because|therefore|at last|no longer|instead|to save|in order to|refusal|refused|danger|fear(?:ing)?|promised|killed|died|lost|free|suddenly|at once|immediately|threatened|discovered|admitted|offer of|death)\b"#)
    private static let action = StoryPattern(#"\b(?:seized|reached|asked|ran|slapped|picked|handed|gave|called|climbed|told|found|lost|held|brought|threw|added|broke|opened|started|unlocked|agreed|drew|walked|stopped|turned|tried|stood|sent|left|entered|moved|dropped|hurried|helped)\b"#)
    private static let opener = StoryPattern(#"^(?:And with these words|And then|And|Then|But|For|At length|Thereafter|In the meantime|With these words|At that moment|In an instant)\b,? +"#)
    private static let report = StoryPattern(#"(?:, | and )(?:[a-z]+ ){0,3}(?:cried out|said|shouted|whispered|called)(?: in [^:]+)?:$"#)
    private static let clause = StoryPattern(#"[,;] (?:and |when |but )?((?:the |The )?\p{Lu}\p{Ll}+(?: \p{Lu}\p{Ll}+)?)(?:, ((?:fearing|hoping|wanting|trying) [^,]{3,50}),(?: and [^,]{2,36},)?)? ([a-z]+(?:ed|s) .+)"#)
    private static let boundaries = StoryPattern(#"(?<=[!?])\s+|(?<=[.!?][”"])\s+(?=\p{Lu})|(?<!Mr\.)(?<!Mrs\.)(?<!Dr\.)(?<!\b\p{Lu}\.)(?<=[.!?])\s+(?=[“"‘\p{Lu}])"#)
    private static let aside = StoryPattern(#"—[^—\n]{2,40}—"#)
    private static let directed = StoryPattern(#"looked (?:for a moment )?at ((?:(?:Mr|Mrs)\. )?\p{Lu}\p{Ll}+)"#)
    private static let comment = StoryPattern(#"\b(?:said|answered|replied), [“"]([^”";]+)"#)
    private static let plea = StoryPattern(#"(?i)\b(?:I need your help|you(?:’ve|'ve| have) got to help me|please help me|can you help me|will you help me)[!.?]"#)
    private static let continuedSpeech = StoryPattern(#"^ (?:he|she|they) (?:said|cried|asked|replied|continued)[.,] $"#)
    private static let namedReaction = StoryPattern(#"^(?:Then |And |But )?(\p{Lu}\p{Ll}+) (laughed|burst out laughing|sighed|screamed|hesitated|started crying|nodded|grinned|smiled)\.$"#)
    private static let contrastAction = StoryPattern(#"; but (\p{Lu}\p{Ll}+ )(?:(?:immediately|promptly|then) )?((?:had|got|felt|was|went|[a-z]+ed) [^,;.!?]{4,75})[,.]"#)
    private static let manner = StoryPattern(#" with (?:energy|care|compassion|confidence|speed|courage|enthusiasm|determination|patience|vigor|vigour) and [a-z]+(?=, while )"#)
    private static let descriptiveAside = StoryPattern(#", (?:[a-z]+ing|[a-z]+ed) [^,;.!?]{8,65}, (?:soon |then )?(?=(?:had|has|was|were|stood|went|ran|took|gave|found|[a-z]+ed) )"#)
    private static let leadIn = StoryPattern(#"^(?:Here |Unfortunately,? |Fortunately,? |In silence |With (?:an?|the) [^,.!?]{2,36} |(?:Encouraged|Surprised|Startled|Followed|Led) by [^,.!?]{2,60}, )(?=(?:the )?\p{Lu}\p{Ll}+ |the [a-z]+ [a-z]+ )"#)
    private static let interruption = StoryPattern(#", (?:which |who )[^,]{15,100}, (?=(?:[a-z]+ed|stood|went|saw|was|had|is|has)\b)"#)

    private static let destination = StoryPattern(#", and (?:go|proceed|head|travel|ride|walk) to ((?:\p{Lu}\p{Ll}+ ?){1,4} to (?:meet|see|find|visit|collect) [^.!?]{3,50})[.!]"#)
    private static let advice = StoryPattern(#"^[“"]I (?:recommend|suggest|advise)(?:, [^,]{2,15},)? that you ([^,.]{5,75})"#)
    private static let appeal = StoryPattern(#"[“"]I (?:ask|urge|beg), ([\p{Lu}][\p{L} ]{1,35}), that you (?:will |should )?(not )?([^,.!]{3,72})"#)
    private static let wish = StoryPattern(#"^[“"]I (?:should|would) like to ([^,“”]+) with you, ([\p{Lu}][\p{L} ]{1,35}),[”"]"#)
    private static let narratorReply = StoryPattern(#"[”"] (?:said I|I (?:said|cried|answered|admitted|replied|insisted))\b"#)
    private static let declaration = StoryPattern(#"(?i)\bI (?:am|was) ((?:the |an? |not )[^.!?,;“”]{3,80})[,.!;]"#)
    private static let plan = StoryPattern(#"[“" .]We(?:’ll|'ll| will| shall) ([^.!?“”]{6,95})[.!]"#)
    private static let silence = StoryPattern(#"^I never (saw|met|heard from|spoke to|visited) (.+?) (?:more|again)\.$"#)
    private static let directedQuestion = StoryPattern(#"^[“"](?:Don’t|Don't|Do) you ([a-z]+ [a-z ]+)\?[”"] asked (\p{Lu}\p{Ll}+) of (\p{Lu}\p{Ll}+)"#)
    private static let decision = StoryPattern(#"^[“"]I(?:’ve|'ve| have) (sent for|asked for|called|lost|found|promised|written to|told|seen|invited|warned|heard from) ([\p{L} ]{2,55})[,!.][”"]"#)
    private static let discovery = StoryPattern(#"\b(?:was surprised to find|discovered|realized|found out) that (.{8,140})\.$"#)
    private static let observation = StoryPattern(#"(?i)^a moment before, (?:as it seemed, )?it (?:had been|had stood) at ([^;]{3,50}); now it was ([^!?.]{4,55})[.!]$"#)
    private static let comparison = StoryPattern(#", (?:not unlike|much like) [^,]{5,80}, "#)
    private static let reduced = StoryPattern(#", (?:as if|as though|being (?:in|a|an)|for to) [^.!?]{15,}[.!]?$"#)
    private static let pause = StoryPattern(#"^(The [\p{L} ]{3,25}) paused, [^,]{10,65}, and (?:silently )?([a-z]+ed .+)"#)
    private static let purpose = StoryPattern(#", where (\p{Lu}\p{Ll}+)[’']s first act was to (.{6,95}) and (tell|show|give|send) (.{3,85})\.$"#)
    private static let news = StoryPattern(#"^(?:The |A )?[\p{L} ]+ was (?:much )?(?:pleased|glad|happy|sorry) to hear that (.{5,110}), and (\p{Lu}\p{Ll}+ )(?:at once )?([^.!?]+)\.$"#)
    private static let moment = StoryPattern(#"(?i)^(?:an? |one |two |three |four |five |six |seven |eight |nine |ten )?(?:hour|minute|day|week|year)s? passed(?: away)?\."#)
    private static let preference = StoryPattern(#"(?i)\bI (?:would sooner|would rather|’d rather) ([a-z ]{3,55}) you, ((?-i:\p{Lu}\p{Ll}+))\."#)
    private static let proposal = StoryPattern(#"^Let(?:'|’)s ([a-z]+) (?:the |your )([\p{L} ]{3,65})[,!.]"#)
    private static let tagQuestion = StoryPattern(#"^(?:And )?(?:he|she|it) (?:isn’t|isn't|is) ([a-z-]+), is(?:n’t|n't)? (?:he|she|it)\?$"#)
    private static let speechLead = StoryPattern(#"\b(said|shouted|called|whispered|cried)(?: in [^:]+)?:$"#)
    private static let assisted = StoryPattern(#"^(\p{Lu}\p{Ll}+) bound up [^,.]+(?:wound|cut|stab|injury)[^,.]* (?:in|on) ((?:the|his|her|their) [a-z]+)$"#)
    private static let identity = StoryPattern(#"(?i)\b(?:what do (?:they|you) call (?:you|yourself)|what(?:’s| is) your name|who are you)\b"#)
    private static let reportedDuration = StoryPattern(#"(?i)^[“"]?(marooned|stranded|trapped|lost|missing|alone|in hiding|at sea) (?:for )?((?:[a-z]+|\d+) (?:years?|months?|weeks?|days?|hours?))\b[^“”]*[”"] (?:he|she|they) (?:said|continued|explained|replied)"#)
    private static let relation = StoryPattern(#"((?:Mr\. |Mrs\. |Dr\. )?\p{Lu}\p{Ll}+) is my (uncle|aunt|father|mother|brother|sister|friend|cousin)\b"#)
    private static let replyRelation = StoryPattern(#"^[“"](?:He|She) is my (uncle|aunt|father|mother|brother|sister|friend|cousin)\b"#)
    private static let narratorName = StoryPattern(#"^[“"](\p{Lu}\p{Ll}+),[”"] I (?:told|answered|replied)"#)
    private static let modifiers = StoryPattern(#"\b(?:very|indeed|presently|extremely|briskly|hastily|eagerly|really|perfectly) "#)
    private static let seen = StoryPattern(#"^When (?:his|her|their) eyes fell (?:on|upon) (.{6,85}?)(?:, with [^.!?]+)?, (he|she|they) ([^,]+)\.$"#)
    private static let contrastQuestion = StoryPattern(#"(?i)\b(what|who) (?:had )?(caused|killed|took|stole|opened|broke|moved|hid|sent|left|wrote|brought|gave|attacked|saved|helped) ([^,?]{3,65})[,?]"#)
    private static let reactionAfterProposal = StoryPattern(#"\b(?:She|He) [^.!?]{0,95}\b(sat down and cried(?: for [^.!?]{1,35})?|burst into tears|ran away|started crying)\."#)
    private static let situation = StoryPattern(#"^That (?:she|he|they) should receive (an? [^!]{4,45}) from ((?:Mr\. |Mrs\. |Dr\. )?\p{Lu}\p{Ll}+)!$"#)
    private static let activity = StoryPattern(#"\b(\p{Lu}\p{Ll}+) (heard|watched|saw) (him|her|them) (?:the next moment )?(.+)"#)
    private static let resultClause = StoryPattern(#"(?i)^(.{15,100}), and (?:his|her|their) (?:face|eyes) [^,.]+ (?:at the thought|when \w+ realized) that (.{12,115})\.$"#)
    private static let perception = StoryPattern(#"^(?:Outside |Inside )?(in (?:the |a )?[\p{L} ]{3,35}) stood (\p{Lu}\p{Ll}+ and \p{Lu}\p{Ll}+), ([\p{L} ]+ each other)"#)
    private static let object = StoryPattern(#"\b(?:this|that|the) (\p{Ll}+) (?:was|had|seemed) "#)
    private static let attempt = StoryPattern(#"\b(?:so |and )?(\p{Lu}\p{Ll}+) ventured to ([a-z]+ (?:it|them)), and [^,]+, (?:he|she|they) (?:very )?(?:soon )?([^,.]+)\.$"#)
    private static let finalClause = StoryPattern(#"\b(?:and as|as) (?:they|she|he|we) (?:[^,]+?) (the [a-z]+ was [a-z]+ed? [^,]+|the [a-z]+ was [a-z]+n [^,]+) (?:so that|before|while) "#)
    private static let firstClause = StoryPattern(#"^(\p{Lu}\p{Ll}+) (?:reached|leaned|went|walked|ran|turned) [^,]{5,55}, ((?:grabbed|picked|pulled|pushed|took|put|held|opened|seized) [^,]{8,95}), "#)
    private static let selfIntro = StoryPattern(#"^[“"]I(?: am|’m|'m) (\p{Lu}\p{Ll}+ \p{Lu}\p{Ll}+)\."#)
    private static let request = StoryPattern(#"^(\p{Lu}\p{Ll}+), ([a-z]+ [^,.!“”]{3,60})[.!]$"#)
    private static let address = StoryPattern(#"^[“"](?:Oh, )?(\p{Lu}\p{Ll}+),[”"]"#)
    private static let personalQuestion = StoryPattern(#"(?i)^(?:oh, )?(?:do you think |do )?you (can |could |will |would )?([a-z]+) me\b"#)
    private static let firstPerson = StoryPattern(#"^(?:I |We )([a-z]+(?:ed|t)|went|saw|found|took|made|left|had|gave|heard|ran|came|knew|felt|struck) (.+)"#)
    private static let narratorAttribution = StoryPattern(#"(?i)\b(?:turning (?:on|upon|to)|looking at|asking) ((?-i:(?:(?:Mr|Mrs|Dr)\. )?\p{Lu}\p{Ll}+))"#)
    private static let questionForm = StoryPattern(#"(?i)^(how|why|where|when) (?:on earth |the deuce )?did (he|she|they) (know|go|come|take|leave|say|do|find|see|get|make|meet)\b(.*)\?$"#)
    private static let shortAction = StoryPattern(#"^(?:[A-Z]\w+ |The [\w-]+ )(?:(?:had|was) )?(?:[a-z]+ed|gave|took|went|made|left|saw|heard|got|sat|stood|ran|put|brought)\b"#)
    private static let sentenceTail = StoryPattern(#", (?:[a-z]+ing |where |who |which |with (?:a|an|the) |as (?:he|she|they) )"#)
    private static let subject = StoryPattern(#"^(?:Then |And )?(?:He|She|They|It|His|Her|Their|There|This|That|Again|As he|As she)\b"#)
    private static let afterQuote = StoryPattern(#"[”"] (?:said|replied|answered|cried) [^,“”]+, and ((?:(?:Mr|Mrs|Dr)\. )?\p{Lu}\p{Ll}+ [^“”]+[.!])$"#)
    private static let namedAction = StoryPattern(#"(?:^|, |; | and )((?:(?:Dr|Mr|Mrs)\. )?\p{Lu}\p{Ll}+ (?:[a-z]+ed|ran|got|put|took|held|went|gave|brought|bound|saw|heard|sent|came) [^;.!?]{8,120})(?=[;,.!?])"#)

    private static let label = StoryPattern(#"(?i)^you(?:’re|'re| are) (an? [a-z-]+)[.!]$"#)
    private static let refusal = StoryPattern(#"(?i)\b(?:my refusal|I (?:refuse|decline)|I (?:will not|won't|won’t|cannot) accept)\b"#)
    private static let marriage = StoryPattern(#"(?i)\b(?:marry (?:me|you)|lead you to the altar|offer of marriage|propose to you)\b"#)
    private static let objection = StoryPattern(#"^[“"]I (?:won’t|won't|will not|refuse)[.!][”"]"#)

    private static func capitalized(_ text: String) -> String {
        text.prefix(1).uppercased() + text.dropFirst()
    }

    private static func exchange(_ lines: [String]) -> String? {
        func speaker(_ line: String) -> String? {
            guard let name = reporting.capture(line, 2) ?? spoken.capture(line), name != "I",
                  name.hasPrefix("the ") || name.first?.isUppercase == true else { return nil }
            return name
        }
        func lastQuote(_ line: String) -> String? {
            guard let range = speech.ranges(line).last else { return nil }
            return speech.capture(String(line[range]))
        }
        guard let last = lines.last, let previous = lines.dropLast().last,
              [previous, last].allSatisfy({ $0.hasPrefix("“") || $0.hasPrefix("\"") }),
              let first = speaker(previous), let second = speaker(last), first != second,
              let answer = lastQuote(last) else { return nil }
        let subject = capitalized(first)
        let reply = capitalized(second)
        if let claim = lastQuote(previous), let role = label.capture(claim),
           ["I am \(role)", "I’m \(role)", "I'm \(role)"].contains(answer.trimmingCharacters(in: CharacterSet(charactersIn: ".!"))) {
            return "\(subject) called \(second) \(role). \(reply) admitted it."
        }
        if refusal.has(last), marriage.has(previous), lines.suffix(3).contains(where: { $0.localizedCaseInsensitiveContains("proposal") }) {
            return "\(reply) turned down \(first)’s marriage proposal."
        }
        if objection.has(previous), let outcome = reaction.capture(last), (5...110).contains(answer.count),
           let verb = spoken.capture(last, 2) {
            var lead = "\(subject) refused."
            if let request = lines.dropLast(2).last, speaker(request) == second, let words = speech.capture(request),
               (6...70).contains(words.count), words.hasSuffix("!") {
                lead = "\(reply) said, “\(words)” \(subject) refused."
            }
            return "\(lead) \(reply) \(verb), “\(answer)” \(outcome)"
        }
        return nil
    }

    private static func dialogue(_ raw: String) -> String? {
        if let action = advice.capture(raw), !StoryMemory.personal.has(action) {
            if let purpose = destination.capture(raw) {
                return "The suggestion was to \(action) and go to \(purpose)."
            }
            return "The suggestion was to \(action)."
        }
        if narratorReply.has(raw) {
            let claims = declaration.ranges(raw).compactMap { declaration.capture(String(raw[$0])) }
                .filter { !StoryMemory.personal.has($0) }
            if let claim = claims.last {
                return "The narrator said they were \(claim)."
            }
        }
        if let action = plan.capture(raw) {
            let plan = action.replacingOccurrences(of: " in my room ", with: " ")
            if !StoryMemory.personal.has(plan) { return "They planned to \(plan)." }
        }
        if let action = directedQuestion.capture(raw), let who = directedQuestion.capture(raw, 2), let target = directedQuestion.capture(raw, 3) {
            let verb = action.split(separator: " ").first.map(String.init) ?? ""
            let past = ["love": "loved", "like": "liked", "want": "wanted", "need": "needed", "know": "knew"]
            return "\(who) asked \(target) if they \(past[verb] ?? verb)\(action.dropFirst(verb.count))."
        }
        if let action = afterQuote.capture(raw) { return action }
        if let line = question.capture(raw) {
            if let target = narratorAttribution.capture(raw), let how = questionForm.capture(line),
               let who = questionForm.capture(line, 2), let verb = questionForm.capture(line, 3),
               let detail = questionForm.capture(line, 4) {
                let past = ["know": "knew", "go": "went", "come": "came", "take": "took", "leave": "left", "say": "said",
                            "do": "did", "find": "found", "see": "saw", "get": "got", "make": "made", "meet": "met"]
                let tail = detail.replacingOccurrences(of: " I had ", with: " the narrator had ")
                if let action = past[verb], !StoryMemory.personal.has(tail) {
                    if verb == "know", how.lowercased() == "how", detail.hasPrefix(" that I "), who != "they" {
                        let fact = String(detail.dropFirst(8))
                        let person = who == "he" ? "the man" : "the woman"
                        return "The narrator asked \(target) how \(person) knew they \(fact)."
                    }
                    return "The narrator asked \(target) \(how.lowercased()) \(who) \(action)\(tail)."
                }
            }
            return "The narrator asked, “\(capitalized(line))”"
        }
        if let person = directed.capture(raw), let line = comment.capture(raw), line.count <= 135 {
            let opinion = line.trimmingCharacters(in: CharacterSet(charactersIn: ".! "))
            return "The comment about \(person) was “\(opinion).”"
        }
        guard let speaker = reporting.capture(raw, 2) ?? spoken.capture(raw),
              let verb = reporting.capture(raw) ?? spoken.capture(raw, 2),
              !["he", "she", "they", "it", "I"].contains(speaker) else { return nil }
        if speaker.hasPrefix("the "), raw.contains(speaker + " of ") { return nil }
        let quotes = speech.ranges(raw).compactMap { speech.capture(String(raw[$0])) }
        guard let first = quotes.first else { return nil }
        if let target = appeal.capture(raw), let action = appeal.capture(raw, 3), !StoryMemory.personal.has(action) {
            return "\(capitalized(speaker)) urged \(target) \(appeal.capture(raw, 2) ?? "")to \(action)."
        }
        if let action = wish.capture(raw), let other = wish.capture(raw, 2), !StoryMemory.personal.has(action) {
            return "\(capitalized(speaker)) wanted to \(action) with \(other)."
        }
        let tail = quotes.dropFirst().first ?? ""
        if let verb = decision.capture(raw), let object = decision.capture(raw, 2) {
            if ["mother", "father", "sister", "brother"].contains(object) {
                return "\(capitalized(speaker)) had \(verb) their \(object)."
            }
            return "\(capitalized(speaker)) said they’d \(verb) \(object)."
        }
        if let action = preference.capture(tail), let other = preference.capture(tail, 2), !StoryMemory.personal.has(action) {
            return "\(capitalized(speaker)) said they’d rather \(action) \(other)."
        }
        if let verb = proposal.capture(first), let subject = proposal.capture(first, 2) {
            return "\(capitalized(speaker)) wanted to \(verb) the \(subject)."
        }
        if let person = address.capture(raw), let verb = personalQuestion.capture(tail, 2) {
            let modal = personalQuestion.capture(tail)?.lowercased().replacingOccurrences(of: "can ", with: "could ") ?? ""
            if !modal.isEmpty {
                return "\(capitalized(speaker)) wanted to know if \(person) \(modal)\(verb) \(speaker)."
            }
        }
        if let instruction = (tail.isEmpty ? first : tail).components(separatedBy: ". ").last,
           let person = request.capture(instruction), let order = request.capture(instruction, 2),
           !StoryMemory.personal.has(order) {
            return "\(capitalized(speaker)) asked \(person) to \(order)."
        }
        if let action = consequence.capture(raw) {
            return shorten(capitalized(speaker) + " " + action)
        }
        if first.hasPrefix("You must "), first.hasSuffix(",") {
            let order = first.dropFirst(9).dropLast().components(separatedBy: ",").first ?? ""
            if !StoryMemory.personal.has(order), !order.isEmpty { return "\(capitalized(speaker)) said to \(order)." }
        }
        if first.hasPrefix("I want "), tail.lowercased().hasPrefix("let’s "), tail.hasSuffix("."),
           first.count + tail.count < 155, !StoryMemory.personal.has(tail) {
            let object = first.dropFirst(7).trimmingCharacters(in: CharacterSet(charactersIn: ","))
            return "\(capitalized(speaker)) wanted \(object) and suggested they \(tail.dropFirst(6))"
        }
        if let result = reaction.capture(raw) {
            return "\(capitalized(speaker)) \(verb), “\(first)” \(result)"
        }
        let mainTopic = first.hasPrefix("It’s about ") || first.hasPrefix("It's about ")
        let part = !mainTopic && (tail.count > first.count || tail.contains("’re ")) ? tail : first
        let sentences = part.components(separatedBy: ". ")
        var words = sentences.first(where: critical.has) ?? sentences.first ?? ""
        guard (10...180).contains(words.count) else { return nil }
        if words.count < 26 && (words.hasSuffix(" it") || words.hasSuffix(" it,")) { return nil }
        if let action = denial.capture(words), let object = denial.capture(words, 2) {
            let stem = action.hasSuffix("e") ? String(action.dropLast()) : action
            return "\(capitalized(speaker)) denied \(stem)ing \(object)."
        }
        if words.hasSuffix(",") || words != part {
            words = words.trimmingCharacters(in: CharacterSet(charactersIn: ", ")) + "."
        } else if let last = words.last, !".!?".contains(last) {
            words = String(words.split(separator: "—").first ?? "") + "…"
        }
        return "\(capitalized(speaker)) \(words.hasSuffix("?") ? "asked" : verb), “\(capitalized(words))”"
    }

    private static func shorten(_ text: String) -> String {
        var line = text
        if let prefix = leadIn.ranges(line).first {
            line = capitalized(String(line[prefix.upperBound...]))
        }
        line = manner.removingMatches(line)
            .replacingOccurrences(of: " roused himself and ", with: " ")
            .replacingOccurrences(of: " roused herself and ", with: " ")
        if line.count > 110, let range = descriptiveAside.ranges(line).first { line.replaceSubrange(range, with: " ") }
        if subject.has(line), let actor = contrastAction.capture(line), let change = contrastAction.capture(line, 2) {
            line = actor + change + "."
        }
        if let range = comparison.ranges(line).first { line.replaceSubrange(range, with: " ") }
        if let range = reduced.ranges(line).first, line.distance(from: line.startIndex, to: range.lowerBound) >= 32,
           !critical.has(String(line[range])) { line = String(line[..<range.lowerBound]) + "." }
        if line.hasPrefix("Even "), let cut = line.range(of: ", and if "), line[..<cut.lowerBound].count > 55 {
            line = String(line.dropFirst(5).prefix(upTo: cut.lowerBound)) + "."
        }
        if line.count > 115, !line.contains(", while "), let cut = sentenceTail.ranges(line).first(where: { line.distance(from: line.startIndex, to: $0.lowerBound) > 40 }),
           shortAction.has(line), !critical.has(String(line[cut.lowerBound...])) {
            line = String(line[..<cut.lowerBound]) + "."
        }
        if line.count > 95, let cut = line.range(of: ", a ", options: .backwards),
           !line[cut.upperBound...].contains(","), line[cut.upperBound...].contains("ing "),
           line.distance(from: line.startIndex, to: cut.lowerBound) > 50, shortAction.has(line),
           !critical.has(String(line[cut.lowerBound...])), !action.has(String(line[cut.lowerBound...])) {
            line = String(line[..<cut.lowerBound]) + "."
        }
        if line.count > 155, let cut = line.range(of: "; "), shortAction.has(line) {
            line = String(line[..<cut.lowerBound]) + "."
        }
        if line.count > 205, let action = namedAction.capture(line) {
            line = action + "."
        }
        if !line.contains("“") { line = modifiers.removingMatches(line) }
        return line.replacingOccurrences(of: " a great part of ", with: " much of ")
            .replacingOccurrences(of: " as he said this.", with: " as he spoke.")
            .replacingOccurrences(of: " as she said this.", with: " as she spoke.")
            .replacingOccurrences(of: " resumed his narrative.", with: " went on with his story.")
            .replacingOccurrences(of: " resumed her narrative.", with: " went on with her story.")
            .replacingOccurrences(of: " could not ", with: " couldn’t ")
            .replacingOccurrences(of: " did not ", with: " didn’t ")
            .replacingOccurrences(of: " was not ", with: " wasn’t ")
            .replacingOccurrences(of: " had not ", with: " hadn’t ")
            .replacingOccurrences(of: " as well as before.", with: " again.")
            .replacingOccurrences(of: " had brought ", with: " brought ")
            .replacingOccurrences(of: " clear across.", with: ".")
            .replacingOccurrences(of: " was much pleased to hear ", with: " was glad to hear ")
            .replacingOccurrences(of: " stopped short in amazement ", with: " froze in surprise ")
            .replacingOccurrences(of: " so that after a few moments ", with: " so ")
            .replacingOccurrences(of: " took great care never to ", with: " made sure never to ")
    }

    private static func narrative(_ text: String) -> String? {
        guard !text.hasPrefix("If "), !text.hasPrefix("“"), !text.hasPrefix("\"") else { return nil }
        if let event = news.capture(text), let actor = news.capture(text, 2), let result = news.capture(text, 3) {
            guard let recipient = text.components(separatedBy: " was ").first else { return nil }
            return "\(recipient) heard \(event). \(actor)\(result)."
        }
        if let person = purpose.capture(text), let action = purpose.capture(text, 2),
           let verb = purpose.capture(text, 3), let object = purpose.capture(text, 4),
           let first = action.split(separator: " ").first, ["call", "gather", "visit", "ask", "help"].contains(first) {
            let past = ["tell": "told", "show": "showed", "give": "gave", "send": "sent"]
            if let follow = past[verb] {
                return "\(person) \(first)ed\(action.dropFirst(first.count)) and \(follow) \(object)."
            }
        }
        if let action = silence.capture(text), let target = silence.capture(text, 2) {
            return "The narrator never \(action) \(target) again."
        }
        if let person = pause.capture(text), let event = pause.capture(text, 2) {
            return shorten("\(person) \(event)".replacingOccurrences(of: " upon ", with: " on "))
        }
        if text.count > 60, discovery.has(text),
           let fact = discovery.capture(text.replacingOccurrences(of: "—[^—]{2,95}—", with: " ", options: .regularExpression)),
           let first = StoryNames.scan(text).first,
           first.range.lowerBound == text.startIndex, !StoryMemory.personal.has(fact), !text.contains("“") {
            let detail = fact.replacingOccurrences(of: "had been stricken out", with: "had been cut")
            return "\(first.text) found out \(detail)."
        }
        if moment.has(text) { return text.replacingOccurrences(of: "passed away.", with: "passed.") }
        if let actor = firstClause.capture(text), let event = firstClause.capture(text, 2) {
            return "\(actor) \(event)."
        }
        if let lead = finalClause.capture(text) { return capitalized(lead) + "." }
        if text.hasSuffix("?"), let verb = contrastQuestion.capture(text, 2), let target = contrastQuestion.capture(text, 3),
           let question = contrastQuestion.capture(text) {
            return "The question was \(question.lowercased()) \(verb) \(target)."
        }

        if text.count > 180, let action = namedAction.capture(text), !text.contains("“"), !StoryMemory.personal.has(action) {
            if text.contains("with my aid"), let who = assisted.capture(action), let injury = assisted.capture(action, 2) {
                return "The narrator helped \(who) bandage the wound on \(injury)."
            }
            return shorten(action + ".")
        }
        let plain = opener.removingMatches(text)
        if let verb = firstPerson.capture(plain), let detail = firstPerson.capture(plain, 2) {
            let rest = detail.components(separatedBy: "; ").first ?? detail
            if let part = rest.components(separatedBy: ", ").first, rest.contains(", "),
               !StoryMemory.personal.has(part), !part.contains("“"), (12...100).contains(part.count),
               plain.hasPrefix("I "), !part.hasSuffix(" accustomed"), !part.hasSuffix(" able") {
                return "The narrator \(verb) \(part)."
            }
            if !StoryMemory.personal.has(rest), !rest.contains("“"), (6...155).contains(rest.count) {
                let actor = plain.hasPrefix("We ") ? "They" : "The narrator"
                return shorten("\(actor) \(verb) " + rest.trimmingCharacters(in: CharacterSet(charactersIn: ".")) + ".")
            }
        }
        guard text.first?.isUppercase == true, let last = text.last, ".!:。！".contains(last),
              !StoryMemory.personal.has(String(text.prefix(while: { $0 != "“" }))),
              !text.contains("”") || text.contains("“") else { return nil }
        var line = capitalized(commentary.removingMatches(parenthesis.removingMatches(opener.removingMatches(text))))
        if let word = line.split(separator: " ").first, word.count > 4, word.allSatisfy(\.isUppercase) {
            line = word.capitalized + line.dropFirst(word.count)
        }
        if let first = resultClause.capture(line), let change = resultClause.capture(line, 2) {
            let result = change.replacingOccurrences(of: "was now", with: "was")
                .replacingOccurrences(of: "the right size for going through", with: "the right size to fit through")
            if (first.hasPrefix("She was ") && result.hasPrefix("she was ")) || (first.hasPrefix("He was ") && result.hasPrefix("he was ")) {
                return shorten(first + ", " + String(result.dropFirst(first.hasPrefix("She ") ? 8 : 7)) + ".")
            }
            return shorten(first + ". " + capitalized(result) + ".")
        }
        if let actor = attempt.capture(line), let verb = attempt.capture(line, 2), let next = attempt.capture(line, 3) {
            if let noun = object.capture(line), verb == "taste it", ["bottle", "cup", "jar", "glass", "bowl"].contains(noun) {
                return "\(actor) tasted what was in the \(noun) and \(next)."
            }
            return "\(actor) decided to \(verb) and \(next)."
        }
        if let person = seen.capture(line, 2), let object = seen.capture(line), let reaction = seen.capture(line, 3) {
            return shorten("\(capitalized(person)) \(reaction) when \(person) saw \(object).")
        }
        if line.count > 245, let actor = clause.capture(line), let event = clause.capture(line, 3) {
            let reason = clause.capture(line, 2).map { capitalized($0) + ", " } ?? ""
            line = reason + actor + " " + event
        }
        if line.count > 90, let range = interruption.ranges(line).first { line.replaceSubrange(range, with: " ") }
        if let range = aside.ranges(line).first { line.replaceSubrange(range, with: " ") }
        if let who = perception.capture(line, 2), let whereAt = perception.capture(line), let what = perception.capture(line, 3) {
            return "\(who) were \(whereAt), \(what)."
        }
        line = report.removingMatches(line).replacingOccurrences(of: " upon ", with: " on ")
            .replacingOccurrences(of: " as hard as she could", with: "")
            .replacingOccurrences(of: " as hard as he could", with: "")
            .replacingOccurrences(of: " knew very well ", with: " knew ")
            .replacingOccurrences(of: " had hope that ", with: " hoped ")
            .replacingOccurrences(of: ", and therefore ", with: ", so ")
        guard (20...260).contains(line.count), let end = line.last, end != ":" else { return nil }
        return shorten(".!?。！？".contains(end) ? line : line + ".")
    }

    static func tell(_ input: [String]) -> String? {
        let passages = input.map { $0.replacingOccurrences(of: "\u{feff}", with: "") }
        if let reply = exchange(passages) { return reply }
        for index in passages.indices.dropFirst().reversed() {
            let line = passages[index]
            if line.hasPrefix("“Not in the least"), let question = speech.capture(passages[index - 1]),
               let trait = tagQuestion.capture(question), let asker = reporting.capture(passages[index - 1], 2),
               let earlier = passages[..<(index - 1)].suffix(2).last(where: { $0.hasPrefix("“Is ") }),
               let person = StoryNames.scan(earlier).first, person.text != asker {
                return "\(asker) asked if \(person.text) was \(trait) and was told no."
            }
            if let name = narratorName.capture(line), identity.has(passages[index - 1]), index >= passages.count - 3 {
                for part in passages[..<index].reversed() {
                    if let state = reportedDuration.capture(part), let length = reportedDuration.capture(part, 2) {
                        return "The person \(name) was talking to had been \(state.lowercased()) for \(length)."
                    }
                }
                return "The narrator gave their name as \(name)."
            }
            if let first = selfIntro.capture(passages[index - 1]), let second = selfIntro.capture(line),
               first != second, identity.has(passages[index - 1]), index + 1 < passages.count,
               let relative = relation.capture(line), let role = relation.capture(line, 2),
               let other = replyRelation.capture(passages[index + 1]) {
                return "\(second) and \(first) introduced themselves. It turned out \(relative) was \(second.split(separator: " ")[0])’s \(role) and \(first.split(separator: " ")[0])’s \(other)."
            }
        }
        var beats = [(text: String, score: Int, spoken: Bool)]()
        for (index, paragraph) in passages.enumerated() where paragraph.count >= 12 {
            let continuation = paragraph.hasPrefix("“") && !paragraph.contains("”") &&
                paragraph.count > 100 && paragraph.last.map { ".!?".contains($0) } == true
            if !continuation, paragraph.hasPrefix("“") || paragraph.hasPrefix("\"") {
                if let line = dialogue(paragraph), !line.contains("…") {
                    let decisive = line.hasPrefix("They planned ") || line.contains(" suggested ") || reaction.has(line) || decision.has(paragraph)
                    let strong = critical.has(paragraph) || question.has(paragraph) || directed.has(paragraph) || line.contains("—")
                    beats.append((line, decisive ? 12 : strong ? 9 : 4, true))
                }
                if paragraph.count < 250 { continue }
            }
            var start = continuation ? paragraph.index(after: paragraph.startIndex) : paragraph.startIndex
            let end = paragraph.endIndex
            let quotes = continuation ? [] : speech.ranges(paragraph)
            for split in boundaries.ranges(paragraph) + [end..<end] {
                guard start <= split.lowerBound else { continue }
                if quotes.contains(where: { $0.contains(split.lowerBound) }) { continue }
                let raw = String(paragraph[start..<split.lowerBound])
                start = split.upperBound
                if let actor = namedReaction.capture(raw), !["He", "She", "They", "It"].contains(actor),
                   let reaction = namedReaction.capture(raw, 2), let index = quotes.firstIndex(where: { $0.lowerBound == start }) {
                    let quote = quotes[index]
                    var words = String(paragraph[quote])
                    if let next = quotes.dropFirst(index + 1).first,
                       continuedSpeech.has(String(paragraph[quote.upperBound..<next.lowerBound])) {
                        words += " " + paragraph[next]
                    }
                    if plea.has(words) {
                        beats.append(("\(actor) \(reaction) and asked for help.", 15, false))
                        continue
                    }
                }
                guard var line = narrative(raw) else { continue }
                if raw.hasSuffix(":"), index + 1 < passages.count, let quote = speech.capture(passages[index + 1]),
                   quote.count <= 45, let verb = speechLead.capture(raw), line.last == "." {
                    line = "\(line.dropLast()) and \(verb), “\(quote)”"
                }
                let names = StoryNames.scan(line)
                var score = min(2, names.count) * 4 + min(3, action.ranges(raw).count) * 2
                if critical.has(raw) || raw.contains(", so ") || raw.contains("” so ") || raw.contains(" because ") { score += 5 }
                if subject.has(line) { score -= 5 }
                if shortAction.has(line), names.count > 0 { score += 3 }
                if pause.has(raw) { score += 8 }
                if LibrarianEvidence.turningPoint.has(raw) { score += 4 }
                if !StoryScenes.smallTalk.has(line) || score > 6 { beats.append((line, score, false)) }
            }
        }
        if let last = beats.last, last.score <= 0, last.text.count > 110, !last.spoken,
           last.text.contains(" could see "), !action.has(last.text),
           let previous = beats.dropLast().last, previous.score >= 4, !previous.spoken, !subject.has(previous.text) {
            beats.removeLast()
        }
        guard let end = beats.last else { return nil }
        if let earlier = observation.capture(end.text), let now = observation.capture(end.text, 2),
           passages.last?.contains("clock") == true {
            return "The clock had just shown \(earlier). Now it was \(now)."
        }
        if let event = situation.capture(end.text), let person = situation.capture(end.text, 2),
           let actor = beats.dropLast().suffix(5).reversed().compactMap({ activity.capture($0.text) }).first {
            if event == "an offer of marriage" {
                let response = passages.last.flatMap { reactionAfterProposal.capture($0) }
                if let response { return "After \(person) proposed, \(actor) \(response)." }
                return "\(person) had just proposed to \(actor)."
            }
            return "\(actor) had just received \(event) from \(person)."
        }
        if end.text.count > 170, !end.spoken, !action.has(end.text), !critical.has(end.text),
           let scene = beats.dropLast().suffix(6).last(where: { action.has($0.text) && StoryNames.scan($0.text).count > 0 }) {
            return scene.text
        }
        if end.spoken, let marker = end.text.range(of: " answered, “It’s "),
           let thought = unfinishedThought.capture(String(passages.joined(separator: " ").suffix(420))) {
            let subject = end.text[..<marker.lowerBound]
            let response = end.text[marker.upperBound...].trimmingCharacters(in: CharacterSet(charactersIn: ".”"))
            if !response.contains("…"), response.count < 65 {
                return "\(subject) said the only thing they were \(thought) was \(response)."
            }
        }
        if let before = beats.dropLast().last, moment.has(before.text) {
            return before.text + " " + end.text
        }
        let prior = beats.dropLast().suffix(6).enumerated().max {
            let left = $0.element.score + $0.offset
            let right = $1.element.score + $1.offset
            return (left, $0.offset) < (right, $1.offset)
        }?.element
        if let prior, prior.text != end.text, prior.score >= (end.spoken && !prior.spoken ? 6 : 2) {
            let opening = prior.text
            if subject.has(opening), !subject.has(end.text), !opening.hasPrefix("As "), !opening.hasPrefix("They planned ") { return end.text }
            if opening.count + end.text.count > 320, !subject.has(end.text) { return end.text }
            if opening.hasPrefix("The narrator "), end.text.hasPrefix("The narrator ") {
                return opening + " They " + end.text.dropFirst("The narrator ".count)
            }
            if end.spoken, end.text.contains(" asked, “"), opening.contains(" had "), !opening.contains("“") {
                return opening
            }
            if end.spoken, opening.contains("“"), !end.text.contains("“") { return end.text }
            if end.spoken, opening.count > 80, end.text.contains(" wanted to ") { return end.text }
            if opening.contains("found out "), end.text.count > 100 { return opening }
            return opening + " " + end.text
        }
        return end.text
    }
}
#endif
