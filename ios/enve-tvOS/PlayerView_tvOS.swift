import SwiftUI

struct PlayerView_tvOS: View {
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth

    private enum Panel: String, Identifiable {
        case chapters, bookmarks, speed, timer
        var id: String { rawValue }
    }

    @State private var panel: Panel?
    @FocusState private var playPauseFocused: Bool

    var body: some View {
        HStack(spacing: 76) {
            if let book = playerVM.currentBook {
                TVBookArt(book: book)
                    .frame(width: 636, height: 636)
                    .shadow(color: hearth.bgSunken, radius: 30, y: 20)
            }
            VStack(alignment: .leading, spacing: 36) {
                VStack(alignment: .leading, spacing: 12) {
                    Label(playerVM.isPlaying ? "Now Playing" : "Paused",
                          systemImage: playerVM.isPlaying ? "waveform" : "pause.fill")
                        .foregroundStyle(hearth.ember)
                        .font(.headline)
                    Text(playerVM.currentBook?.title ?? "")
                        .font(.hearthDisplay(66)).foregroundStyle(hearth.text)
                        .lineLimit(2).minimumScaleFactor(0.72)
                    if let author = playerVM.currentBook?.author {
                        Text(author).font(.title3).foregroundStyle(hearth.textSecondary).lineLimit(1)
                    }
                }
                TVPlaybackTimeline().id(playerVM.currentBook?.stableId)
                transportButtons
                secondaryButtons
            }
            .frame(maxWidth: 1050)
        }
        .padding(.horizontal, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { BlurredCoverBackground_tvOS(book: playerVM.currentBook).ignoresSafeArea() }
        .defaultFocus($playPauseFocused, true, priority: .userInitiated)
        .onChange(of: playerVM.currentBook?.stableId, initial: true) {
            playerVM.refreshFromCurrentPlayback()
        }
        .alert("Where would you like to resume?", isPresented: Binding(
            get: { playerVM.playbackConflict != nil },
            set: { if !$0 { playerVM.dismissPlaybackConflict() } }
        )) {
            if let conflict = playerVM.playbackConflict {
                Button("This TV · " + PlaybackTime.clock(conflict.local)) {
                    playerVM.resolvePlaybackConflict(useServer: false)
                }
                Button("Server · " + PlaybackTime.clock(conflict.server)) {
                    playerVM.resolvePlaybackConflict(useServer: true)
                }
                Button("Cancel", role: .cancel) { playerVM.dismissPlaybackConflict() }
            }
        }
        .sheet(item: $panel) { item in
            switch item {
            case .chapters: ChapterListSheet_tvOS()
            case .bookmarks: BookmarkListSheet_tvOS()
            case .timer: SleepTimerSheet_tvOS()
            case .speed: PlaybackSpeedSheet_tvOS()
            }
        }
    }

    private var transportButtons: some View {
        let back = Int(playerVM.preferences.skipBackwardAmount)
        let forward = Int(playerVM.preferences.skipForwardAmount)
        return HStack(spacing: 40) {
            transportButton(systemName: "gobackward", label: "Back \(back)s") {
                playerVM.skipBackward()
            }

            Button {
                playerVM.toggleTVPlayback()
            } label: {
                Image(systemName: playerVM.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 52, weight: .semibold))
                    .frame(width: 110, height: 110)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.circle)
            .focused($playPauseFocused)
            .accessibilityLabel(playerVM.isPlaying ? "Pause" : "Play")

            transportButton(systemName: "goforward", label: "Forward \(forward)s") {
                playerVM.skipForward()
            }
        }
        .frame(maxWidth: .infinity)
        .focusSection()
    }

    private func transportButton(systemName: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: systemName)
                    .font(.system(size: 36, weight: .medium))
                Text(label)
                    .font(.caption2)
            }
            .frame(width: 156, height: 84)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.roundedRectangle)
    }

    private var secondaryButtons: some View {
        HStack(spacing: 20) {
            secondaryButton(systemName: "list.bullet", label: chapterButtonLabel) {
                panel = .chapters
            }
            .disabled(playerVM.chapters.isEmpty)
            secondaryButton(systemName: "bookmark", label: bookmarkButtonLabel) {
                panel = .bookmarks
            }
            .disabled(playerVM.currentBook == nil)
            secondaryButton(systemName: "speedometer", label: speedButtonLabel) {
                panel = .speed
            }
            secondaryButton(systemName: sleepTimerSymbol, label: sleepTimerLabel) {
                panel = .timer
            }
        }
        .frame(maxWidth: .infinity)
        .focusSection()
    }

    private func secondaryButton(systemName: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: systemName)
                Text(label)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
            .font(.callout.weight(.medium))
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
    }

    private var chapterButtonLabel: String {
        if playerVM.chapters.isEmpty { return "Chapters" }
        return "Chapters (\(playerVM.chapters.count))"
    }

    private var bookmarkButtonLabel: String {
        let count = BookmarkListSheet_tvOS.audioBookmarks(in: playerVM.bookmarks).count
        return count == 0 ? "Bookmarks" : "Bookmarks (\(count))"
    }

    private var speedButtonLabel: String {
        String(format: "%gx", playerVM.playbackSpeed)
    }

    private var sleepTimerSymbol: String {
        playerVM.sleepTimer != nil ? "moon.fill" : "moon"
    }

    private var sleepTimerLabel: String {
        guard playerVM.sleepTimer != nil else { return "Sleep timer" }
        let remaining = max(0, playerVM.sleepTimerRemainingSeconds)
        return PlaybackTime.clock(remaining)
    }
}

