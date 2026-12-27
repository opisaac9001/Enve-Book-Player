import Foundation
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer
import ReadiumZIPFoundation
import Testing

@testable import enve

@MainActor
struct LibrarianReadingTests {
    @Test func findsAnAttributedWishFromThePersonNamedInTheQuestion() async throws {
        let question = StoryQuestion("What does the Ranger want from Mira?")
        let request = "“Do you think Mira could give me a compass?” asked the Forest Ranger."
        let otherSpeaker = "“Could Mira give me a lantern?” asked the guide."
        let otherRecipient = "“Could Niko give me a coat?” asked the Forest Ranger."
        let hits = try await question.scenes(
            [otherSpeaker, otherRecipient, request], sections: ["a", "b", "c"], budget: 700
        )
        #expect(hits.contains { $0.text == request })
        #expect(question.reply([otherSpeaker, otherRecipient, request]) == "The Forest Ranger is asking Mira for a compass.")
        #expect(question.reply([otherSpeaker, otherRecipient]) == nil)
    }

    @Test func pronounsUseTheLastCitedExchangeAndStayInsideTheSelectedScope() {
        let scene = LibrarianReadingCitation(id: 1, excerpt: "Nora met Ivan in the library.", locatorJSON: "source")
        let thread = [
            LibrarianMessage(role: .user, text: "Where did Nora and Ivan meet?", scope: .bookSoFar),
            LibrarianMessage(role: .assistant, text: "Ask Felix.", scope: .bookSoFar, readingCitations: [scene])
        ]
        let follow = StoryDialogue.resolve(.question("Who introduced them?", .bookSoFar), history: thread)
        #expect(follow.request.question == "Who introduced Nora and Ivan?")
        let ambiguous = StoryDialogue.resolve(.question("Why did he leave?", .bookSoFar), history: thread)
        #expect(ambiguous.clarification == "Do you mean Nora or Ivan?")
        let changed = StoryDialogue.resolve(.question("Who introduced them?", .previousChapter), history: thread)
        #expect(changed.request.question == "Who introduced them?")
    }

    @Test func citedFollowUpsKeepTheirSubjectAcrossTurns() {
        let scene = LibrarianReadingCitation(id: 1, excerpt: "Nora is a pilot. Nora wants to go home.", locatorJSON: "source")
        let history = ["Who is Nora?", "What does she want?"].flatMap { question in
            [LibrarianMessage(role: .user, text: question, scope: .bookSoFar),
             LibrarianMessage(role: .assistant, text: "Nora.", scope: .bookSoFar, readingCitations: [scene])]
        }
        let turn = StoryDialogue.resolve(.question("Where does she live?", .bookSoFar), history: history)
        #expect(turn.request.question == "Where does Nora live?")
    }

    @Test func followUpsKeepTheOriginalVerbAndMatchWholeNames() {
        func follow(_ prompt: String, after question: String, evidence: String) -> String {
            let citation = LibrarianReadingCitation(id: 1, excerpt: evidence, locatorJSON: "source")
            return StoryDialogue.resolve(.question(prompt, .bookSoFar), history: [
                LibrarianMessage(role: .user, text: question, scope: .bookSoFar),
                LibrarianMessage(role: .assistant, text: evidence, scope: .bookSoFar, readingCitations: [citation])
            ]).request.question
        }
        let prompt = "So, why is she in Oz?"
        #expect(follow(prompt, after: "Who is Dorothy?", evidence: "Dorothy is from Kansas.") == "why is Dorothy in Oz?")
        #expect(follow("But why?", after: "Where was Dorothy going?", evidence: "Dorothy was on her way.") == "Why was Dorothy going?")
        #expect(follow(prompt, after: "Who is Ann?", evidence: "Joanne went home.") == prompt)
    }

    @Test func residenceRequiresAWholeNameAndAnActualHome() {
        let home = "Nora lived near the harbor with her uncle."
        let scenes = ["Nora walked into town.", home, "Joanne lives in Bristol."]
        #expect(StoryQuestion("Where does Nora live?").reply(scenes) == home)
        #expect(StoryQuestion("Where does Ann live?").reply(scenes) == nil)
    }

