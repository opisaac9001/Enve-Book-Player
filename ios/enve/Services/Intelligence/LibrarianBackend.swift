import Foundation

#if os(iOS)
import FoundationModels
#endif

protocol LibrarianBackend {
    var id: String { get }
    var displayName: String { get }
    var contextBudgetCharacters: Int { get }
    var keepsDataOnDevice: Bool { get }
    var summaryBudgetCharacters: Int { get }
    func summarize(instructions: String, prompt: String) async throws -> String
    func availabilityMessage() -> String?
    func answer(instructions: String, prompt: String, history: [LibrarianMessage]) async throws -> String
    func answerReading(instructions: String, prompt: String) async throws -> String
    func recap(instructions: String, prompt: String) async throws -> String
}

extension LibrarianBackend {
    var summaryBudgetCharacters: Int { contextBudgetCharacters }

    func summarize(instructions: String, prompt: String) async throws -> String {
        try await recap(instructions: instructions, prompt: prompt)
    }

    func recap(instructions: String, prompt: String) async throws -> String {
        try await answer(instructions: instructions, prompt: prompt, history: [])
    }

    func answerReading(instructions: String, prompt: String) async throws -> String {
        try await answer(instructions: instructions, prompt: prompt, history: [])
    }
}

#if os(iOS)
@available(iOS 26.0, *)
@Generable
nonisolated private struct CitedLibrarianReply: Encodable {
    @Guide(description: "A concise answer in one or two sentences using only facts stated in the numbered excerpts. Leave empty if not established.")
    var answer: String
    @Guide(description: "The distinct numbers of the excerpts that support the answer. Empty if the answer is empty.")
    var sources: [Int]
}
#endif

final class FoundationModelsLibrarianBackend: LibrarianBackend {
    static let shared = FoundationModelsLibrarianBackend()
    private init() {}

    let id = "apple"
    let displayName = "Apple Intelligence"

    let contextBudgetCharacters = 7_000
    let summaryBudgetCharacters = 11_200
    let keepsDataOnDevice = true

