#if os(iOS)
import Combine
import SwiftUI
import UniformTypeIdentifiers

struct DictionariesScreen: View {
    @Environment(\.hearth) private var hearth

    @ObservedObject private var store = InstalledDictionariesStore.shared

    @State private var showingFolderPicker = false
    @State private var importError: String?
    @State private var lastInstalled: String?

    @State private var download: ReadingDictionaryPack?

    var body: some View {
        SettingsScaffold(
            overline: "Reading",
            title: "Dictionaries",
            subtitle: "Offline lookups for Define. Without one, Enve falls back to the online service and Apple's dictionaries."
        ) {
            SourcesCard {
                QuietButton(title: "Add a dictionary…", systemImage: "plus.circle") {
                    showingFolderPicker = true
                }
                Text("Pick a StarDict folder. Free dictionaries live at stardict.sourceforge.net and freedict.org.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .fixedSize(horizontal: false, vertical: true)
                if let lastInstalled {
                    HStack(spacing: 6) {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(hearth.statusOK)
                        Text("Installed \u{201C}\(lastInstalled)\u{201D}")
                            .font(.hearthCaption)
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
                if let importError { SourcesErrorText(message: importError) }
            }

            SourcesCard {
                Overline("Download offline dictionaries")
                Text("Wiktionary headwords with definitions in English. Installed packs are shared on this device.")
                    .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                ForEach(ReadingDictionaryPack.available) { pack in
                    let installed = store.dictionaries.contains { $0.displayName.hasPrefix(pack.name) }
                    Button {
                        download = download?.id == pack.id ? nil : pack
                    } label: {
                        HStack {
                            Text(pack.id)
                            Spacer()
                            if installed {
                                Image(systemName: "checkmark.circle.fill").accessibilityLabel("Installed")
                            } else if download?.id == pack.id {
                                ProgressView()
                                Text("Cancel")
                            } else {
                                Text("\(pack.megabytes) MB")
                                Image(systemName: "arrow.down.circle")
                            }
                        }
                        .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("dictionary-pack-\(pack.id)")
                    .disabled(installed || (download != nil && download?.id != pack.id))
                }
                Link("Wiktionary contributors · Vuizur", destination: URL(string: "https://github.com/Vuizur/Wiktionary-Dictionaries")!)
                Link("CC BY-SA 3.0 · Headword index only", destination: URL(string: "https://creativecommons.org/licenses/by-sa/3.0/")!)
            }
            if store.dictionaries.isEmpty {
                SourcesCard {
                    Text("No dictionaries installed yet.")
                        .font(.hearthBody)
                        .foregroundStyle(hearth.textSecondary)
                }
            } else {
                SourcesCard {
                    Overline("Installed")
                    ForEach(store.dictionaries) { dictionary in
                        HStack(spacing: 12) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(dictionary.displayName)
                                    .font(.hearthBody.weight(.medium))
                                    .foregroundStyle(hearth.text)
                                    .lineLimit(1)
                                Text("\(dictionary.wordCount.formatted()) entries")
                                    .font(.hearthCaption)
                                    .foregroundStyle(hearth.textSecondary)
                            }
                            Spacer()
                            GlyphButton(systemImage: "trash", glyphSize: 14, label: "Delete \(dictionary.displayName)") {
                                store.delete(dictionary)
                            }
                        }
                    }
                }
            }
        }
        .task(id: download?.id) {
            guard let pack = download else { return }
            importError = nil
            defer { if download?.id == pack.id { download = nil } }
            do {
                let folder = try await pack.download()
                defer { try? FileManager.default.removeItem(at: folder.deletingLastPathComponent()) }
                try Task.checkCancellation()
                lastInstalled = try store.installFromFolder(folderURL: folder).displayName
            } catch {
                if !Task.isCancelled { importError = error.localizedDescription }
            }
        }
        .fileImporter(
            isPresented: $showingFolderPicker,
            allowedContentTypes: [.folder],
            allowsMultipleSelection: false
        ) { result in
            handleImport(result)
        }
    }

    private func handleImport(_ result: Result<[URL], Error>) {
        importError = nil
        switch result {
        case .success(let urls):
            guard let folder = urls.first else { return }
            let didStart = folder.startAccessingSecurityScopedResource()
            defer { if didStart { folder.stopAccessingSecurityScopedResource() } }
            do {
                let installed = try store.installFromFolder(folderURL: folder)
                lastInstalled = installed.displayName
                PlatformHaptics.notification(.success)
            } catch {
                importError = error.localizedDescription
            }
        case .failure(let error):
            importError = error.localizedDescription
        }
    }
}

#endif