struct BlurredCoverBackground_tvOS: View {
    let book: Book?
    @Environment(\.hearth) private var hearth

    var body: some View {
        ZStack {
            hearth.bgSunken
            if let book {
                CachedAsyncCoverImage(
                    url: book.coverURL,
                    fallbackColor: "Blue",
                    headers: CachedAsyncCoverImage.authHeaders(for: book),
                    book: book
                )
                .blur(radius: 60)
                .opacity(0.4)
            }
            hearth.bgSunken.opacity(0.5)
        }
    }
}

struct ChapterListSheet_tvOS: View {
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focusedChapterID: String?

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    ForEach(playerVM.chapters) { chapter in
                        Button {
                            playerVM.seekToChapter(chapter)
                            dismiss()
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(chapter.title)
                                        .font(.body.weight(playerVM.currentChapter?.id == chapter.id ? .bold : .regular))
                                    Text(formatChapterRange(chapter))
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                if playerVM.currentChapter?.id == chapter.id {
                                    Image(systemName: "speaker.wave.2.fill")
                                        .foregroundStyle(.tint)
                                }
                            }
                        }
                        .focused($focusedChapterID, equals: chapter.id)
                    }
                }
                .hearthCanvas()
                .defaultFocus($focusedChapterID, playerVM.currentChapter?.id)
                .onAppear {
                    guard let current = playerVM.currentChapter else { return }
                    proxy.scrollTo(current.id, anchor: .center)
                    focusedChapterID = current.id
                }
            }
            .navigationTitle("Chapters")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func formatChapterRange(_ chapter: Chapter) -> String {
        let start = PlaybackTime.clock(chapter.start)
        let end = PlaybackTime.clock(chapter.end)
        return "\(start) - \(end)"
    }
}

struct BookmarkListSheet_tvOS: View {
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss

    private enum Focus: Hashable {
        case add
        case bookmark(String)
    }

    @FocusState private var focus: Focus?
    @State private var pendingDeletion: Bookmark?
    @State private var status: String?

    // Ebook bookmarks store a fractional position and remote placeholders carry no audio time.
    static func audioBookmarks(in bookmarks: [Bookmark]) -> [Bookmark] {
        bookmarks.filter { $0.mediaType != .ebook && !$0.isRemotePlaceholder }
    }

    private var bookmarks: [Bookmark] { Self.audioBookmarks(in: playerVM.bookmarks) }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Button(action: addBookmark) {
                        HStack {
                            Label("Add bookmark", systemImage: "bookmark.fill")
                            Spacer(minLength: 24)
                            Text(PlaybackTime.clock(playerVM.progress))
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                    }
                    .focused($focus, equals: .add)
                    .accessibilityLabel("Add bookmark at \(PlaybackTime.clock(playerVM.progress))")
                } footer: {
                    if let status {
                        Text(status).foregroundStyle(hearth.textSecondary)
                    }
                }