    func availabilityMessage() -> String? {
        #if os(iOS)
        guard #available(iOS 26.0, *) else {
            return "Apple Intelligence requires iOS 26 or later. Choose an AI server in Settings to use the Librarian on this device."
        }
        switch SystemLanguageModel.default.availability {
        case .available:
            return nil
        case .unavailable(.deviceNotEligible):
            return
                "Apple Intelligence requires newer iPhone hardware. Choose an AI server in Settings to use the Librarian on this device."
        case .unavailable(.appleIntelligenceNotEnabled):
            return "Turn on Apple Intelligence in Settings to use Enve Librarian."
        case .unavailable(.modelNotReady):
            return "Apple Intelligence is still preparing its on-device model."
        @unknown default:
            return "Apple Intelligence is not available right now."
        }
        #else
        return "Enve Librarian requires iOS."
        #endif
    }

    func answer(instructions: String, prompt: String, history: [LibrarianMessage]) async throws -> String {
        try await generate(instructions: instructions, prompt: prompt, history: history, style: .chat)
    }

    func answerReading(instructions: String, prompt: String) async throws -> String {
        try await generate(instructions: instructions, prompt: prompt, history: [], style: .cited)
    }

    func recap(instructions: String, prompt: String) async throws -> String {
        try await generate(instructions: instructions, prompt: prompt, history: [], style: .recap)
    }

    func summarize(instructions: String, prompt: String) async throws -> String {
        try await generate(instructions: instructions, prompt: prompt, history: [], style: .summary)
    }

    nonisolated private enum Style: Sendable { case chat, cited, recap, summary }

    private func generate(instructions: String, prompt: String, history: [LibrarianMessage], style: Style) async throws -> String {
        #if os(iOS)
        guard #available(iOS 26.0, *) else { throw EnveLibrarianError.backendUnavailable("Apple Intelligence requires iOS 26 or later.") }
        if let message = availabilityMessage() { throw EnveLibrarianError.backendUnavailable(message) }

        let fullPrompt = [historyBlock(history), prompt]
            .filter { !$0.isEmpty }
            .joined(separator: "\n\n")
        do {
            let content = try await Task.withTimeout(seconds: 45) {
                let model = style == .summary ? SystemLanguageModel(guardrails: .permissiveContentTransformations) : .default
                let session = LanguageModelSession(model: model, instructions: instructions)
                #if compiler(>=6.4)
                let greedy = GenerationOptions(samplingMode: .greedy)
                #else
                let greedy = GenerationOptions(sampling: .greedy)
                #endif
                if style == .cited {
                    let reply = try await session.respond(
                        to: fullPrompt,
                        generating: CitedLibrarianReply.self,
                        options: greedy
                    )
                    return String(decoding: try JSONEncoder().encode(reply.content), as: UTF8.self)
                }
                let options = style == .chat ? GenerationOptions() : greedy
                let response = try await session.respond(to: fullPrompt, options: options)
                return response.content
            }
            return content.trimmingCharacters(in: .whitespacesAndNewlines)
        } catch let error as URLError where error.code == .timedOut {
            throw EnveLibrarianError.responseTimedOut
        } catch {
            #if compiler(>=6.4)
            if #available(iOS 27.0, *), let failure = error as? LanguageModelError {
                switch failure {
                case .contextSizeExceeded: throw EnveLibrarianError.contextTooLarge
                case .guardrailViolation, .refusal: throw EnveLibrarianError.generationDeclined
                case .timeout: throw EnveLibrarianError.responseTimedOut
                default: throw failure
                }
            }
            #endif
            guard let failure = error as? LanguageModelSession.GenerationError else { throw error }
            switch failure {
            case .exceededContextWindowSize: throw EnveLibrarianError.contextTooLarge
            case .guardrailViolation, .refusal: throw EnveLibrarianError.generationDeclined
            default: throw failure
            }
        }
        #else
        throw EnveLibrarianError.backendUnavailable("Enve Librarian requires iOS.")
        #endif
    }

    private func historyBlock(_ history: [LibrarianMessage]) -> String {
        let turns = history.suffix(6)
        guard !turns.isEmpty else { return "" }
        let lines = turns.map { "\($0.role == .user ? "User" : "Enve"): \($0.text)" }
        return "Conversation so far:\n" + lines.joined(separator: "\n")
    }
}

final class OpenAICompatibleLibrarianBackend: LibrarianBackend {
    static let shared = OpenAICompatibleLibrarianBackend()
    private init() {}

    let id = "server"
    let displayName = "AI Server"
    let contextBudgetCharacters = 24_000
    let keepsDataOnDevice = false

    private var settings: BookIntelligenceSettingsStore { .shared }

    func availabilityMessage() -> String? {
        settings.librarianServerConfigured
            ? nil
            : "Add a server URL and model in Settings › Playback › Librarian."
    }

    func answer(instructions: String, prompt: String, history: [LibrarianMessage]) async throws -> String {
        guard let baseURL = settings.librarianServerBaseURL, settings.librarianServerConfigured else {
            throw EnveLibrarianError.backendUnavailable("Add a server URL and model in Settings › Playback › Librarian.")
        }
        var messages: [WireMessage] = [WireMessage(role: "system", content: instructions)]
        messages += history.suffix(8).map {
            WireMessage(role: $0.role == .user ? "user" : "assistant", content: $0.text)
        }
        messages.append(WireMessage(role: "user", content: prompt))

        var request = URLRequest(url: baseURL.appendingPathComponent("chat/completions"))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        authorize(&request)
        request.httpBody = try JSONEncoder().encode(
            WireRequest(
                model: settings.librarianServerModel.trimmingCharacters(in: .whitespacesAndNewlines),
                messages: messages,
                stream: true
            )
        )

        let (bytes, response) = try await Self.makeSession().bytes(for: request)
        guard let http = response as? HTTPURLResponse, 200..<300 ~= http.statusCode else {
            throw EnveLibrarianError.backendUnavailable(
                "The AI server returned HTTP \((response as? HTTPURLResponse)?.statusCode ?? -1)."
            )
        }

        let streaming = http.value(forHTTPHeaderField: "Content-Type")?.lowercased().contains("text/event-stream") == true
        var answer = ""
        var jsonResponse = ""
        for try await line in bytes.lines {
            if !streaming, !line.hasPrefix("data:") {
                jsonResponse += line
                continue
            }
            let payload =
                line.hasPrefix("data:")
                ? line.dropFirst(5).trimmingCharacters(in: .whitespaces)
                : line.trimmingCharacters(in: .whitespaces)
            if payload.isEmpty { continue }
            if payload == "[DONE]" { break }
            guard let data = payload.data(using: .utf8),
                let chunk = try? JSONDecoder().decode(StreamChunk.self, from: data),
                let content = chunk.choices.first?.delta.content
            else { continue }
            answer += content
        }
        if answer.isEmpty, let data = jsonResponse.data(using: .utf8),
            let completion = try? JSONDecoder().decode(CompletionResponse.self, from: data)
        {
            answer = completion.choices.first?.message.content ?? ""
        }
        let cleaned = Self.strippingThinkBlocks(answer).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else {
            throw EnveLibrarianError.backendUnavailable("The AI server did not return an answer.")
        }
        return cleaned
    }

