#if os(iOS)
import Foundation

nonisolated struct WebStoryRateLimit: LocalizedError {
    let retryAfter: String?
    var errorDescription: String? { "This site is limiting requests. Wait a little and try again." }
}

@MainActor
final class WebImportRun {
    @TaskLocal static var current: WebImportRun?

    let pages: WebStoryPageCache?
    private let report: (String?) -> Void
    private var remaining = 300

    init(pages: WebStoryPageCache? = nil, report: @escaping (String?) -> Void = { _ in }) {
        self.pages = pages
        self.report = report
    }

    static func canResume(after error: Error) -> Bool {
        if error is CancellationError || error is WebStoryRateLimit || error is URLError { return true }
        if case WebStoryImportError.loadFailed = error { return true }
        return false
    }

    func retrySeconds(url: URL, header: String?, attempt: Int, now: Date = Date()) -> Int? {
        let ao3 = url.host?.lowercased() == "archiveofourown.org"
        let fallback: Int
        if ao3 {
            guard url.query == "view_full_work=true", attempt == 0 else { return nil }
            fallback = 60
        } else {
            let delays = [15, 30, 60]
            guard delays.indices.contains(attempt) else { return nil }
            fallback = delays[attempt]
        }
        var seconds = fallback
        if let value = header?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty {
            if value.utf8.allSatisfy({ (48...57).contains($0) }) {
                guard let parsed = Int(value) else { return nil }
                seconds = parsed
            } else {
                let formatter = DateFormatter()
                formatter.locale = Locale(identifier: "en_US_POSIX")
                formatter.timeZone = TimeZone(secondsFromGMT: 0)
                formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
                if let date = formatter.date(from: value) {
                    seconds = Int(ceil(date.timeIntervalSince(now)))
                }
            }
        }
        seconds = max(seconds, ao3 ? 60 : 2)
        guard seconds <= remaining else { return nil }
        remaining -= seconds
        return seconds
    }

    func pause(_ seconds: Int) async throws {
        report("The site asked Enve to wait. Retrying in \(seconds) seconds.")
        defer { report(nil) }
        try await Task.sleep(for: .seconds(seconds))
    }
}
#endif
