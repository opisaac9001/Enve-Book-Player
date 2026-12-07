import Network
import XCTest

final class GrimmoryUploadUITests: XCTestCase {
    @MainActor
    func testUploadDownloadedEPUBFromDetails() async throws {
        continueAfterFailure = false
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "reader-interaction", withExtension: "epub"))
        let epub = try Data(contentsOf: fixture)
        let received = expectation(description: "Grimmory received the exact EPUB and destination IDs")
        let libraryName = "Upload fixture \(UUID().uuidString.prefix(8))"
        let server = try UploadFixtureServer(epub: epub, libraryName: libraryName, received: received)
        let endpoint = try await server.start()
        defer { server.stop() }

        let app = XCUIApplication()
        app.launchArguments = [
            "-imagineScreen", "epubdetailfixture", "-imagineFixture", "upload-\(UUID().uuidString).epub",
            "-imagineSourceType", "grimmory", "-imagineSourceURL", endpoint,
            "-imagineSourceUser", "fixture", "-imagineSourcePassword", "fixture"
        ]
        let sourceName = "Grimmory upload UI fixture"
        app.launchEnvironment["ENVE_FIXTURE_SOURCE_NAME"] = sourceName
        app.launchEnvironment["ENVE_READER_FIXTURE_BASE64"] = epub.base64EncodedString()
        app.launch()
        let more = app.buttons["More"]
        XCTAssertTrue(more.waitForExistence(timeout: 60))
        more.tap()
        let uploadAction = app.buttons["detail.grimmoryUpload"]
        XCTAssertTrue(uploadAction.waitForExistence(timeout: 10))
        uploadAction.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        XCTAssertTrue(app.navigationBars["Upload to Grimmory"].waitForExistence(timeout: 20))
        let serverPicker = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Server")).firstMatch
        if serverPicker.exists {
            serverPicker.tap()
            let choice = app.buttons[sourceName]
            XCTAssertTrue(choice.waitForExistence(timeout: 10))
            choice.tap()
        }
        let destination = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS %@", libraryName)
        ).firstMatch
        XCTAssertTrue(destination.waitForExistence(timeout: 30), "An isolated Grimmory fixture must be selected")
        let confirm = app.buttons["detail.grimmoryConfirmUpload"]
        XCTAssertTrue(confirm.isEnabled)
        confirm.tap()
        await fulfillment(of: [received], timeout: 15)
        XCTAssertTrue(app.staticTexts["Uploaded to Grimmory"].waitForExistence(timeout: 30))
        app.buttons["Done"].tap()
        more.tap()
        XCTAssertFalse(uploadAction.exists)
    }
}

nonisolated private final class UploadFixtureServer: @unchecked Sendable {
    private let queue = DispatchQueue(label: "enve.ui-test.grimmory-upload")
    private let listener: NWListener
    private let libraryName: String
    private let epub: Data
    private let received: XCTestExpectation

    init(epub: Data, libraryName: String, received: XCTestExpectation) throws {
        self.epub = epub
        self.libraryName = libraryName
        self.received = received
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: 45174)
        parameters.allowLocalEndpointReuse = true
        listener = try NWListener(using: parameters)
    }

    func start() async throws -> String {
        listener.newConnectionHandler = { [self] connection in
            connection.start(queue: queue)
            receive(connection, buffered: Data())
        }
        return try await withCheckedThrowingContinuation { continuation in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready:
                    listener.stateUpdateHandler = nil
                    continuation.resume(returning: "http://127.0.0.1:45174")
                case .failed(let error):
                    listener.stateUpdateHandler = nil
                    continuation.resume(throwing: error)
                default: break
                }
            }
            listener.start(queue: queue)
        }
    }

    func stop() { listener.cancel() }

    private func receive(_ connection: NWConnection, buffered: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [self] chunk, _, complete, error in
            guard let chunk, !chunk.isEmpty, error == nil else { connection.cancel(); return }
            let bytes = buffered + chunk
            let separator = Data("\r\n\r\n".utf8)
            if let header = bytes.range(of: separator) {
                let lines = String(decoding: bytes[..<header.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
                let length = lines.first { $0.lowercased().hasPrefix("content-length:") }
                    .flatMap { Int($0.dropFirst("content-length:".count).trimmingCharacters(in: .whitespaces)) } ?? 0
                if bytes.count >= header.upperBound + length {
                    respond(connection, headers: lines, body: Data(bytes[header.upperBound...]))
                    return
                }
            }
            if complete { connection.cancel() } else { receive(connection, buffered: bytes) }
        }
    }

    private func respond(_ connection: NWConnection, headers: [String], body: Data) {
        let request = (headers.first ?? "").split(separator: " ")
        let target = request.count >= 2 ? URLComponents(string: String(request[1])) : nil
        var status = "200 OK"
        var json = "{}"
        switch target?.path {
        case "/api/v1/auth/login", "/api/v1/auth/refresh":
            json = #"{"accessToken":"fixture-access-token"}"#
        case "/api/v1/users/me":
            json = #"{"id":1,"username":"fixture","name":"Fixture","permissions":{"admin":true,"canUpload":true}}"#
        case "/api/v1/libraries", "/api/v1/libraries/7":
            let library = #"{"id":7,"name":"\#(libraryName)","allowedFormats":["EPUB"],"paths":[{"id":31,"path":"/fixture"}]}"#
            json = target?.path == "/api/v1/libraries" ? "[\(library)]" : library
        case "/api/v1/files/upload":
            let destination = target?.queryItems ?? []
            let boundary = headers.first { $0.lowercased().hasPrefix("content-type: multipart/form-data") }
                .flatMap { $0.components(separatedBy: "boundary=").last }
                .map { $0.trimmingCharacters(in: CharacterSet(charactersIn: "\" ")) }
            if request.first == "POST",
               destination.contains(URLQueryItem(name: "libraryId", value: "7")),
               destination.contains(URLQueryItem(name: "pathId", value: "31")),
               headers.contains(where: { $0.lowercased().hasPrefix("authorization: bearer ") }),
               let boundary,
               let part = body.range(of: Data("\r\n\r\n".utf8)),
               String(decoding: body[..<part.lowerBound], as: UTF8.self).contains("name=\"file\""),
               body[part.upperBound...].starts(with: epub),
               body.dropFirst(part.upperBound + epub.count).starts(with: Data("\r\n--\(boundary)--".utf8)) {
                received.fulfill()
                status = "204 No Content"
                json = ""
            } else {
                status = "400 Bad Request"
            }
        case "/api/v1/books/page":
            json = #"{"content":[],"page":{"number":0,"size":50,"totalElements":0,"totalPages":0}}"#
        default:
            json = "[]"
        }
        let payload = Data(json.utf8)
        var response = Data("HTTP/1.1 \(status)\r\nContent-Type: application/json\r\nContent-Length: \(payload.count)\r\nConnection: close\r\n\r\n".utf8)
        response.append(payload)
        connection.send(content: response, completion: .contentProcessed { _ in connection.cancel() })
    }
}