    func availableModels() async throws -> [String] {
        guard let baseURL = settings.librarianServerBaseURL else {
            throw EnveLibrarianError.backendUnavailable("Enter a server URL first.")
        }
        var request = URLRequest(url: baseURL.appendingPathComponent("models"))
        authorize(&request)
        let (data, response) = try await Self.makeSession().data(for: request)
        guard let http = response as? HTTPURLResponse, 200..<300 ~= http.statusCode else {
            throw EnveLibrarianError.backendUnavailable(
                "The AI server returned HTTP \((response as? HTTPURLResponse)?.statusCode ?? -1)."
            )
        }
        return try JSONDecoder().decode(ModelsResponse.self, from: data).data.map(\.id)
    }

    private func authorize(_ request: inout URLRequest) {
        if let key = settings.librarianServerAPIKey, !key.isEmpty {
            request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        }
    }

    private static func makeSession() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 300
        cfg.timeoutIntervalForResource = 600
        cfg.waitsForConnectivity = true
        return URLSession(configuration: cfg, delegate: NoRedirects(), delegateQueue: nil)
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate, Sendable {
        nonisolated func urlSession(
            _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
        ) {
            completionHandler(nil)
        }
    }

    private static func strippingThinkBlocks(_ text: String) -> String {
        text
            .replacingOccurrences(of: "(?is)<think\\b[^>]*>.*?</think>", with: " ", options: .regularExpression)
            .replacingOccurrences(of: "(?is)<think\\b[^>]*>.*$", with: " ", options: .regularExpression)
            .replacingOccurrences(of: "(?is)</?think\\b[^>]*>", with: " ", options: .regularExpression)
    }

    private struct WireMessage: Encodable {
        let role: String
        let content: String
    }

    private struct WireRequest: Encodable {
        let model: String
        let messages: [WireMessage]
        let stream: Bool
    }

    private struct ModelsResponse: Decodable {
        struct Entry: Decodable { let id: String }
        let data: [Entry]
    }

    private struct CompletionResponse: Decodable {
        struct Choice: Decodable {
            struct Message: Decodable { let content: String? }
            let message: Message
        }
        let choices: [Choice]
    }

    private struct StreamChunk: Decodable {
        struct Choice: Decodable {
            struct Delta: Decodable { let content: String? }
            let delta: Delta
        }
        let choices: [Choice]
    }
}

func normalizedLibrarianServerURL(_ raw: String) -> URL? {
    let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !value.isEmpty else { return nil }
    let explicitScheme = value.contains("://")

    guard var parts = URLComponents(string: explicitScheme ? value : "https://" + value),
        let scheme = parts.scheme?.lowercased(), scheme == "http" || scheme == "https",
        let host = parts.host?.lowercased(), !host.isEmpty,
        parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil
    else { return nil }

    parts.scheme = !explicitScheme && NetworkHostUtils.isLocalNetworkHost(host) ? "http" : scheme
    parts.host = host
    while parts.path.hasSuffix("/") { parts.path.removeLast() }
    if parts.path.hasSuffix("/chat/completions") { parts.path.removeLast("/chat/completions".count) }
    if parts.path.isEmpty { parts.path = "/v1" }
    return parts.url
}
