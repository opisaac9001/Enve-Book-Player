import Foundation
import Testing
@testable import enve

struct StoryMemoryTests {
    @Test func historyChangesTheAmountOfBackground() {
        let now = Date.now
        #expect(ReturnWindow(lastVisit: nil) == .normal)
        #expect(ReturnWindow(lastVisit: now.addingTimeInterval(-90), now: now) == .brief)
        #expect(ReturnWindow(lastVisit: now.addingTimeInterval(-270_000), now: now) == .extended)
        #expect(ReturnWindow(lastVisit: now.addingTimeInterval(90), now: now) == .normal)
        #expect(LibrarianEvidence.intent("What happened last session?") == .recap)
        #expect(LibrarianEvidence.intent("What happened to Mara?") == .question)
    }

    @Test func memoryKeepsOnlySourcesThatPrecedeTheScene() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("memory.json")
        let memory = StoryMemory()
        let first = ["Mara wanted to rescue her brother from the prison before sunrise."]
        let old = ["Ivo waved and said good morning."]
        let scene = ["Mara unlocked the prison gate and set him free.", "Ivo could speak again."]
        let future = ["Ivo betrayed Mara at the station."]
        _ = try await memory.recap([first, old, scene, future], file: file, window: .extended)
        let recap = try await StoryMemory().recap([first, old, scene], file: file, window: .extended)
        #expect(FileManager.default.fileExists(atPath: file.path))
        #expect(recap.background.map(\.text) == first)
        #expect(recap.scene.last?.text == scene.last)
        #expect(!recap.prompt.contains("betrayed"))
        #expect(recap.supported("Mara unlocked the prison gate and set her free. Ivo could speak again.") == nil)
        #expect(recap.supported("Mara unlocked the prison gate and could speak again.") == nil)
        #expect(recap.supported(scene.joined(separator: " ")) != nil)
        let brief = try await memory.recap([first, old, scene], file: file, window: .brief)
        #expect(brief.background.isEmpty)
        let newEdition = try await memory.recap([["Another chapter."], old, scene], file: file, window: .extended)
        #expect(!newEdition.prompt.contains("brother"))
    }

    @Test func keepsTheReactionToAnOrderAndRejectsAnEarlyStop() {
        let line = "“Open the gates!” the Captain shouted from the tower. Nobody moved."
        let plan = StoryRecap(scene: [.init(source: 0, text: line)], background: [], window: .normal)
        #expect(plan.localAnswer().contains("Open the gates!"))
        #expect(plan.localAnswer().hasSuffix("Nobody moved."))
        #expect(plan.supported("The Captain shouted from the tower.") == nil)
    }

    @Test func keepsTheDirectionOfAContrast() {
        let line = "Mara expected a boat without a captain, but a captain without a boat surprised her."
        let plan = StoryRecap(scene: [.init(source: 0, text: line)], background: [], window: .normal)
        #expect(plan.supported("Mara saw a boat without a captain.") == nil)
        #expect(plan.supported("Mara was surprised by a captain without a boat.") != nil)
    }

    @Test @MainActor func sessionAndListeningStopExcludeOtherSegments() async throws {
        let book = Book(id: UUID().uuidString, title: "Storm warning")
        let store = BookTranscriptStore.shared
        defer { store.clear(bookStableId: book.stableId) }
        let lines = ["Mara waited outside.", "Ivo opened the gate.", "The storm destroyed the pier."]
        let segments = lines.enumerated().map { i, line in
            TranscriptSegment(id: "\(i)", bookStableId: book.stableId, chapterId: nil, trackIndex: 0,
                              startTime: Double(i * 5), endTime: Double(i * 5 + 5), text: line, confidence: nil, isFinal: true)
        }
        try store.saveTranscript(bookStableId: book.stableId, localeIdentifier: "en-US", duration: 15,
                                 fingerprint: .init(version: 1, localeIdentifier: "en-US", duration: 15, files: []), segments: segments)
        let groups = try await BookContextRetriever.shared.recapGroups(
            for: book, scope: .lastTenMinutes, position: 12, preferred: 0...15, session: 5...15
        )
        #expect(groups == [[lines[1]]])
    }

    @Test func onlyJoinsAnAccusationWithAnExplicitAdmission() {
        let claim = "“You’re a spy!” said Mara."
        #expect(LocalRecap.tell([claim, "“I am a spy!” said Ivo."])?.contains("Ivo admitted it") == true)
        #expect(LocalRecap.tell([claim, "“I am no spy!” said Ivo."])?.contains("admitted") != true)
    }

    @Test func tiesARefusalToAnExplicitProposal() {
        let reply = "“I refuse,” answered Mara."
        let offer = "“My proposal is simple. Will you marry me?” asked Ivo."
        #expect(LocalRecap.tell([offer, reply])?.contains("marriage proposal") == true)
        #expect(LocalRecap.tell(["“Accept my proposal,” said Ivo.", reply])?.contains("marriage") != true)
    }

    @Test func acceptsChangesInTenseWithoutChangingThePerson() {
        let text = "Mara went to the prison to tell them that they were free."
        let plan = StoryRecap(scene: [.init(source: 0, text: text)], background: [], window: .normal)
        #expect(plan.supported("Mara went to the prison and told them they were free.") != nil)
        #expect(plan.supported("Mara went to the prison and told him they were free.") == nil)
    }

    @Test func keepsTheLastVisibleThoughtWithoutFinishingTheSentence() {
        let passage = "“Oh, Anna,” said Tess, speaking almost in a whisper, “do you think you can like me enough to be my"
        let plan = StoryRecap(scene: [.init(source: 0, text: passage)], background: [], window: .normal)
        #expect(plan.supported("Tess asked Anna if she could like her enough to be her friend.") == nil)
        #expect(plan.localAnswer().contains("Anna"))
        #expect(!plan.localAnswer().contains("friend"))
        #expect(!plan.localAnswer().contains("…"))
    }

    @Test func keepsTheOrderOfEventsAndTheListener() {
        let text = "Mara opened the gate. Ivo was playing chess inside. “Do you love to ride?” asked Tess of Mara."
        let plan = StoryRecap(scene: [.init(source: 0, text: text)], background: [], window: .normal)
        #expect(plan.supported("Mara opened the gate while playing chess inside.") == nil)
        #expect(plan.supported("Tess asked Ivo if he loved to ride.") == nil)
        #expect(plan.supported("Tess asked Mara if she loved to ride.") != nil)
    }

    @Test func keepsTheSpeakerAndTheConsequenceTogether() {
        let lines = ["Lee reached for the letter, picked it up, held it up and shouted:", "“It’s gone!”",
                     "Ada locked the door and called the police."]
        let result = LocalRecap.tell(lines)
        #expect(result?.contains("Lee") == true)
        #expect(result?.contains("Ada locked the door") == true)
    }

    @Test func distinguishesTheNarratorFromThePersonAnswering() {
        let lines = ["“Stranded two months ago,” she said.", "“What’s your name?” she asked.", "“Alex,” I told her."]
        let recap = LocalRecap.tell(lines)
        #expect(recap?.contains("Alex") == true)
        #expect(recap?.contains("stranded for two months") == true)
        #expect(recap?.contains("Alex had been stranded") != true)
    }

    @Test func catchesUpOnAnIntroductionWithoutGuessingFamilyTies() {
        let meeting = ["“I am Vera Hart. Who are you?”", "“I am Ava Finch. Mr. Hart is my uncle.”"]
        let answer = LocalRecap.tell(meeting + ["“He is my father,” said the girl."])
        #expect(answer?.contains("Ava’s uncle and Vera’s father") == true)
        #expect(LocalRecap.tell(meeting)?.contains("father") != true)
    }

    @Test func doesNotInventAReactionOrDiscardAClockChange() {
        let scene = "Ari went to the platform. The clock read nearly half-past six."
        let plan = StoryRecap(scene: [.init(source: 0, text: scene)], background: [], window: .normal)
        #expect(plan.supported("Ari laughed on the platform. The clock read nearly half-past six.") == nil)
        #expect(plan.supported("Ari went to the platform.") == nil)
        #expect(plan.supported(scene) == scene)
    }

    @Test func dialogueCommandsStayInsideTheQuote() {
        let lines = [
            "Nina sped up and turned onto the bridge.",
            "The crew climbed aboard. “Stop!” they shouted, “hold her there! Tie her to the rail! Get the captain!”"
        ]
        let result = LocalRecap.tell(lines)
        #expect(result?.contains("crew climbed aboard") == true)
        #expect(result?.contains("Tie her") == false)
        #expect(result?.contains("Get the captain") == false)
    }

    @Test func keepsARequestWithItsSpeakerAcrossAnAttribution() {
        let joined = "Alex hesitated. “One more thing,” they said. “Can you help me?”"
        let separate = "Alex hesitated. “One more thing,” said Pat. “Can you help me?”"
        #expect(LocalRecap.tell([joined]) == "Alex hesitated and asked for help.")
        #expect(LocalRecap.tell([separate])?.contains("Alex hesitated and asked for help") != true)
    }

    @MainActor private final class RecapBackend: LibrarianBackend {
        let id = "local-test"
        let displayName = "Test"
        let contextBudgetCharacters = 7000
        let keepsDataOnDevice: Bool
        var responses: [Result<String, Error>]
        var prompts = [String]()

        init(_ responses: [Result<String, Error>], local: Bool = true) {
            self.responses = responses
            keepsDataOnDevice = local
        }

        func availabilityMessage() -> String? { nil }

        func answer(instructions: String, prompt: String, history: [LibrarianMessage]) async throws -> String {
            prompts.append(prompt)
            guard !responses.isEmpty else {
                Issue.record("Unexpected extra request")
                throw CancellationError()
            }
            return try responses.removeFirst().get()
        }
    }

    @Test @MainActor func shortChapterGoesToTheModelIntact() async throws {
        let text = ["Mara lost the gate key.", "The storm cut off the road.", "Otto unlocked the gate and called for help."]
        let digest = try await StoryDigest.prepare([text], scope: .previousChapter, budget: 7000, question: "Catch me up.")
        let service = EnveLibrarianService.shared
        let reply = "Mara lost the key, but Otto unlocked the gate and called for help."
        let backend = RecapBackend([.success(reply)])
        let result = try await service.summarize(digest, backend: backend)
        #expect(result == reply)
        #expect(backend.prompts.count == 1)
        #expect(backend.prompts.first?.contains(text.joined(separator: "\n")) == true)
        await #expect(throws: CancellationError.self) {
            _ = try await service.summarize(digest, backend: RecapBackend([.failure(CancellationError())]))
        }
    }

    @Test @MainActor func longRecapUsesAllSectionsAndReusesOnlyMatchingNotes() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("story-memory-v1.json")
        let start = "Mara lost the gate key during the storm."
        let end = "Otto unlocked the gate and called for help."
        let reply = "Mara lost the key during the storm, but Otto unlocked the gate and called for help."
        let filler = String(repeating: "The rain continued. ", count: 200)
        let chapters = [[start, filler], [filler, end]]
        let digest = try await StoryDigest.prepare(chapters, scope: .bookSoFar, budget: 7000, question: "Catch me up.")
        let backend = RecapBackend([.success(start), .success(end), .success(reply), .success(reply)])
        let service = EnveLibrarianService.shared
        let first = try await service.summarize(digest, backend: backend, file: file)
        #expect(first == reply)
        #expect(backend.prompts.count == 3)
        #expect(backend.prompts.last?.contains(start + "\n" + end) == true)
        let second = try await service.summarize(digest, backend: backend, file: file)
        #expect(second == reply)
        #expect(backend.prompts.count == 4)
        let change = "Otto took the bridge home before the storm."
        let earlier = try await StoryDigest.prepare([chapters[0], [filler, change]], scope: .bookSoFar, budget: 7000, question: "Catch me up.")
        let other = RecapBackend([.success(change), .success(start + " " + change)])
        _ = try await service.summarize(earlier, backend: other, file: file)
        #expect(other.prompts.count == 2)
        #expect(other.prompts.allSatisfy { !$0.contains(end) })
    }

    @Test @MainActor func bookRecapRetainsTheSetupAndLastEvent() async throws {
        let plot = [
            "Mara was a pilot who needed to reach the island.",
            "Mara took the supplies to the airport.",
            "A storm grounded all the flights.",
            "Otto offered Mara his boat instead.",
            "Mara reached the island before dawn.",
            "Otto helped Mara deliver the supplies to the clinic."
        ]
        let chapters = plot.enumerated().map { i, line in
            i == 5 ? [line] : [line, String(repeating: "Rain fell on the roof. ", count: 70)]
        }
        let digest = try await StoryDigest.prepare(chapters, scope: .bookSoFar, budget: 7000, question: "Catch me up.")
        let opening = "Mara was a pilot, but a storm grounded all the flights. Otto offered his boat instead."
        let ending = "Mara reached the island before dawn and Otto helped her deliver the supplies."
        let backend = RecapBackend((Array(plot.prefix(5)) + [opening, ending]).map { .success($0) })
        let result = try await EnveLibrarianService.shared.summarize(digest, backend: backend)
        #expect(result == opening + "\n\n" + ending)
        #expect(backend.prompts.last?.contains(plot[5]) == true)
        #expect(backend.prompts[5].contains(plot[0]))
    }

    @Test @MainActor func retellsFirstPersonScenesWithoutBecomingTheNarrator() async throws {
        let line = "I watched Mara hand the letter to Otto."
        let digest = try await StoryDigest.prepare([[line]], scope: .previousChapter, budget: 7000, question: "Recap")
        let reply = "Mara handed the letter to Otto."
        let backend = RecapBackend([.success(line), .success(reply)])
        let result = try await EnveLibrarianService.shared.summarize(digest, backend: backend)
        #expect(result == reply)
        #expect(backend.prompts.count == 2)
        #expect(try StoryDigest.checked("Mara handed the letter to Mara.", against: line) == nil)
    }

    @Test @MainActor func declinedGenerationNeverReturnsSourceSentencesAsARecap() async throws {
        let chapter = "Mara was a pilot who needed to reach the island."
        let digest = try await StoryDigest.prepare([[chapter]], scope: .previousChapter, budget: 7000, question: "Catch me up.")
        let answer = try await digest.compose(cache: nil, progress: { _ in }) { _, _ in
            throw EnveLibrarianError.generationDeclined
        }
        #expect(answer == nil)
    }

    @Test @MainActor func onDeviceRetryOnlyFollowsAnUnsupportedAnswer() async throws {
        let service = EnveLibrarianService.shared
        let text = "Rae locked the door and called the police."
        let plan = StoryRecap(scene: [.init(source: 0, text: text)], background: [], window: .normal)
        let invalid = "Felix walked to the harbour."
        let backend = RecapBackend([.success(invalid), .success(text)])
        let reply = try await service.recap(plan, backend: backend)
        #expect(reply == text)
        #expect(backend.prompts.count == 2)
        #expect(backend.prompts.first != backend.prompts.last)
        let remote = RecapBackend([.success(invalid)], local: false)
        _ = try await service.recap(plan, backend: remote)
        #expect(remote.prompts.count == 1)
        let refusal = RecapBackend([.failure(EnveLibrarianError.generationDeclined)])
        let local = try await service.recap(plan, backend: refusal)
        #expect(local == plan.localAnswer())
        #expect(refusal.prompts.count == 1)
    }

    @Test @MainActor func modelErrorsUseLocalTextButCancellationAndServerFailuresPropagate() async throws {
        let service = EnveLibrarianService.shared
        let scene = "Mara watched the rain and closed the gate."
        let plan = StoryRecap(scene: [.init(source: 0, text: scene)], background: [], window: .normal)
        let failure = NSError(domain: "TestModel", code: -1)
        let backend = RecapBackend([.success("A boot went missing."), .failure(failure)])
        let result = try await service.recap(plan, backend: backend)
        #expect(result == plan.localAnswer())
        #expect(backend.prompts.count == 2)
        let remote = RecapBackend([.failure(failure)], local: false)
        do {
            _ = try await service.recap(plan, backend: remote)
            Issue.record("Lost the server error")
        } catch { #expect((error as NSError) == failure) }
        do {
            _ = try await service.recap(plan, backend: RecapBackend([.failure(CancellationError())]))
            Issue.record("Suppressed cancellation")
        } catch is CancellationError {}
    }
}