                Section {
                    if bookmarks.isEmpty {
                        Text("No bookmarks yet.")
                            .foregroundStyle(hearth.textSecondary)
                    } else {
                        ForEach(bookmarks) { bookmark in
                            row(bookmark)
                        }
                    }
                } header: {
                    Text("Saved")
                } footer: {
                    if !bookmarks.isEmpty {
                        Text("Press and hold a bookmark to delete it.")
                            .foregroundStyle(hearth.textSecondary)
                    }
                }
            }
            .hearthCanvas()
            .defaultFocus($focus, .add)
            .navigationTitle("Bookmarks")
            .confirmationDialog(
                "Delete this bookmark?",
                isPresented: Binding(
                    get: { pendingDeletion != nil },
                    set: { if !$0 { pendingDeletion = nil } }
                ),
                titleVisibility: .visible,
                presenting: pendingDeletion
            ) { bookmark in
                Button("Delete", role: .destructive) { delete(bookmark) }
                Button("Cancel", role: .cancel) {}
            } message: { bookmark in
                Text("\(bookmark.title) · \(bookmark.formattedTime)")
            }
        }
    }

    private func row(_ bookmark: Bookmark) -> some View {
        Button {
            play(bookmark)
        } label: {
            HStack(alignment: .firstTextBaseline, spacing: 24) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(bookmark.title)
                        .lineLimit(2)
                    if let chapter = bookmark.chapterTitle, !chapter.isEmpty, !bookmark.title.contains(chapter) {
                        Text(chapter)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 24)
                Text(bookmark.formattedTime)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
        .focused($focus, equals: .bookmark(bookmark.id))
        .contextMenu {
            Button("Go to bookmark", systemImage: "play.fill") { play(bookmark) }
            Button("Delete bookmark", systemImage: "trash", role: .destructive) {
                pendingDeletion = bookmark
            }
        }
        .accessibilityHint("Seeks to this bookmark")
        .accessibilityAction(named: "Delete bookmark") { pendingDeletion = bookmark }
    }

    private func play(_ bookmark: Bookmark) {
        playerVM.seek(to: bookmark.position)
        dismiss()
    }

    private func addBookmark() {
        let position = playerVM.progress
        guard playerVM.addBookmark(at: position) != nil else {
            announce("Couldn't add a bookmark because nothing is playing.")
            return
        }
        announce("Bookmarked \(PlaybackTime.clock(position)).")
    }

    private func delete(_ bookmark: Bookmark) {
        playerVM.removeBookmark(bookmark)
        pendingDeletion = nil
        focus = .add
        announce("Deleted bookmark at \(bookmark.formattedTime).")
    }

    private func announce(_ message: String) {
        status = message
        AccessibilityNotification.Announcement(message).post()
    }
}

struct SleepTimerSheet_tvOS: View {
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.dismiss) private var dismiss

    private let durations = [5, 10, 15, 30, 45, 60, 90]

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if playerVM.sleepTimer != nil {
                        Button(role: .destructive) {
                            playerVM.stopSleepTimer()
                            dismiss()
                        } label: {
                            HStack {
                                Image(systemName: "moon.zzz")
                                Text("Cancel sleep timer")
                                Spacer()
                                Text(PlaybackTime.clock(playerVM.sleepTimerRemainingSeconds))
                                    .foregroundStyle(.secondary)
                                    .monospacedDigit()
                            }
                        }
                    }
                }

                Section("Duration") {
                    ForEach(durations, id: \.self) { minutes in
                        Button {
                            playerVM.startSleepTimer(minutes: minutes)
                            dismiss()
                        } label: {
                            HStack {
                                Image(systemName: "clock")
                                Text(durationLabel(minutes))
                                Spacer()
                            }
                        }
                    }
                }

                Section("Chapter-anchored") {
                    if playerVM.currentChapter != nil {
                        Button {
                            playerVM.setSleepTimerToEndOfChapter()
                            dismiss()
                        } label: {
                            Label("End of current chapter", systemImage: "stop.circle")
                        }
                    }
                    if nextChapterAvailable {
                        Button {
                            playerVM.setSleepTimerToEndOfNextChapter()
                            dismiss()
                        } label: {
                            Label("End of next chapter", systemImage: "forward.end.circle")
                        }
                    }
                }
            }
            .hearthCanvas()
            .navigationTitle("Sleep timer")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private var nextChapterAvailable: Bool {
        guard let current = playerVM.currentChapter,
            let idx = playerVM.chapters.firstIndex(where: { $0.id == current.id })
        else {
            return false
        }
        return idx + 1 < playerVM.chapters.count
    }

    private func durationLabel(_ minutes: Int) -> String {
        if minutes >= 60 {
            let hours = minutes / 60
            let remaining = minutes % 60
            return remaining == 0 ? "\(hours)h" : "\(hours)h \(remaining)m"
        }
        return "\(minutes) min"
    }
}

struct PlaybackSpeedSheet_tvOS: View {
    @Environment(PlayerViewModel.self) private var playerVM
    @Environment(\.dismiss) private var dismiss

    static let speeds: [Double] = [0.5, 0.75, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0]
    @FocusState private var focusedSpeed: Double?

    var body: some View {
        NavigationStack {
            List {
                ForEach(Self.speeds, id: \.self) { speed in
                    Button {
                        playerVM.setPlaybackSpeed(speed)
                        dismiss()
                    } label: {
                        HStack {
                            Text(String(format: "%.2fx", speed))
                                .font(.body.weight(speedMatchesCurrent(speed) ? .bold : .regular))
                            Spacer()
                            if speedMatchesCurrent(speed) {
                                Image(systemName: "checkmark")
                                    .foregroundStyle(.tint)
                            }
                        }
                    }
                    .focused($focusedSpeed, equals: speed)
                }
            }
            .hearthCanvas()
            .defaultFocus($focusedSpeed, Self.speeds.first(where: speedMatchesCurrent))
            .navigationTitle("Speed")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func speedMatchesCurrent(_ speed: Double) -> Bool {
        abs(playerVM.playbackSpeed - speed) < 0.01
    }
}
