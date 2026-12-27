import SwiftUI

struct AddServerView_tvOS: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth

    var editing: ServerConnection?

    enum Backend: String, CaseIterable, Identifiable {
        case audiobookshelf
        case plex
        case jellyfin
        case emby
        case komga
        case kavita
        case booklore
        case storyteller
        case opds
        case webdav
        case premiumize
        case realdebrid
        case torbox

        var id: String { rawValue }

        init?(editing providerType: ProviderType) {
            switch providerType {
            case .audiobookshelf: self = .audiobookshelf
            case .plex: self = .plex
            case .jellyfin: self = .jellyfin
            case .emby: self = .emby
            case .komga: self = .komga
            case .kavita: self = .kavita
            case .booklore: self = .booklore
            case .storyteller: self = .storyteller
            case .opds: self = .opds
            case .webdav: self = .webdav
            case .premiumize: self = .premiumize
            case .realdebrid: self = .realdebrid
            case .torbox, .local, .enveLibrary, .bookOrbit, .silo, .oneDrive: return nil
            }
        }

        var displayName: String {
            switch self {
            case .audiobookshelf: return "Audiobookshelf"
            case .plex: return "Plex"
            case .jellyfin: return "Jellyfin"
            case .emby: return "Emby"
            case .komga: return "Komga"
            case .kavita: return "Kavita"
            case .booklore: return "Grimmory"
            case .storyteller: return "Storyteller"
            case .opds: return "OPDS"
            case .webdav: return "WebDAV"
            case .premiumize: return "Premiumize"
            case .realdebrid: return "Real-Debrid"
            case .torbox: return "TorBox"
            }
        }

        var icon: String {
            switch self {
            case .audiobookshelf: return "books.vertical.fill"
            case .plex: return "play.tv.fill"
            case .jellyfin, .emby: return "server.rack"
            case .komga, .kavita: return "book.closed.fill"
            case .booklore: return "text.book.closed.fill"
            case .storyteller: return "headphones"
            case .opds: return "globe"
            case .webdav: return "folder.fill.badge.gearshape"
            case .premiumize, .realdebrid, .torbox: return "icloud.and.arrow.down.fill"
            }
        }

        var providerType: ProviderType {
            switch self {
            case .audiobookshelf: return .audiobookshelf
            case .plex: return .plex
            case .jellyfin: return .jellyfin
            case .emby: return .emby
            case .komga: return .komga
            case .kavita: return .kavita
            case .booklore: return .booklore
            case .storyteller: return .storyteller
            case .opds: return .opds
            case .webdav, .premiumize, .realdebrid, .torbox: return .webdav
            }
        }

        var authStyle: AuthStyle {
            switch self {
            case .plex:
                return .plexPIN
            case .audiobookshelf, .storyteller:
                return .usernamePassword
            case .jellyfin, .emby:
                return .usernamePassword
            case .komga, .kavita, .booklore, .webdav, .premiumize, .realdebrid, .torbox:
                return .usernamePassword
            case .opds:
                return .usernamePasswordOptional
            }
        }
    }

    enum AuthStyle {
        case plexPIN
        case usernamePassword
        case usernamePasswordOptional
    }

    var body: some View {
        NavigationStack {
            if let editing, let backend = Backend(editing: editing.type) {
                ServerLoginForm_tvOS(backend: backend, editing: editing)
            } else {
                providerPicker
            }
        }
        .environment(\.finishServerSetup, dismiss)
    }

    private var providerPicker: some View {
        VStack(alignment: .leading, spacing: 26) {
            Text("Add Server").font(.hearthDisplay(54)).foregroundStyle(hearth.text)
            Text("Choose the service that hosts your library.")
                .foregroundStyle(hearth.textSecondary)
            ScrollView {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 32), count: 4), spacing: 32) {
                    ForEach(Backend.allCases) { backend in
                        NavigationLink {
                            destination(for: backend)
                        } label: {
                            VStack(spacing: 18) {
                                Image(systemName: backend.icon).font(.system(size: 46))
                                Text(backend.displayName).font(.headline).lineLimit(1).minimumScaleFactor(0.75)
                            }
                            .frame(maxWidth: .infinity, minHeight: 130)
                        }
                        .buttonBorderShape(.roundedRectangle)
                    }
                }
                .padding(32)
            }
            .focusSection()
        }
        .padding(.horizontal, 48)
        .padding(.top, 36)
        .hearthCanvas()
        .toolbar(.hidden, for: .navigationBar)
    }

    @ViewBuilder
    private func destination(for backend: Backend) -> some View {
        switch backend.authStyle {
        case .plexPIN:
            PlexLoginView_tvOS()
        case .usernamePassword, .usernamePasswordOptional:
            ServerLoginForm_tvOS(backend: backend)
        }
    }
}

extension EnvironmentValues {
    @Entry var finishServerSetup: DismissAction?
}
