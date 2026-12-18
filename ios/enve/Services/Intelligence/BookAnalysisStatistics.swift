import Foundation
import NaturalLanguage

nonisolated struct BookAnalysisMovingTTR {
    private static let windowsPerSample = 50

    let windowSize: Int
    private var ring: [Int]
    private var head = 0
    private var filled = 0
    private var counts: [Int: Int] = [:]
    private var windowCount = 0
    private var total = 0.0
    private var sampleSum = 0.0
    private var sampleWindows = 0
    private var samples: [Double] = []

    init(windowSize: Int = BookAnalysisMATTR.standardWindowSize) {
        self.windowSize = windowSize
        ring = Array(repeating: 0, count: windowSize)
    }

    mutating func append(_ typeID: Int) {
        if filled == windowSize {
            let evicted = ring[head]
            if counts[evicted] == 1 {
                counts[evicted] = nil
            } else {
                counts[evicted, default: 0] -= 1
            }
        } else {
            filled += 1
        }
        ring[head] = typeID
        head = (head + 1) % windowSize
        counts[typeID, default: 0] += 1

        guard filled == windowSize else { return }
        let ratio = Double(counts.count) / Double(windowSize)
        total += ratio
        windowCount += 1
        sampleSum += ratio
        sampleWindows += 1
        if sampleWindows == Self.windowsPerSample {
            samples.append(sampleSum / Double(sampleWindows))
            sampleSum = 0
            sampleWindows = 0
        }
    }

    func result() -> BookAnalysisMATTR {
        var points = samples
        if sampleWindows > 0 { points.append(sampleSum / Double(sampleWindows)) }
        let limit = BookAnalysisMATTR.maxSampleCount
        if points.count > limit {
            points = (0..<limit).map { bucket in
                let group = points[(bucket * points.count / limit)..<((bucket + 1) * points.count / limit)]
                return group.reduce(0, +) / Double(group.count)
            }
        }
        return BookAnalysisMATTR(
            windowSize: windowSize,
            value: windowCount > 0 ? total / Double(windowCount) : nil,
            samples: points
        )
    }
}

