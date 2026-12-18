import Foundation

nonisolated struct BookAnalysis: Codable, Sendable, Equatable {
    static let currentSchemaVersion = 2

    let schemaVersion: Int
    let languageCode: String?
    /// False when NLTagger has no lemma model for the language; lemmas are then lowercased forms.
    let lemmatized: Bool
    let analyzedAt: Date
    let totals: BookAnalysisTotals
    let chapters: [BookAnalysisChapter]
    let sentenceLengths: BookAnalysisSentenceLengthHistogram
    /// Sorted by count descending, then lemma ascending.
    let lemmas: [BookAnalysisLemma]
    let mattr: BookAnalysisMATTR
    let rareShare: Double?
    let unknownShare: Double?
    let dialogueShare: Double
    let guides: [ChapterReadingGuide]

    var difficultyScore: Double {
        ChapterReadingGuide.score(mean: sentenceLengths.meanWords, rarity: rareShare, diversity: mattr.value)
    }
}

nonisolated struct BookAnalysisTotals: Codable, Sendable, Equatable {
    let wordCount: Int
    let sentenceCount: Int
    let chapterCount: Int
    let uniqueFormCount: Int
    let uniqueLemmaCount: Int
}

nonisolated struct BookAnalysisChapter: Codable, Sendable, Equatable, Identifiable {
    let index: Int
    let title: String
    let href: String
    let wordCount: Int
    let sentenceCount: Int

    var id: Int { index }
}

nonisolated struct BookAnalysisSentenceLengthHistogram: Codable, Sendable, Equatable {
    nonisolated struct Bucket: Codable, Sendable, Equatable {
        let minWords: Int
        let maxWords: Int?
        let count: Int
    }

    static let bucketWidth = 5
    static let boundedBucketCount = 20

    let buckets: [Bucket]
    let meanWords: Double
    let medianWords: Int
    let maxWords: Int

    init(lengthCounts: [Int: Int]) {
        var counts = Array(repeating: 0, count: Self.boundedBucketCount + 1)
        var total = 0
        var words = 0
        for (length, count) in lengthCounts where length > 0 {
            counts[min((length - 1) / Self.bucketWidth, Self.boundedBucketCount)] += count
            total += count
            words += length * count
        }
        buckets = counts.enumerated().map { index, count in
            Bucket(
                minWords: index * Self.bucketWidth + 1,
                maxWords: index < Self.boundedBucketCount ? (index + 1) * Self.bucketWidth : nil,
                count: count
            )
        }
        meanWords = total > 0 ? Double(words) / Double(total) : 0
        maxWords = lengthCounts.filter { $0.value > 0 }.keys.max() ?? 0

        var median = 0
        var seen = 0
        for length in lengthCounts.keys.sorted() where length > 0 {
            seen += lengthCounts[length] ?? 0
            if seen * 2 >= total {
                median = length
                break
            }
        }
        medianWords = median
    }
}

nonisolated struct BookAnalysisLemma: Codable, Sendable, Equatable {
    nonisolated struct Form: Codable, Sendable, Equatable {
        let form: String
        let count: Int
    }

    let lemma: String
    let count: Int
    let forms: [Form]
}

nonisolated struct BookAnalysisMATTR: Codable, Sendable, Equatable {
    static let standardWindowSize = 500
    static let maxSampleCount = 200

    let windowSize: Int
    /// Nil when the book has fewer words than one window.
    let value: Double?
    let samples: [Double]
}

nonisolated struct BookAnalysisLimits: Sendable {
    static let standard = BookAnalysisLimits()

    var maxArchiveBytes: Int64 = 2 * 1024 * 1024 * 1024
    var maxEntryCount = 50_000
    var maxPackageDocumentBytes: UInt64 = 8 * 1024 * 1024
    var maxContentDocumentBytes: UInt64 = 32 * 1024 * 1024
    var maxTotalContentBytes: UInt64 = 512 * 1024 * 1024
    var maxCompressionRatio: UInt64 = 1_000
}

nonisolated enum BookAnalysisError: LocalizedError, Sendable, Equatable {
    case fileTooLarge
    case tooManyEntries
    case missingPackageDocument
    case missingSpine
    case encrypted
    case resourceTooLarge(path: String)
    case noText

    var errorDescription: String? {
        switch self {
        case .fileTooLarge:
            return "This ebook is too large to analyze."
        case .tooManyEntries:
            return "This ebook contains too many files to analyze."
        case .missingPackageDocument:
            return "This ebook is missing its package document."
        case .missingSpine:
            return "This ebook has no readable sections."
        case .encrypted:
            return "This ebook is DRM-protected and cannot be analyzed."
        case .resourceTooLarge:
            return "This ebook contains a section that is too large to analyze."
        case .noText:
            return "Enve could not find readable text in this ebook."
        }
    }
}
