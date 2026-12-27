#if os(iOS)
import Foundation

extension StorytellerUser {
    func requireAccess(account: String, permission: KeyPath<Permissions, Bool>) throws {
        guard !account.isEmpty, id == account, permissions[keyPath: permission] else {
            throw StorytellerManagementError.forbidden
        }
    }
}

extension StorytellerUser.Permissions {
    var canEditMetadata: Bool { bookList && bookRead && bookUpdate }
    var canEditCollections: Bool { bookList && bookUpdate }
    var canCreateCollections: Bool { bookList && collectionCreate }
    var canUpload: Bool { bookCreate || (bookUpdate && bookList) }
}

struct StorytellerAdminCollection: Decodable, Identifiable, Equatable {
    struct Member: Decodable, Equatable {
        let id: String
    }

    let uuid: String
    let name: String
    let description: String?
    let isPublic: Bool
    let users: [Member]?
    var id: String { uuid }

    private enum CodingKeys: String, CodingKey {
        case uuid, name, description, users
        case isPublic = "public"
    }

    var visibility: String { isPublic ? "Public" : "Private" }

    func validateAccess(account: String, original: Self) throws {
        guard uuid == original.uuid, name == original.name, description == original.description,
            isPublic == original.isPublic, Set((users ?? []).map(\.id)) == Set((original.users ?? []).map(\.id))
        else { throw StorytellerManagementError.rejected("This collection changed. Refresh the list before trying again.") }
        if !isPublic {
            guard let users, users.contains(where: { $0.id == account }),
                users.allSatisfy({ UUID(uuidString: $0.id) != nil })
            else { throw StorytellerManagementError.forbidden }
        }
    }

    func changes(name: String, description: String, account: String) throws -> Data {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw StorytellerManagementError.rejected("Enter a collection name.") }
        var body: [String: Any] = [:]
        if trimmed != self.name { body["name"] = trimmed }
        if description != (self.description ?? "") { body["description"] = description }
        guard !body.isEmpty else { throw StorytellerManagementError.rejected("No collection changes to save.") }
        if !isPublic {
            // Storyteller replaces the private access list and appends the caller automatically.
            guard let users, users.contains(where: { $0.id == account }) else { throw StorytellerManagementError.forbidden }
            body["users"] = users.map(\.id).filter { $0 != account }
        }
        return try JSONSerialization.data(withJSONObject: body)
    }
}

struct StorytellerBookMetadata: Decodable, Identifiable, Equatable {
    enum Field: String, CodingKey, CaseIterable {
        case title, subtitle, description, language, pageCount, publicationDate, releaseDate

        var label: String {
            switch self {
            case .title: "Title"
            case .subtitle: "Subtitle"
            case .description: "Description"
            case .language: "Language code"
            case .pageCount: "Page count"
            case .publicationDate: "Publication date"
            case .releaseDate: "Audio release date"
            }
        }
    }

    private enum Keys: String, CodingKey { case uuid }
    let id: String
    private var values: [Field: String] = [:]

    init(from decoder: Decoder) throws {
        id = try decoder.container(keyedBy: Keys.self).decode(String.self, forKey: .uuid)
        let fields = try decoder.container(keyedBy: Field.self)
        for field in Field.allCases {
            switch field {
            case .title: values[field] = try fields.decode(String.self, forKey: field)
            case .pageCount: values[field] = try fields.decodeIfPresent(Int.self, forKey: field).map { String($0) }
            default: values[field] = try fields.decodeIfPresent(String.self, forKey: field)
            }
            if values[field]?.isEmpty == true { values[field] = nil }
        }
    }

    subscript(field: Field) -> String {
        get { values[field] ?? "" }
        set { values[field] = newValue.isEmpty ? nil : newValue }
    }

    func multipart(from original: Self, current: Self, boundary: String) throws -> Data {
        let changed = Field.allCases.filter { self[$0] != original[$0] }
        guard !changed.isEmpty, id == original.id, id == current.id, changed.allSatisfy({ original[$0] == current[$0] })
        else { throw StorytellerManagementError.rejected("Book details changed on Storyteller. Reopen the book to review them.") }
        var data = Data()
        for field in changed {
            let value = self[field].trimmingCharacters(in: .whitespacesAndNewlines)
            let json: Data
            if value.isEmpty {
                guard field != .title else { throw StorytellerManagementError.rejected("Enter a title.") }
                json = Data("null".utf8)
            } else if field == .pageCount {
                guard let count = Int(value), count > 0 else { throw StorytellerManagementError.rejected("Enter a positive page count.") }
                json = try JSONEncoder().encode(count)
            } else {
                json = try JSONEncoder().encode(value)
            }
            data.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"fields\"\r\n\r\n\(field.rawValue)\r\n".utf8))
            data.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(field.rawValue)\"\r\n\r\n".utf8))
            data.append(json)
            data.append(Data("\r\n".utf8))
        }
        data.append(Data("--\(boundary)--\r\n".utf8))
        return data
    }
}
#endif