nonisolated struct BookAnalysisStatistics {
    private static let detectionSampleLength = 4_000
    private static let detectionConfidence = 0.6

    private nonisolated enum Pending {
        case chapter(title: String?, href: String)
        case block(BookAnalysisDocumentText.Block)
    }

    private nonisolated struct ChapterTally {
        let title: String?
        let href: String
        var wordCount = 0
        var sentenceCount = 0
        var occurrences: [Int: Int] = [:]
    }

    private let languageHint: String?
    private let metadataLanguage: String?
    private var pending: [Pending] = []
    private var pendingLength = 0
    private var resolved = false

    private var language: NLLanguage?
    private var locale = Locale.current
    private var tagger = NLTagger(tagSchemes: [.lemma])
    private var sentenceTokenizer = NLTokenizer(unit: .sentence)
    private var usesLemmaModel = false
    private var sawLemma = false

    private var chapters: [ChapterTally] = []
    private var dialogueWords = 0
    private var lowercaseForms = Set<Int>()
    private static let quoted = try! NSRegularExpression(pattern: #"[“«「『„][^”»」』“]+[”»」』“]|"[^"]+"|‘[^’]+’"#)
    private var wordCount = 0
    private var sentenceLengthCounts: [Int: Int] = [:]
    private var forms = Set<String>()
    private var lemmaIDs: [String: Int] = [:]
    private var lemmaNames: [String] = []
    private var lemmaCounts: [Int] = []
    private var lemmaForms: [[String: Int]] = []
    private var movingTTR = BookAnalysisMovingTTR()

    init(languageHint: String?, metadataLanguage: String?) {
        self.languageHint = languageHint.flatMap(Self.naturalLanguage)?.rawValue
        self.metadataLanguage = metadataLanguage.flatMap(Self.naturalLanguage)?.rawValue
    }

    var hasChapter: Bool {
        !chapters.isEmpty || pending.contains { if case .chapter = $0 { true } else { false } }
    }

    mutating func beginChapter(title: String?, href: String) {
        guard resolved else {
            pending.append(.chapter(title: title, href: href))
            return
        }
        chapters.append(ChapterTally(title: title, href: href))
    }

    mutating func consume(_ block: BookAnalysisDocumentText.Block) {
        guard resolved else {
            pending.append(.block(block))
            pendingLength += block.text.count
            if languageHint != nil || pendingLength >= Self.detectionSampleLength { resolvePending() }
            return
        }
        process(block)
    }

    mutating func finish(analyzedAt: Date) -> BookAnalysis {
        if !resolved { resolvePending() }

        let keptChapters = chapters.filter { $0.wordCount > 0 }
        let chapterResults = keptChapters.enumerated().map { index, chapter in
            BookAnalysisChapter(
                index: index,
                title: chapter.title ?? "Section \(index + 1)",
                href: chapter.href,
                wordCount: chapter.wordCount,
                sentenceCount: chapter.sentenceCount
            )
        }

        let lemmas = lemmaNames.indices
            .map { id in
                BookAnalysisLemma(
                    lemma: lemmaNames[id],
                    count: lemmaCounts[id],
                    forms: lemmaForms[id]
                        .map { BookAnalysisLemma.Form(form: $0.key, count: $0.value) }
                        .sorted { $0.count != $1.count ? $0.count > $1.count : $0.form < $1.form }
                )
            }
            .sorted { $0.count != $1.count ? $0.count > $1.count : $0.lemma < $1.lemma }

        let lexicon = InsightLexicon(languageCode: language?.rawValue)
        var eligible = 0, rare = 0, unknown = 0
        var scores: [Int: Double] = [:]
        var omitted = Set<Int>()
        for id in lemmaNames.indices {
            let term = lemmaNames[id]
            if lexicon.isCommon(term) { omitted.insert(id); continue }
            eligible += lemmaCounts[id]
            if let frequency = lexicon.zipf(term) {
                scores[id] = frequency
                if frequency <= 4 { rare += lemmaCounts[id] }
            } else { unknown += lemmaCounts[id] }
        }
        let guides = keptChapters.map { chapter in
            var content = 0, uncommon = 0
            var candidates: [Int] = []
            for (id, uses) in chapter.occurrences where !omitted.contains(id) {
                content += uses
                if (scores[id] ?? 0) <= 4 { uncommon += uses }
                guard lowercaseForms.contains(id), lemmaNames[id].count >= 4,
                      lemmaNames[id].allSatisfy({ $0.isLetter }),
                      !lexicon.supported || (scores[id].map { $0 <= 4 } ?? false)
                else { continue }
                candidates.append(id)
            }
            candidates.sort {
                let a = scores[$0] ?? Double(lemmaCounts[$0])
                let b = scores[$1] ?? Double(lemmaCounts[$1])
                return a == b ? lemmaNames[$0] < lemmaNames[$1] : a < b
            }
            let rarity = lexicon.supported && content > 0 ? Double(uncommon) / Double(content) : nil
            let mean = chapter.sentenceCount > 0 ? Double(chapter.wordCount) / Double(chapter.sentenceCount) : 0
            return ChapterReadingGuide(difficulty: ChapterReadingGuide.score(mean: mean, rarity: rarity, diversity: nil),
                                       terms: candidates.prefix(24).map { lemmaNames[$0] })
        }
        return BookAnalysis(
            schemaVersion: BookAnalysis.currentSchemaVersion,
            languageCode: language?.rawValue,
            lemmatized: usesLemmaModel && sawLemma,
            analyzedAt: analyzedAt,
            totals: BookAnalysisTotals(
                wordCount: wordCount,
                sentenceCount: sentenceLengthCounts.values.reduce(0, +),
                chapterCount: chapterResults.count,
                uniqueFormCount: forms.count,
                uniqueLemmaCount: lemmaNames.count
            ),
            chapters: chapterResults,
            sentenceLengths: BookAnalysisSentenceLengthHistogram(lengthCounts: sentenceLengthCounts),
            lemmas: lemmas,
            mattr: movingTTR.result(),
            rareShare: lexicon.supported && eligible > 0 ? Double(rare + unknown) / Double(eligible) : nil,
            unknownShare: lexicon.supported && eligible > 0 ? Double(unknown) / Double(eligible) : nil,
            dialogueShare: Double(dialogueWords) / Double(max(1, wordCount)),
            guides: guides
        )
    }

    private mutating func resolvePending() {
        resolved = true
        let chosen = languageHint ?? detectLanguage() ?? metadataLanguage
        if let chosen {
            language = NLLanguage(rawValue: chosen)
            locale = Locale(identifier: chosen)
        }
        usesLemmaModel = language.map { NLTagger.availableTagSchemes(for: .word, language: $0).contains(.lemma) } ?? true
        tagger = NLTagger(tagSchemes: usesLemmaModel ? [.lemma] : [.tokenType])
        sentenceTokenizer = NLTokenizer(unit: .sentence)
        if let language { sentenceTokenizer.setLanguage(language) }

        let buffered = pending
        pending = []
        pendingLength = 0
        for item in buffered {
            switch item {
            case .chapter(let title, let href):
                chapters.append(ChapterTally(title: title, href: href))
            case .block(let block):
                process(block)
            }
        }
    }

    private func detectLanguage() -> String? {
        let recognizer = NLLanguageRecognizer()
        for case .block(let block) in pending where !block.isHeading {
            recognizer.processString(block.text + "\n")
        }
        guard let best = recognizer.languageHypotheses(withMaximum: 1).first,
            best.value >= Self.detectionConfidence || metadataLanguage == nil
        else { return nil }
        return best.key == .undetermined ? nil : best.key.rawValue
    }

    private mutating func process(_ block: BookAnalysisDocumentText.Block) {
        let text = block.text
        let whole = text.startIndex..<text.endIndex

        if chapters.isEmpty { chapters.append(ChapterTally(title: nil, href: "")) }
        let quotes = Self.quoted.matches(in: text, range: NSRange(whole, in: text)).compactMap { Range($0.range, in: text) }
        var quote = 0
        var sentenceEnds: [String.Index] = []
        if !block.isHeading {
            sentenceTokenizer.string = text
            sentenceTokenizer.enumerateTokens(in: whole) { range, _ in
                sentenceEnds.append(range.upperBound)
                return true
            }
        }
        var sentenceWords = Array(repeating: 0, count: sentenceEnds.count)
        var sentenceIndex = 0
        var blockWords = 0

        let tagger = tagger
        tagger.string = text
        if let language { tagger.setLanguage(language, range: whole) }
        let scheme: NLTagScheme = usesLemmaModel ? .lemma : .tokenType
        tagger.enumerateTags(
            in: whole,
            unit: .word,
            scheme: scheme,
            options: [.omitWhitespace, .omitPunctuation, .omitOther, .joinContractions]
        ) { tag, range in
            let surface = text[range]
            guard surface.unicodeScalars.contains(where: \.properties.isAlphabetic) else { return true }

            let form = normalizedForm(surface)
            var lemma = form
            if usesLemmaModel, let value = tag?.rawValue {
                let normalizedLemma = normalizedForm(value[...])
                if !normalizedLemma.isEmpty {
                    lemma = normalizedLemma
                    sawLemma = true
                }
            }
            while quote < quotes.count && range.lowerBound >= quotes[quote].upperBound { quote += 1 }
            if quote < quotes.count, quotes[quote].contains(range.lowerBound) { dialogueWords += 1 }
            record(form: form, lemma: lemma, lowercase: surface.first?.isLowercase == true)
            blockWords += 1

            if !sentenceEnds.isEmpty {
                while sentenceIndex < sentenceEnds.count - 1, range.lowerBound >= sentenceEnds[sentenceIndex] {
                    sentenceIndex += 1
                }
                sentenceWords[sentenceIndex] += 1
            }
            return true
        }

        var blockSentences = 0
        for words in sentenceWords where words > 0 {
            sentenceLengthCounts[words, default: 0] += 1
            blockSentences += 1
        }

        chapters[chapters.count - 1].wordCount += blockWords
        chapters[chapters.count - 1].sentenceCount += blockSentences
    }

    private mutating func record(form: String, lemma: String, lowercase: Bool) {
        wordCount += 1
        forms.insert(form)
        let id: Int
        if let existing = lemmaIDs[lemma] {
            id = existing
        } else {
            id = lemmaNames.count
            lemmaIDs[lemma] = id
            lemmaNames.append(lemma)
            lemmaCounts.append(0)
            lemmaForms.append([:])
        }
        if lowercase { lowercaseForms.insert(id) }
        chapters[chapters.count - 1].occurrences[id, default: 0] += 1
        lemmaCounts[id] += 1
        lemmaForms[id][form, default: 0] += 1
        movingTTR.append(id)
    }

    private func normalizedForm(_ value: Substring) -> String {
        value
            .replacingOccurrences(of: "\u{2019}", with: "'")
            .replacingOccurrences(of: "\u{02BC}", with: "'")
            .lowercased(with: locale)
    }

    static func naturalLanguage(_ identifier: String) -> NLLanguage? {
        let trimmed = identifier.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "_", with: "-")
        let parsed = Locale.Language(identifier: trimmed)
        guard let code = parsed.languageCode?.identifier.lowercased(), !["und", "mul", "zxx", "mis"].contains(code) else {
            return nil
        }
        guard code == "zh" else { return NLLanguage(rawValue: code) }
        let traditional =
            parsed.script?.identifier == "Hant"
            || ["TW", "HK", "MO"].contains(parsed.region?.identifier.uppercased() ?? "")
        return traditional ? .traditionalChinese : .simplifiedChinese
    }
}
