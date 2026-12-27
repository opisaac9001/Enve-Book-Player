#if os(iOS)
import Foundation
import Testing

@testable import enve

@MainActor
struct StorytellerCatalogEditingTests {
    private let account = "00000000-0000-4000-8000-000000000001"
    private let reader = "00000000-0000-4000-8000-000000000002"

    private func user(_ permissions: [String: Bool]) throws -> StorytellerUser {
        let data = try JSONSerialization.data(withJSONObject: [
            "id": account, "name": NSNull(), "permissions": permissions
        ])
        return try JSONDecoder().decode(StorytellerUser.self, from: data)
    }

    private func collection(_ ids: [String], isPublic: Bool = false) throws -> StorytellerAdminCollection {
        let data = try JSONSerialization.data(withJSONObject: [
            "uuid": "00000000-0000-4000-8000-000000000003",
            "name": "Group", "public": isPublic, "users": ids.map { ["id": $0] }
        ])
        return try JSONDecoder().decode(StorytellerAdminCollection.self, from: data)
    }

    @Test func requiresCurrentAccountAndSpecificGrants() throws {
        let limited = try user(["bookList": true, "collectionCreate": true])
        try limited.requireAccess(account: account, permission: \.canCreateCollections)
        #expect(!limited.permissions.canUpload)
        #expect(!limited.permissions.canEditMetadata)
        #expect(throws: StorytellerManagementError.self) {
            try limited.requireAccess(account: account, permission: \.canEditCollections)
        }
        let noList = try user(["bookUpdate": true])
        #expect(!noList.permissions.canUpload)
        let creator = try user(["bookCreate": true])
        #expect(creator.permissions.canUpload)
        let editor = try user(["bookList": true, "bookUpdate": true])
        #expect(editor.permissions.canUpload)
        try editor.requireAccess(account: account, permission: \.canEditCollections)
        #expect(!editor.permissions.canEditMetadata)
        #expect(!editor.permissions.canCreateCollections)
        #expect(throws: StorytellerManagementError.self) {
            try editor.requireAccess(account: reader, permission: \.canEditCollections)
        }
        let full = try user(["bookList": true, "bookUpdate": true, "bookRead": true])
        try full.requireAccess(account: account, permission: \.canEditMetadata)
    }

    @Test func privateRenameKeepsOtherReadersAndOmitsCaller() throws {
        let original = try collection([account, reader])
        let fresh = try collection([reader, account])
        try fresh.validateAccess(account: account, original: original)
        let body = try fresh.changes(name: "Books", description: "", account: account)
        let json = try #require(JSONSerialization.jsonObject(with: body) as? [String: Any])
        #expect(Set(json.keys) == ["name", "users"])
        #expect(json["users"] as? [String] == [reader])
        #expect(json["name"] as? String == "Books")
    }

    @Test func editingPublicDescriptionDoesNotChangeAccess() throws {
        let original = try collection([], isPublic: true)
        let body = try original.changes(name: "Group", description: "New text", account: account)
        let json = try JSONDecoder().decode([String: String].self, from: body)
        #expect(json == ["description": "New text"])
    }

    @Test func rejectsChangedOrMissingPrivateAccess() throws {
        let original = try collection([account, reader])
        let lostReader = try collection([account])
        let shared = try collection([account, reader], isPublic: true)
        let unknown = try collection([])
        #expect(throws: StorytellerManagementError.self) {
            try lostReader.validateAccess(account: account, original: original)
        }
        #expect(throws: StorytellerManagementError.self) {
            try shared.validateAccess(account: account, original: original)
        }
        #expect(throws: StorytellerManagementError.self) {
            try unknown.validateAccess(account: account, original: unknown)
        }
    }

    private func book() throws -> StorytellerBookMetadata {
        let data = Data(#"{"uuid":"book","title":"First","pageCount":42,"description":"Old","tags":["Keep"],"language":""}"#.utf8)
        return try JSONDecoder().decode(StorytellerBookMetadata.self, from: data)
    }

    @Test func sendsOnlyChangedMetadataWithTypedValuesAndMask() throws {
        let original = try book()
        var current = original
        current[.title] = "Concurrent title"
        var draft = original
        draft[.subtitle] = "A \"quote\""
        draft[.pageCount] = "91"
        draft[.description] = ""
        let body = try draft.multipart(from: original, current: current, boundary: "test")
        let text = String(decoding: body, as: UTF8.self)
        #expect(text.components(separatedBy: "name=\"fields\"").count == 4)
        for key in ["subtitle", "pageCount", "description"] {
            #expect(text.contains("name=\"fields\"\r\n\r\n\(key)\r\n"))
        }
        #expect(text.contains("name=\"subtitle\"\r\n\r\n\"A \\\"quote\\\"\"\r\n"))
        #expect(text.contains("name=\"pageCount\"\r\n\r\n91\r\n"))
        #expect(text.contains("name=\"description\"\r\n\r\nnull\r\n"))
        #expect(!text.contains("name=\"title\""))
        #expect(!text.contains("tags"))
        #expect(text.hasSuffix("--test--\r\n"))
    }

    @Test func rejectsInvalidOrConflictingMetadata() throws {
        let original = try book()
        var draft = original
        draft[.language] = ""
        #expect(draft == original)
        draft[.pageCount] = "0"
        #expect(throws: StorytellerManagementError.self) {
            try draft.multipart(from: original, current: original, boundary: "test")
        }
        draft = original
        draft[.title] = "   "
        #expect(throws: StorytellerManagementError.self) {
            try draft.multipart(from: original, current: original, boundary: "test")
        }
        draft[.title] = "Second"
        var current = original
        current[.title] = "Server edit"
        #expect(throws: StorytellerManagementError.self) {
            try draft.multipart(from: original, current: current, boundary: "test")
        }
    }
}
#endif