    @Test func followUpNeedsAnUnambiguousActorAndAStatedMotive() {
        let prompt = StoryQuestion("Why did Nora follow the fox?")
        let passage = "Nora saw a fox and, out of curiosity, she ran after it."
        #expect(prompt.reply([passage]) == "Nora followed the fox out of curiosity.")
        #expect(prompt.reply([passage.replacingOccurrences(of: "Nora", with: "Nora and Maya")]) == nil)
        #expect(prompt.reply([passage.replacingOccurrences(of: "after it", with: "after the train")]) == nil)
        let intro = "“Is this the student you trained?” “Yes, this is James Bell,” said Nora."
        #expect(StoryQuestion("Who is James?").reply([intro]) == "James Bell is the student Nora trained.")
    }

    @Test func prefersTheRightContestAndRejectsAnUnrelatedChallenger() {
        let lines = ["Nora won the cup.", "A duel ended. Felix greeted Ivan.", "The duel was a victory for Maya."]
        #expect(StoryQuestion("Who won the duel?").reply(lines) == "Maya won the duel.")
        let question = StoryQuestion("Who challenged Ivan?")
        #expect(!question.accepts("Felix challenged Ivan.", sources: ["Felix left.\nMaya challenged Ivan."]))
        #expect(question.accepts("Maya challenged Ivan.", sources: ["Felix left.\nMaya challenged Ivan."]))
        let role = StoryQuestion("Who is Nora?")
        #expect(role.reply(["Nora was the daughter of a doctor."]) == "Nora is the daughter of a doctor.")
        #expect(role.verified("Nora is a pilot. Felix owns a farm.", sources: ["Nora is a pilot."]) == "Nora is a pilot.")
    }

