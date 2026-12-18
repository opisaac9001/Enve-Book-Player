import Foundation

// The wire locator includes only chapter, position, and quote fields.
nonisolated enum EnveLibraryLocator {
    static let maximumHrefLength = 2048
    static let maximumFieldLength = 512
    static let maximumHighlightLength = 2048
    static let maximumFragmentCount = 8
    private static let allowedTypes: Set<String> = ["application/xhtml+xml", "text/html"]

    nonisolated static func serverObject(fromAppLocator locator: String?) -> [String: Any]? {
        guard let locator,
            let json = (try? JSONSerialization.jsonObject(with: Data(locator.utf8))) as? [String: Any],
            let href = serverHref(json["href"] as? String)
        else { return nil }

        var locations: [String: Any] = [:]
        let source = json["locations"] as? [String: Any] ?? [:]
        if let progression = fraction(source["progression"]) { locations["progression"] = progression }
        if let total = fraction(source["totalProgression"]) { locations["totalProgression"] = total }
        if let position = positivePosition(source["position"]) { locations["position"] = position }
        if let selector = field(source["cssSelector"], limit: maximumFieldLength) {
            locations["cssSelector"] = selector
        }
        let fragments = ((source["fragments"] as? [Any]) ?? []).compactMap(elementID).prefix(maximumFragmentCount)
        if !fragments.isEmpty { locations["fragments"] = Array(fragments) }

        var text: [String: Any] = [:]
        if let sourceText = json["text"] as? [String: Any] {
            if let highlight = field(sourceText["highlight"], limit: maximumHighlightLength) { text["highlight"] = highlight }
            if let before = field(sourceText["before"], limit: maximumFieldLength) { text["before"] = before }
            if let after = field(sourceText["after"], limit: maximumFieldLength) { text["after"] = after }
        }

        guard !locations.isEmpty || !text.isEmpty else { return nil }
        var object: [String: Any] = ["href": href, "type": serverType(json["type"])]
        object["locations"] = locations
        if !text.isEmpty { object["text"] = text }
        return object
    }

    nonisolated static func appLocator(
        fromServerObject object: [String: Any], fallbackTotalProgression: Double?
    ) -> String? {
        guard let href = object["href"] as? String, !EpubLocationBridge.normalizedHref(href).isEmpty
        else { return nil }
        let source = object["locations"] as? [String: Any] ?? [:]
        var locations: [String: Any] = [
            EpubLocationBridge.sourceEngineLocationKey: ReaderEngineKind.readium.rawValue
        ]
        if let progression = fraction(source["progression"]) { locations["progression"] = progression }
        let fallback = fallbackTotalProgression.flatMap { $0.isFinite && (0...1).contains($0) ? $0 : nil }
        if let total = fraction(source["totalProgression"]) ?? fallback { locations["totalProgression"] = total }
        if let position = positivePosition(source["position"]) { locations["position"] = position }
        if let selector = source["cssSelector"] as? String, !selector.isEmpty { locations["cssSelector"] = selector }
        let fragments = ((source["fragments"] as? [Any]) ?? []).compactMap(elementID)
        if !fragments.isEmpty { locations["fragments"] = fragments }

        var locator: [String: Any] = ["href": href, "type": serverType(object["type"]), "locations": locations]
        var text: [String: Any] = [:]
        if let sourceText = object["text"] as? [String: Any] {
            if let highlight = sourceText["highlight"] as? String, !highlight.isEmpty { text["highlight"] = highlight }
            if let before = sourceText["before"] as? String, !before.isEmpty { text["before"] = before }
            if let after = sourceText["after"] as? String, !after.isEmpty { text["after"] = after }
        }
        if !text.isEmpty { locator["text"] = text }
        guard let data = try? JSONSerialization.data(withJSONObject: locator) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private nonisolated static func serverHref(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var href = EpubLocationBridge.normalizedHref(raw)
        while href.hasPrefix("/") { href.removeFirst() }
        guard !href.isEmpty, href.utf8.count <= maximumHrefLength else { return nil }
        return href
    }

    private nonisolated static func serverType(_ raw: Any?) -> String {
        guard let type = raw as? String, allowedTypes.contains(type) else { return "application/xhtml+xml" }
        return type
    }

    private nonisolated static func field(_ raw: Any?, limit: Int) -> String? {
        guard let value = raw as? String, !value.isEmpty, value.utf8.count <= limit else { return nil }
        return value
    }

    private nonisolated static func elementID(_ raw: Any?) -> String? {
        guard let value = raw as? String, EpubLocationBridge.isHTMLIDFragment(value) else { return nil }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let id = trimmed.hasPrefix("#") ? String(trimmed.dropFirst()) : trimmed
        guard !id.isEmpty, id.utf8.count <= maximumFieldLength else { return nil }
        return id
    }

    private nonisolated static func fraction(_ raw: Any?) -> Double? {
        guard let number = raw as? NSNumber else { return nil }
        let value = number.doubleValue
        guard value.isFinite, (0...1).contains(value) else { return nil }
        return value
    }

    private nonisolated static func positivePosition(_ raw: Any?) -> Int? {
        guard let number = raw as? NSNumber else { return nil }
        let value = number.doubleValue
        guard value.isFinite, value >= 1, value == value.rounded() else { return nil }
        return number.intValue
    }
}
