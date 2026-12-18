import Foundation

struct FolderImportPlan: Equatable {
    struct Item: Identifiable, Equatable {
        enum Kind: Equatable { case audiobook, ebook }

        let id: String
        let title: String
        let kind: Kind
        let relativeFiles: [String]
        let discs: Int
        var isDuplicate: Bool

        var spansFolders: Bool {
            Set(relativeFiles.map { ($0 as NSString).deletingLastPathComponent }).count > 1
        }
    }

    struct Shelf: Identifiable, Equatable {
        let id: String
        let name: String
        var items: [Item]
    }

    struct Skipped: Identifiable, Equatable {
        enum Reason: Equatable { case unsupported, notDownloaded, archive }

        var id: String { relativePath }
        let relativePath: String
        let reason: Reason
    }

    let rootName: String
    let shelves: [Shelf]
    let skipped: [Skipped]

    var items: [Item] { shelves.flatMap(\.items) }
    var duplicates: [Item] { items.filter(\.isDuplicate) }

    static func make(
        rootName: String,
        relativeFiles: [String],
        existingTitles: [String],
        isAudio: (String) -> Bool,
        isEbook: (String) -> Bool
    ) -> FolderImportPlan {
        var audioByDirectory: [String: [String]] = [:]
        var ebooks: [String] = []
        var skipped: [Skipped] = []

        for path in relativeFiles.sorted(by: { $0.localizedStandardCompare($1) == .orderedAscending }) {
            let components = path.split(separator: "/").map(String.init)
            guard let name = components.last else { continue }
            if name.hasPrefix(".") {
                if name.hasSuffix(".icloud") { skipped.append(Skipped(relativePath: path, reason: .notDownloaded)) }
                continue
            }
            let ext = (name as NSString).pathExtension.lowercased()
            if isAudio(ext) {
                audioByDirectory[components.dropLast().joined(separator: "/"), default: []].append(path)
            } else if isEbook(ext) {
                ebooks.append(path)
            } else {
                skipped.append(Skipped(relativePath: path, reason: ext == "zip" ? .archive : .unsupported))
            }
        }

        var audioByBook: [String: (files: [(disc: Int, path: String)], discs: Set<Int>)] = [:]
        for (directory, files) in audioByDirectory {
            var components = directory.split(separator: "/").map(String.init)
            let disc = components.last.flatMap(discNumber)
            if disc != nil { components.removeLast() }
            let key = components.joined(separator: "/")
            audioByBook[key, default: ([], [])].files += files.map { (disc: disc ?? 0, path: $0) }
            if let disc { audioByBook[key, default: ([], [])].discs.insert(disc) }
        }

        var itemsByShelf: [String: [Item]] = [:]
        for (directory, group) in audioByBook {
            let components = directory.split(separator: "/").map(String.init)
            let files = group.files.sorted {
                $0.disc != $1.disc ? $0.disc < $1.disc : $0.path.localizedStandardCompare($1.path) == .orderedAscending
            }
            let item = Item(
                id: directory.isEmpty ? "/" : directory,
                title: displayTitle(components.last ?? rootName),
                kind: .audiobook,
                relativeFiles: files.map(\.path),
                discs: group.discs.count,
                isDuplicate: false
            )
            itemsByShelf[components.dropLast().joined(separator: "/"), default: []].append(item)
        }
        for path in ebooks {
            let components = path.split(separator: "/").map(String.init)
            let stem = ((components.last ?? path) as NSString).deletingPathExtension
            let item = Item(id: path, title: displayTitle(stem), kind: .ebook, relativeFiles: [path], discs: 0, isDuplicate: false)
            itemsByShelf[components.dropLast().joined(separator: "/"), default: []].append(item)
        }

        var seen = Set(existingTitles.map(normalizedTitle))
        let shelves = itemsByShelf.keys
            .sorted { $0.localizedStandardCompare($1) == .orderedAscending }
            .map { key in
                let items = itemsByShelf[key, default: []]
                    .sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
                    .map { item in
                        var item = item
                        item.isDuplicate = !seen.insert(normalizedTitle(item.title)).inserted
                        return item
                    }
                let name = key.isEmpty ? rootName : key.split(separator: "/").joined(separator: " / ")
                return Shelf(id: key.isEmpty ? "/" : key, name: name, items: items)
            }

        return FolderImportPlan(rootName: rootName, shelves: shelves, skipped: skipped)
    }

    static func displayTitle(_ raw: String) -> String {
        raw.replacingOccurrences(of: "_", with: " ")
            .split(whereSeparator: \.isWhitespace)
            .joined(separator: " ")
    }

    static func discNumber(_ folder: String) -> Int? {
        let lower = folder.lowercased()
        guard let prefix = ["disc", "disk", "cd"].first(where: lower.hasPrefix) else { return nil }
        let rest = lower.dropFirst(prefix.count).drop { " ._-".contains($0) }
        let digits = rest.prefix { $0.isASCII && $0.isNumber }
        guard (1...3).contains(digits.count), rest.dropFirst(digits.count).first?.isLetter != true else { return nil }
        return Int(digits)
    }

    // The importer only reads a folder's top level and sorts by file name, so disc sets are flattened under ordered names.
    nonisolated static func stagedFileName(index: Int, relativePath: String) -> String {
        String(format: "%03d ", index + 1) + (relativePath as NSString).lastPathComponent
    }

    nonisolated static func stageCombinedFolder(_ files: [URL], title: String) throws -> URL {
        let folderName = title.components(separatedBy: CharacterSet(charactersIn: "/:")).joined(separator: "-")
        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("FolderImport-\(UUID().uuidString)", isDirectory: true)
            .appendingPathComponent(folderName.isEmpty ? "Audiobook" : folderName, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for (index, file) in files.enumerated() {
            try FileManager.default.copyItem(
                at: file,
                to: folder.appendingPathComponent(stagedFileName(index: index, relativePath: file.lastPathComponent))
            )
        }
        return folder
    }

    static func normalizedTitle(_ title: String) -> String {
        let folded = title.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
        return String(folded.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) })
    }

    nonisolated static func enumerateFiles(in root: URL) -> [String] {
        let rootPath = root.standardizedFileURL.resolvingSymlinksInPath().path
        guard let enumerator = FileManager.default.enumerator(
            at: root,
            includingPropertiesForKeys: [.isRegularFileKey],
            options: [.skipsPackageDescendants]
        ) else { return [] }

        var files: [String] = []
        for case let url as URL in enumerator {
            guard (try? url.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true else { continue }
            let path = url.standardizedFileURL.resolvingSymlinksInPath().path
            guard path.hasPrefix(rootPath + "/") else { continue }
            files.append(String(path.dropFirst(rootPath.count + 1)))
        }
        return files
    }
}

final class FolderImportAccess {
    let root: URL
    private var isAccessing: Bool

    init(root: URL) {
        self.root = root
        isAccessing = root.startAccessingSecurityScopedResource()
    }

    func url(for relativePath: String) -> URL {
        relativePath.split(separator: "/").reduce(root) { $0.appendingPathComponent(String($1)) }
    }

    func end() {
        guard isAccessing else { return }
        root.stopAccessingSecurityScopedResource()
        isAccessing = false
    }

    deinit {
        if isAccessing { root.stopAccessingSecurityScopedResource() }
    }
}