    @Test func correctsASourceNumberOnlyWhenAnotherSceneSupportsTheWholeAnswer() throws {
        let evidence = ["Felix left.", "Maya challenged Ivan."].enumerated().map {
            LibrarianReadingCitation(id: $0.offset + 1, excerpt: $0.element, locatorJSON: "source")
        }
        let result = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"Maya challenged Ivan.","sources":[1]}"#, evidence: evidence, question: StoryQuestion("Who challenged Ivan?")
        )
        #expect(result.citations.map(\.id) == [2])
    }

    @Test func distinguishesSharedHousingFromAnExplicitReasonForSharing() {
        let query = StoryQuestion("Why did Nora and Ivan move in together?")
        #expect(query.reply(["Nora and Ivan shared the flat."]) == nil)
        let text = "Nora and Ivan shared the flat at No. 8. Splitting the rent made it affordable."
        #expect(query.reply([text]) == "They could afford the place because they split the rent.")
    }

    @Test func citedButIrrelevantResponseIsReplacedWithTheActualRelationship() throws {
        let lines = ["“Wait,” said Maya. “That’s my sister, Zara Quinn.”", "Zara counted the apples."]
        let evidence = lines.enumerated().map { LibrarianReadingCitation(id: $0.offset + 1, excerpt: $0.element, locatorJSON: "source") }
        let reply = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"Zara counted the apples.","sources":[2]}"#, evidence: evidence, question: StoryQuestion("Who is Zara?")
        )
        #expect(reply.text == "Zara Quinn is Maya’s sister.")
    }

    @Test func causeCanBeInTheNextParagraphButNotTheNextChapter() async throws {
        let paragraphs = ["Someone had locked the tower.", "Why?", "Mr. Bell had it shut after the flood.", "Summer passed quietly."]
        let question = StoryQuestion("Why was the tower locked?")
        let hits = try await question.scenes(paragraphs, sections: ["1", "1", "1", "2"], budget: 5_000)
        #expect(hits.count == 1)
        #expect(question.reply(hits.map(\.text)) == "Mr. Bell had it shut after the flood.")
        #expect(!hits.contains { $0.text.contains("Summer") })
        #expect(!question.accepts("Someone had locked the tower.", sources: paragraphs))
    }

    @Test func previousChapterCrossesInterleavedArtworkWithoutReadingAhead() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let contents = root.appendingPathComponent("contents")
        try FileManager.default.createDirectory(at: contents.appendingPathComponent("META-INF"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let container = """
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
            """
        try Data(container.utf8).write(to: contents.appendingPathComponent("META-INF/container.xml"))
        let pages = ["<p>Mara left by boat.</p><p>Otto stayed behind.</p>", "<p>Map of the island</p>",
                     "<img src=\"art.jpg\" alt=\"\"/>", "<p>Mara arrived safely.</p><p>She discovered the truth.</p>"]
        var manifest = "", spine = ""
        for (index, body) in pages.enumerated() {
            manifest += #"<item id="c\#(index)" href="\#(index).xhtml" media-type="application/xhtml+xml"/>"#
            spine += #"<itemref idref="c\#(index)"/>"#
            let html = #"<html xmlns="http://www.w3.org/1999/xhtml"><body>\#(body)</body></html>"#
            try Data(html.utf8).write(to: contents.appendingPathComponent("\(index).xhtml"))
        }
        let package = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
            <metadata/><manifest>\(manifest)</manifest><spine>\(spine)</spine></package>
            """
        try Data(package.utf8).write(to: contents.appendingPathComponent("content.opf"))
        let url = root.appendingPathComponent("story.epub")
        try await FileManager.default.zipItem(at: contents, to: url, shouldKeepParent: false)
        let http = DefaultHTTPClient()
        let assets = AssetRetriever(httpClient: http)
        let parser = DefaultPublicationParser(httpClient: http, assetRetriever: assets, pdfFactory: DefaultPDFDocumentFactory())
        let asset = try await assets.retrieve(url: try #require(FileURL(url: url))).get()
        let publication = try await PublicationOpener(parser: parser).open(asset: asset, allowUserInteraction: false).get()
        let href = try #require(AnyURL(string: "3.xhtml"))
        let position = Locator(href: href, mediaType: .xhtml, text: .init(highlight: "She discovered"))
        let context = LibrarianReadingContext(publication: publication, locator: position, selectedName: nil)
        let previous = try await context.passages(for: .catchUp(.previousChapter))
        #expect(previous.map(\.text) == ["Mara left by boat.", "Otto stayed behind."])
        let current = try await context.passages(for: .catchUp(.currentChapterSoFar))
        #expect(current.map(\.text) == ["Mara arrived safely."])
        let first = try #require(previous.first)
        let start = LibrarianReadingContext(publication: publication, locator: first.locator, selectedName: nil)
        let earlier = try await start.passages(for: .catchUp(.previousChapter))
        #expect(earlier.isEmpty)
    }

    @Test func settingRequiresAPlaceEvenWhenTheModelCitesARealLine() throws {
        let story = ["Mara studied at Stonebridge Academy on the island of Alden.",
                     "The students lived at Stonebridge Academy.", "He headed back to take census ledgers home."]
        let places = try StorySetting.places(in: story)
        let evidence = story.enumerated().map { LibrarianReadingCitation(id: $0.offset + 1, excerpt: $0.element, locatorJSON: "source") }
        let answer = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"He headed back to take census ledgers home.","sources":[3]}"#, evidence: evidence, places: places
        )
        #expect(answer.text.contains("Stonebridge Academy"))
        #expect(!answer.text.contains("ledgers"))
    }

    @Test func conversationalRecapsRespectTheSelectedScope() throws {
        let lines = ["Mara missed the last train.", "Otto lent her his car.", "She drove home before dark."]
        let passages = try lines.map(passage)
        for question in ["What’s happened?", "What has happened?", "Catch me up."] {
            let request = LibrarianReadingRequest.question(question, .bookSoFar)
            #expect(request.scope == .bookSoFar)
            #expect(EnveLibrarianService.readingEvidence(passages, for: request, budget: 7000).map(\.excerpt) == lines)
        }
        #expect(LibrarianReadingRequest.question("What’s happened?", .previousChapter).scope == .previousChapter)
        #expect(LibrarianEvidence.intent("What happened to Otto?") == .question)
        #expect(LibrarianEvidence.intent("What’s happened to the letter?") == .question)
    }

    @Test func catchUpAndTypedRequestsAgreeAboutScope() {
        for scope in BookIntelligenceScope.allCases {
            #expect(LibrarianReadingRequest.catchUp(scope).scope == scope)
            #expect(LibrarianReadingRequest.question("Catch me up.", scope).scope == scope)
            #expect(LibrarianReadingRequest.question("Summary", scope).scope == scope)
        }
        for question in ["Catch me up in the book", "Give me a full book recap", "What’s happened so far?",
                         "Summarize the entire book including main characters and plot", "Give me a summary of the book so far"] {
            #expect(LibrarianReadingRequest.question(question, .previousChapter).scope == .bookSoFar)
            #expect(LibrarianEvidence.wantsSummary(question))
        }
        for question in ["Recap the last chapter", "A summary of the previous chapter", "What happened last chapter?"] {
            #expect(LibrarianReadingRequest.question(question, .bookSoFar).scope == .previousChapter)
        }
        #expect(LibrarianReadingRequest.question("Summarize this chapter so far", .bookSoFar).scope == .currentChapterSoFar)
        #expect(LibrarianReadingRequest.question("Summarize the last couple of pages", .bookSoFar).scope == .lastTenMinutes)
        #expect(!LibrarianEvidence.wantsSummary("What happened to Otto?"))
        #expect(!LibrarianEvidence.wantsSummary("What happened to Otto in the last chapter?"))
        #expect(LibrarianReadingRequest.question("What happened to Otto in the last chapter?", .bookSoFar).scope == .previousChapter)
        #expect(LibrarianEvidence.wantsSummary("Give me a summary of what's happened"))
        #expect(LibrarianEvidence.wantsSummary("What's been going on so far?"))
        #expect(LibrarianEvidence.wantsSummary("Give me a full recap"))
        #expect(!LibrarianEvidence.wantsSummary("What happened last session?"))
    }

    @Test func recapIncludesEveryParagraphInOrderEvenAcrossLongSections() async throws {
        let opening = "Mara lived with her brother Otto on the family farm."
        let middle = String(repeating: "The tide rose over the road. ", count: 550) + "Their last bridge collapsed."
        let stop = "Otto unlocked the gate and called for help."
        let chapters = [[opening, middle], [stop]]
        let digest = try await StoryDigest.prepare(chapters, scope: .bookSoFar, budget: 7000, question: "Catch me up.")
        #expect(digest.sections.count > 2)
        #expect(digest.sections.joined() == opening + "\n" + middle + stop)
        #expect(digest.sections.allSatisfy { digest.prompt($0).count <= 7000 })
        let hits = try await digest.evidence(for: stop)
        #expect(hits.map(\.source) == [2])
        let recent = try await StoryDigest.prepare(chapters, scope: .lastTenMinutes, budget: 7000, question: "Catch me up.")
        #expect(recent.sections.count == 1)
        #expect(recent.sections.first == String((middle + "\n" + stop).suffix(5200)))
        let empty = try await StoryDigest.prepare([], scope: .previousChapter, budget: 7000, question: "Recap")
        #expect(empty.sections.isEmpty)
    }

    @Test func recapFiltersInventedNamesReversedActionsAndRepetition() throws {
        let source = "Mara ran past Milo, who barked at the gate."
        #expect(try StoryDigest.checked("Milo ran past Mara, who barked at the gate.", against: source) == nil)
        #expect(try StoryDigest.checked("Elsie ran past Milo at the gate.", against: source) == nil)
        #expect(try StoryDigest.checked(source + " " + source, against: source) == source)
    }

    @Test func recapChecksActionsAcrossAdjacentParagraphs() {
        let scene = ["Mara missed the last train.", "Otto lent her his car.", "Mara drove home."]
        let answer = "Mara missed the last train, so Otto lent her his car. Mara drove home."
        #expect(LibrarianEvidence.supportedRecap(answer, passages: scene) == answer)
        #expect(LibrarianEvidence.supportedRecap("Felix missed the last train.", passages: scene) == nil)
        #expect(LibrarianEvidence.supportedRecap("I missed the last train.", passages: scene) == nil)
        #expect(LibrarianEvidence.supportedRecap("Mara rescued Otto.", passages: ["Otto rescued Mara."]) == nil)
    }

    @Test func recapKeepsTitlesAndStopsBeforeAnUnverifiedDetail() {
        let scene = ["Mara missed the train.", "Mr. Clarke offered Mara a ride.", "Mara accepted."]
        let supported = "Mara missed the train. Mr. Clarke offered Mara a ride."
        let reply = supported + " Felix followed them home. Mara accepted."
        #expect(LibrarianEvidence.supportedRecap(reply, passages: scene) == supported)
        #expect(LibrarianEvidence.supportedRecap("Felix followed them home. He accepted.", passages: scene) == nil)
    }

    @Test func clipsTheOpenSectionAtTheVisibleText() throws {
        let passages = try [
            passage("Jono watches from the wall."),
            passage("Ama lifts the clasp. The next page begins here. The clasp holds a royal seal."),
            passage("Ama burns the letter.")
        ]
        let anchor = try locator(text: .init(highlight: "The next page begins here."))
        let bounded = LibrarianReadingContext.bounded(passages, at: anchor, includesSelection: false)

        #expect(bounded.map(\.text) == ["Jono watches from the wall.", "Ama lifts the clasp."])
        let evidence = EnveLibrarianService.readingEvidence(bounded, for: .catchUp(.lastTenMinutes), budget: 1_000)
        #expect(evidence.map(\.excerpt) == bounded.map(\.text))
        #expect(!evidence.contains { $0.locatorJSON.contains("royal seal") })
    }

    @Test func excludesTextAfterTheSelectedNameAndRejectsAmbiguousPositions() throws {
        let passages = try [
            passage("Ama opens the gate."),
            passage("Near the ruins Jono waits for Ama, who later learns that he betrayed her.")
        ]
        let ambiguous = try locator(text: .init(highlight: "Ama"))
        #expect(LibrarianReadingContext.bounded(passages, at: ambiguous, includesSelection: true).isEmpty)

        let selection = try locator(text: .init(before: "Jono waits for ", highlight: "Ama"))
        let bounded = LibrarianReadingContext.bounded(passages, at: selection, includesSelection: true)
        #expect(bounded.map(\.text) == ["Ama opens the gate.", "Near the ruins Jono waits for Ama"])
    }

    @Test func citesOnlyPassagesActuallySentToTheModel() throws {
        let first = LibrarianReadingCitation(id: 1, excerpt: "Ama opens the gate.", locatorJSON: "one")
        let second = LibrarianReadingCitation(id: 2, excerpt: "Jono waits.", locatorJSON: "two")
        let evidence = [first, second]
        let answer = try EnveLibrarianService.validatedReadingAnswer(
            #"{"answer":"Jono waits outside.","sources":[2]}"#, evidence: evidence
        )
        #expect(answer.citations == [second])

        #expect(throws: EnveLibrarianError.self) {
            try EnveLibrarianService.validatedReadingAnswer(
                #"{"answer":"The royal seal is hidden.","sources":[1,3]}"#, evidence: evidence
            )
        }
        #expect(throws: EnveLibrarianError.self) {
            try EnveLibrarianService.validatedReadingAnswer(
                #"{"answer":"There is a twist.","sources":[]}"#, evidence: evidence
            )
        }
    }

    @Test func acceptsHostedAndSelfHostedEndpoints() {
        #expect(normalizedLibrarianServerURL("192.168.1.10:11434")?.absoluteString == "http://192.168.1.10:11434/v1")
        #expect(normalizedLibrarianServerURL("api.openai.com")?.absoluteString == "https://api.openai.com/v1")
        #expect(normalizedLibrarianServerURL("https://api.openai.com/v1/chat/completions")?.absoluteString == "https://api.openai.com/v1")
        #expect(normalizedLibrarianServerURL("https://example.com/v1beta/openai/")?.absoluteString == "https://example.com/v1beta/openai")
        #expect(normalizedLibrarianServerURL("file:///tmp/") == nil)
        #expect(normalizedLibrarianServerURL("https://me:password@example.com/v1") == nil)
    }

    private func passage(_ text: String) throws -> LibrarianReadingContext.Passage {
        LibrarianReadingContext.Passage(text: text, locator: try locator(text: .init(highlight: text)))
    }

    private func locator(text: Locator.Text) throws -> Locator {
        let href = try #require(AnyURL(string: "chapter.xhtml"))
        return Locator(href: href, mediaType: .xhtml, text: text)
    }
}
