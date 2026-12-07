import Foundation

struct GrimmoryUploadPath: Decodable, Identifiable, Sendable {
    let id: Int
    let path: String
}

struct GrimmoryUploadLibrary: Identifiable, Sendable {
    let id: Int
    let name: String
    let paths: [GrimmoryUploadPath]
    var watch: Bool?
}

private struct GrimmoryUploadDestination: Decodable {
    let id: FlexibleID
    let name: String
    let paths: [GrimmoryUploadPath]?
    let allowedFormats: [String]?
    let watch: Bool?
}

extension BookloreProvider {
    func uploadLibraries() async throws -> [GrimmoryUploadLibrary] {
        let request = try makeRequest(path: "/api/v1/libraries")
        let (data, response) = try await performAuthorizedRequest(request)
        guard response.statusCode == 200 else { throw Self.uploadError(status: response.statusCode) }
        return try JSONDecoder().decode([GrimmoryUploadDestination].self, from: data).compactMap { library in
            guard let id = Int(library.id.stringValue), let paths = library.paths, !paths.isEmpty else { return nil }
            if let formats = library.allowedFormats, !formats.isEmpty,
               !formats.contains(where: { $0.caseInsensitiveCompare("EPUB") == .orderedSame }) { return nil }
            return GrimmoryUploadLibrary(id: id, name: library.name, paths: paths, watch: library.watch)
        }
    }

    func uploadEPUB(_ file: URL, filename: String, libraryID: Int, pathID: Int) async throws {
        let boundary = "enve-\(UUID().uuidString)"
        let request = try makeRequest(
            path: "/api/v1/files/upload", method: "POST",
            queryItems: [.init(name: "libraryId", value: String(libraryID)), .init(name: "pathId", value: String(pathID))],
            contentType: "multipart/form-data; boundary=\(boundary)"
        )
        let body = try await MultipartUploadBody.prepare(fileURL: file, filename: filename, boundary: boundary)
        defer { try? FileManager.default.removeItem(at: body) }
        try Task.checkCancellation()
        let (_, response) = try await performAuthorizedRequest(request, uploadFile: body)
        guard response.statusCode == 204 else { throw Self.uploadError(status: response.statusCode) }
    }

    func requestUploadLibraryScan(_ libraryID: Int) async throws {
        let request = try makeRequest(path: "/api/v1/libraries/\(libraryID)/refresh", method: "PUT")
        let (_, response) = try await performAuthorizedRequest(request)
        guard (200..<300).contains(response.statusCode) else { throw Self.uploadError(status: response.statusCode) }
    }

    func indexedUpload(libraryID: Int, pathID: Int, title: String, bytes: Int, digest: String, since: Date,
                       rejected: inout Set<String>) async throws -> Book? {
        var inspected = rejected
        var verified = 0
        var detailsRead = 0
        var libraryPaths: [GrimmoryUploadPath]?
        // Embedded metadata can change the server title. Search recent additions as well as the original title.
        for query in [title, nil] as [String?] {
            let data = try await fetchBrowsePageData(facets: ["library:\(libraryID)"], sort: "-addedOn", query: query, page: 0, size: 32)
            let page = try decodeLibraryPage(data, libraryId: String(libraryID))
            for summary in page.content where inspected.insert(summary.id.stringValue).inserted {
                if let added = summary.addedOn?.date, added < since.addingTimeInterval(-300) { continue }
                let candidate: BookloreLegacyBook
                if summary.libraryPath == nil || summary.primaryFile?.fileSizeKb == nil {
                    guard detailsRead < 8 else { continue }
                    detailsRead += 1
                    candidate = try await fetchGrimmoryBook(bookId: summary.id.stringValue)
                } else {
                    candidate = summary
                }
                guard candidate.id.stringValue == summary.id.stringValue,
                      candidate.libraryId?.stringValue == String(libraryID),
                      let file = candidate.primaryFile,
                      BookloreCatalogMapper.resolvedFileType(file: file)?.lowercased() == "epub",
                      file.fileSizeKb == bytes / 1024 else { continue }
                if let folder = candidate.libraryPath {
                    guard folder.id == pathID else { continue }
                } else {
                    if libraryPaths == nil {
                        libraryPaths = try await uploadLibraries().first(where: { $0.id == libraryID })?.paths ?? []
                    }
                    let paths = libraryPaths ?? []
                    if paths.count == 1 {
                        guard paths[0].id == pathID else { continue }
                    } else {
                        guard let filePath = file.filePath, filePath.hasPrefix("/") else { continue }
                        let matches = paths.filter { filePath.hasPrefix($0.path.hasSuffix("/") ? $0.path : $0.path + "/") }
                        guard matches.count == 1, matches[0].id == pathID else { continue }
                    }
                }
                guard verified < 4 else { return nil }
                verified += 1
                let request = try makeRequest(path: "/api/v1/books/\(candidate.id.stringValue)/download")
                let (download, response) = try await performAuthorizedDownload(request, onProgress: nil)
                defer { try? FileManager.default.removeItem(at: download) }
                guard response.statusCode == 200 else { throw Self.uploadError(status: response.statusCode) }
                guard try await EpubPublicationFingerprint.sha256(fileURL: download) == digest else {
                    rejected.insert(candidate.id.stringValue)
                    continue
                }
                return mapToBook(candidate, fallbackLibraryId: String(libraryID))
            }
        }
        return nil
    }

    private static func uploadError(status: Int) -> ProviderError {
        switch status {
        case 401: .unauthorized
        case 403: .serverError("This Grimmory account needs the Upload Books permission.")
        case 409: .serverError("A file with this name already exists in Grimmory.")
        case 413: .serverError("The EPUB exceeds the server’s upload size limit.")
        default: .serverError("Grimmory returned HTTP \(status).")
        }
    }
}
