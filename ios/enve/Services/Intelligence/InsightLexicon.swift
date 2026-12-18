import Foundation

nonisolated struct InsightLexicon: Sendable {
    private let table: Data
    private let common: Set<String>
    var supported: Bool { !table.isEmpty }

    @concurrent static func load(languageCode: String?) async -> InsightLexicon {
        InsightLexicon(languageCode: languageCode)
    }

    init(languageCode: String?) {
        let language = String((languageCode ?? "").prefix(2)).lowercased()
        let list: String = switch language {
        case "en": "a an the this that these those and or but as to for of in on from by with into about at up out over down after before if than so when then while here there where who whom whose what why how which it its he him his she her hers i my me mine you your yours we us our they them their all any each other some every no not nor only too more most very just now also once can could should would may might must will shall do does did done have has had be is are was were been being get go say said like one two i'm it's he's she's don't didn't can't"
        case "sv": "i och att det som en den av är för med till var på inte om ett han men har de jag henne hon du sin sitt vi ni dem sig så från eller hade ha vara blev blir här nu där när då efter ut in över bara vad alla hans ett också skulle kan kunde ska än upp vid mig min mot mycket hur detta"
        case "fi": "ja on ei että se hän oli mutta niin myös kun kuin tai vain ovat oli sitä olla joka minä sen tämän sekä yksi ne nyt hänellä me jos siitä jo sitten mitä tässä tämä nämä voi voi hänen minun sinä meidän hänet koko vielä siis eikä kuin ollut sitä sen siitä jossa oli vaan sitten kaikki"
        case "fr": "le la les un une de des du et à a en au aux pour par ce cette ces il elle je tu nous vous ils elles son sa ses leur être est était sont pas ne que qui dans sur avec ou mais y se me te plus tout comme si faire avait avoir on lui mon ma mes sans bien même très aussi dont où encore"
        case "de": "der die das dem den des ein eine einer einen einem und oder aber mit in zu für von auf es ist war sind sein sie er ich wir du ihr im am an auch sich nicht so als wie noch nach aus um bei nur schon man haben hat hatte da wenn werden wird kann dann mich mir dass bis vor durch"
        case "es": "el la las los un una unos unas de del a al y o por para en con sin sobre que como si no más pero su sus mi mis tu tus se me te él ella yo nos es fue era son ha había lo le les este esta eso ese ser estar hacer tener ya cuando donde todo muy también entre porque"
        default: ""
        }
        common = Set(list.split(separator: " ").map(String.init))
        if !list.isEmpty, let url = Bundle.main.url(forResource: "ReadingFrequency-\(language)", withExtension: "bin"),
           let data = try? Data(contentsOf: url, options: .alwaysMapped), data.count.isMultiple(of: 8) {
            table = data
        } else { table = Data() }
    }

    func isCommon(_ word: String) -> Bool {
        common.contains(word.lowercased())
    }

    func zipf(_ word: String) -> Double? {
        guard supported else { return nil }
        // The low ten bits store hundredths of a Zipf unit. The generator checks for key collisions.
        var hash: UInt64 = 14695981039346656037
        for byte in word.lowercased().utf8 { hash = (hash ^ UInt64(byte)) &* 1099511628211 }
        let key = hash & ~UInt64(1023)
        return table.withUnsafeBytes { bytes in
            var lower = 0, upper = bytes.count / 8
            while lower < upper {
                let middle = (lower + upper) / 2
                let row = UInt64(littleEndian: bytes.loadUnaligned(fromByteOffset: middle * 8, as: UInt64.self))
                let candidate = row & ~UInt64(1023)
                if candidate == key { return Double(row & 1023) / 100 }
                if candidate < key { lower = middle + 1 } else { upper = middle }
            }
            return nil
        }
    }
}

nonisolated struct ChapterReadingGuide: Codable, Equatable, Sendable {
    let difficulty: Double
    let terms: [String]

    static func score(mean: Double, rarity: Double?, diversity: Double?) -> Double {
        let length = min(1, max(0, (mean - 7) / 29))
        var weighted = length * 0.5
        var weight = 0.5
        if let rarity {
            weighted += min(1, rarity / 0.4) * 0.3
            weight += 0.3
        }
        if let diversity {
            weighted += min(1, max(0, (diversity - 0.25) / 0.5)) * 0.2
            weight += 0.2
        }
        return min(100, 100 * weighted / weight)
    }

    static func minutes(words: Int, pace: Int, difficulty: Double) -> Double {
        Double(words) / Double(max(1, pace)) * (0.8 + difficulty / 250)
    }
}
