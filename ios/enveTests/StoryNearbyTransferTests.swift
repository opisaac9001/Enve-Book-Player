#if os(iOS)
import CryptoKit
import Foundation
import Testing
import UIKit
@testable import enve

@MainActor
@Suite(.serialized, .timeLimit(.minutes(1)))
struct StoryNearbyTransferTests {
    private static func hex(_ text: String) -> Data {
        var data = Data()
        var index = text.startIndex
        while index < text.endIndex {
            let next = text.index(index, offsetBy: 2)
            data.append(UInt8(text[index..<next], radix: 16)!)
            index = next
        }
        return data
    }

    // NIST GCM specification, test case 16 (AES-256).
    private let vectorKey = Self.hex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308")
    private let vectorNonce = Self.hex("cafebabefacedbaddecaf888")
    private let vectorPlaintext = Self.hex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39")
    private let vectorAAD = Self.hex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
    private let vectorCiphertext = Self.hex("522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662")
    private let vectorTag = Self.hex("76fc6ece0f4e1768cddf8853bb2d551b")

    private func payload(_ count: Int) -> Data {
        Data((0..<count).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ 7) })
    }

    private func makeOffer(_ data: Data) async throws -> (StoryNearbyOffer, UInt16) {
        let offer = try await StoryNearbyOffer.start(payload: data, host: "127.0.0.1")
        return (offer, try #require(offer.port))
    }

    private func waitForSent(_ offer: StoryNearbyOffer) async throws {
        for _ in 0..<100 where offer.status != .sent { try await Task.sleep(for: .milliseconds(20)) }
        #expect(offer.status == .sent)
    }

    @Test func exchangeWithAndroidWhenPaired() async throws {
        let directory = URL.cachesDirectory.appendingPathComponent("story-transfer-test")
        guard FileManager.default.fileExists(atPath: directory.appendingPathComponent("nearby").path) else { return }
        let library = try Data(contentsOf: directory.appendingPathComponent("ios.json"))
        let data = library + Data(repeating: 32, count: 610_003 - library.count)
        let (offer, port) = try await makeOffer(data)
        defer { offer.close() }
        let code = try #require(StoryNearbyCode(host: "192.168.1.20", port: port, key: offer.key))
        let png = try #require(ListeningPositionQRCode.image(for: code.text)?.pngData())
        try png.write(to: directory.appendingPathComponent("offer.png"), options: .atomic)
        let outbound = directory.appendingPathComponent("nearby-out")
        let inbound = directory.appendingPathComponent("nearby-in")
        try "\(port)".write(to: outbound, atomically: true, encoding: .utf8)
        for _ in 0..<450 where !FileManager.default.fileExists(atPath: inbound.path) {
            try await Task.sleep(for: .milliseconds(100))
        }
        let peerPort = try #require(UInt16(try String(contentsOf: inbound, encoding: .utf8)))
        let response = try Data(contentsOf: directory.appendingPathComponent("reply.png"))
        let message = try #require(ListeningPositionQRCode.messages(inImageData: response).first)
        let peer = try #require(StoryNearbyCode(text: message))
        let key = peer.key
        var partial = StoryNearbyPartial()
        let received = try await StoryNearbyClient.receive(host: "127.0.0.1", port: peerPort, key: key, partial: &partial) { _ in }
        let expected = try Data(contentsOf: directory.appendingPathComponent("android.json"))
        #expect(received == expected)
        let android = try StoryArchiveCodec.decode(received)
        let revised = try #require(android.books.first { $0.id == "royalroad:42" })
        #expect(revised.marks.count == 4)
        #expect(revised.marks.allSatisfy { $0.chapter == "202" && $0.quote == "the willow bridge" })
        try await waitForSent(offer)
    }

    @Test func matchesAndroidStoryWire() throws {
        let nonce = try AES.GCM.Nonce(data: Data(160...171))
        let chunk = try StoryNearbyWire.seal(Data("enve".utf8), key: Data(0...31), digest: Data(64...95),
                                             total: 4, offset: 0, nonce: nonce)
        #expect(chunk == Self.hex("a0a1a2a3a4a5a6a7a8a9aaab83760a4840b5d4fb8eb7b28e8e194977550843bd"))
    }

    @Test func aesGCMMatchesNISTVector() throws {
        let nonce = try AES.GCM.Nonce(data: vectorNonce)
        let box = try AES.GCM.seal(vectorPlaintext, using: SymmetricKey(data: vectorKey), nonce: nonce, authenticating: vectorAAD)
        #expect(box.ciphertext == vectorCiphertext)
        #expect(box.tag == vectorTag)
        #expect(box.combined == vectorNonce + vectorCiphertext + vectorTag)
    }

    @Test func chunkWireLayoutAndAssociatedData() throws {
        let digest = Data(SHA256.hash(data: vectorPlaintext))
        let aad = StoryNearbyWire.aad(digest: digest, total: 0x0102_0304_0506, offset: 262_144)
        #expect(aad == digest + Self.hex("0000010203040506") + Self.hex("0000000000040000"))

        let nonce = try AES.GCM.Nonce(data: vectorNonce)
        let wire = try StoryNearbyWire.seal(vectorPlaintext, key: vectorKey, digest: digest, total: 600_000, offset: 262_144, nonce: nonce)
        #expect(wire.count == 12 + vectorPlaintext.count + 16)
        #expect(wire.prefix(12) == vectorNonce)
        #expect(Data(wire.dropFirst(12).prefix(vectorPlaintext.count)) == vectorCiphertext)
        #expect(try StoryNearbyWire.open(wire, key: vectorKey, digest: digest, total: 600_000, offset: 262_144) == vectorPlaintext)
        #expect(throws: StoryNearbyError.connection) {
            try StoryNearbyWire.open(wire, key: vectorKey, digest: digest, total: 600_000, offset: 0)
        }
        #expect(throws: StoryNearbyError.connection) {
            try StoryNearbyWire.open(wire, key: vectorKey, digest: digest, total: 600_001, offset: 262_144)
        }
    }

    @Test func handshakeUsesPlainHMACOverChallenge() {
        let challenge = Data(repeating: 0xab, count: 16)
        let proof = StoryNearbyWire.proof(key: vectorKey, challenge: challenge)
        #expect(proof == Data(HMAC<SHA256>.authenticationCode(for: challenge, using: SymmetricKey(data: vectorKey))))
        #expect(StoryNearbyWire.verify(proof, key: vectorKey, challenge: challenge))
        #expect(!StoryNearbyWire.verify(proof.dropLast(), key: vectorKey, challenge: challenge))
        #expect(!StoryNearbyWire.verify(proof, key: Data(repeating: 1, count: 32), challenge: challenge))
    }

    @Test func resumeOffsetsAreChunkAligned() {
        #expect(StoryNearbyWire.isValidResume(0, total: 1))
        #expect(StoryNearbyWire.isValidResume(262_144, total: 262_144))
        #expect(!StoryNearbyWire.isValidResume(262_144, total: 262_143))
        #expect(!StoryNearbyWire.isValidResume(1000, total: 600_000))
        #expect(StoryNearbyWire.chunkLength(total: 600_000, offset: 524_288) == 75_712)
    }

    @Test func codeRoundTripsAndRejectsUnsafeInput() throws {
        let code = try #require(StoryNearbyCode(host: "192.168.1.20", port: 51234, key: vectorKey))
        #expect(code.text == "enve-stories:1:192.168.1.20:51234:\(StoryNearbyWire.base64URL(vectorKey))")
        #expect(StoryNearbyCode(text: " \(code.text)\n") == code)
        #expect(StoryNearbyCode(host: "8.8.8.8", port: 51234, key: vectorKey) == nil)
        #expect(StoryNearbyCode(host: "127.0.0.1", port: 51234, key: vectorKey) == nil)
        #expect(StoryNearbyCode(text: code.text.replacingOccurrences(of: "enve-stories:1", with: "enve-settings:1")) == nil)
        #expect(StoryNearbyCode(text: code.text + "A") == nil)
        #expect(StoryNearbyCode(text: code.text.replacingOccurrences(of: ":51234:", with: ":051234:")) == nil)
        #expect(StoryNearbyCode(text: String(code.text.dropLast()) + "=") == nil)
    }

    @Test func loopbackTransferDeliversExactPayload() async throws {
        let data = payload(600_001)
        let (offer, port) = try await makeOffer(data)
        defer { offer.close() }
        var partial = StoryNearbyPartial()
        let received = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: offer.key, partial: &partial) { _ in }
        #expect(received == data)
        try await waitForSent(offer)
    }

    @Test func reconnectResumesAfterVerifiedChunks() async throws {
        let data = payload(600_001)
        let (offer, port) = try await makeOffer(data)
        defer { offer.close() }
        var partial = StoryNearbyPartial(digest: Data(SHA256.hash(data: data)), total: data.count,
                                         data: data.prefix(StoryNearbyWire.chunkSize * 2))
        let received = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: offer.key, partial: &partial) { _ in }
        #expect(received == data)
        try await waitForSent(offer)
    }

    @Test func changedDigestDiscardsStalePartial() async throws {
        let data = payload(300_000)
        let (offer, port) = try await makeOffer(data)
        defer { offer.close() }
        var partial = StoryNearbyPartial(digest: Data(repeating: 9, count: 32), total: data.count,
                                         data: Data(repeating: 0, count: StoryNearbyWire.chunkSize))
        let received = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: offer.key, partial: &partial) { _ in }
        #expect(received == data)
    }

    @Test func wrongKeyIsRejectedAndOfferKeepsWaiting() async throws {
        let data = payload(1000)
        let (offer, port) = try await makeOffer(data)
        defer { offer.close() }
        var partial = StoryNearbyPartial()
        do {
            _ = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: Data(repeating: 7, count: 32), partial: &partial) { _ in }
            Issue.record("An unauthorized client received the payload")
        } catch {
            #expect(error as? StoryNearbyError == .connection)
        }
        #expect(offer.status == .waiting)
        let received = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: offer.key, partial: &partial) { _ in }
        #expect(received == data)
    }

    @Test func closedOfferStopsListening() async throws {
        let (offer, port) = try await makeOffer(payload(1000))
        offer.close()
        #expect(offer.status == .ended)
        var partial = StoryNearbyPartial()
        do {
            _ = try await StoryNearbyClient.receive(host: "127.0.0.1", port: port, key: offer.key, partial: &partial) { _ in }
            Issue.record("A closed offer delivered its payload")
        } catch {}
    }

    @Test func selectionSendsOnlyChosenStoriesAndNotesOnRequest() throws {
        func mark(_ id: String, kind: String, note: String) -> StoryMark {
            StoryMark(id: id, kind: kind, chapter: "c1", fraction: 0.5, percent: 0.5, quote: "river", before: "", after: "",
                      note: note, title: "One", color: "", modified: 1)
        }
        func story(_ id: String) -> PortableStory {
            PortableStory(id: id, title: "Story \(id)", author: "", chapters: [StorySection(id: "c1", title: "One", text: "The river.", url: nil, local: false)],
                          follow: nil, marks: [
                              mark("progress", kind: "progress", note: ""),
                              mark(UUID().uuidString, kind: "highlight", note: ""),
                              mark(UUID().uuidString, kind: "bookmark", note: "private"),
                              mark(UUID().uuidString, kind: "note", note: "secret"),
                          ], rules: [], modified: 1, cover: nil, source: nil)
        }
        let archive = StoryArchive(format: "enve-stories", version: 1, device: "fixture", books: [story("a"), story("b")], rules: [])
        #expect(StoryNearbySelection.hasNotes(archive.books[0]))

        let plain = try StoryArchiveCodec.decode(StoryNearbySelection.payload(from: archive, books: ["b"], includeNotes: false))
        #expect(plain.books.map(\.id) == ["b"])
        #expect(plain.books[0].marks.map(\.kind) == ["progress", "highlight"])

        let full = try StoryArchiveCodec.decode(StoryNearbySelection.payload(from: archive, books: ["a", "b"], includeNotes: true))
        #expect(full.books == archive.books)

        #expect(throws: StoryNearbyError.empty) {
            try StoryNearbySelection.payload(from: archive, books: ["missing"], includeNotes: true)
        }
    }
}
#endif
