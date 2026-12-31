#if os(iOS)
import SwiftUI
import UIKit

struct QuietDisplayScreen: View {
    let onOpen: (Book) -> Void
    let onClose: () -> Void
    var onOpenInbox: (() -> Void)?

    private let session: ProfileSession
    @State private var model: QuietDisplayModel
    @State private var idleVisible = false
    @State private var interactionCount = 0
    @State private var isProtectedDataAvailable = UIApplication.shared.isProtectedDataAvailable
    @GestureState private var isTouching = false

    @Environment(\.hearth) private var hearth
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOverEnabled
    @Environment(\.accessibilitySwitchControlEnabled) private var switchControlEnabled
    @Environment(ProfileSwitchCoordinator.self) private var profiles

    init(
        session: ProfileSession,
        onOpen: @escaping (Book) -> Void,
        onClose: @escaping () -> Void,
        onOpenInbox: (() -> Void)? = nil
    ) {
        self.session = session
        self.onOpen = onOpen
        self.onClose = onClose
        self.onOpenInbox = onOpenInbox
        _model = State(initialValue: QuietDisplayModel(session: session))
    }

    private struct LoadTrigger: Equatable {
        let pageSize: Int
        let isSceneActive: Bool
    }

    private struct IdleArming: Equatable {
        let isArmed: Bool
        let interactionCount: Int
        let delay: QuietIdleDelay
    }

    private var pageSize: Int { dynamicTypeSize.isAccessibilitySize ? 3 : 6 }

    private var isProfileAvailable: Bool {
        !profiles.isLocked && !profiles.isSwitching && profiles.activeSession === session
    }

    private var conditions: QuietIdleConditions {
        QuietIdleConditions(
            isSceneActive: scenePhase == .active,
            isProtectedDataAvailable: isProtectedDataAvailable,
            isProfileAvailable: isProfileAvailable,
            isAssistiveNavigationRunning: voiceOverEnabled || switchControlEnabled
        )
    }

    private var idleContent: QuietIdleContent? {
        guard QuietIdlePolicy.allowsIdleScreen(model.preferences, conditions) else { return nil }
        if model.preferences.idleContent == .passage, model.preferences.idlePassage?.attribution != nil,
           !model.highlights.contains(where: { model.isIdlePassage($0) }) { return .calendar }
        return QuietIdlePolicy.resolvedContent(model.preferences, hasArt: model.idleArt != nil)
    }

    private var idleArming: IdleArming {
        IdleArming(
            isArmed: QuietIdlePolicy.armsAutomatically(model.preferences, conditions)
                && model.hasLoaded && model.refreshState != .refreshing && !idleVisible && !isTouching,
            interactionCount: interactionCount,
            delay: model.preferences.idleDelay
        )
    }

    var body: some View {
        Group {
            if scenePhase != .active || !isProtectedDataAvailable || !isProfileAvailable {
                hearth.bg.ignoresSafeArea()
            } else if idleVisible, let content = idleContent {
                QuietIdleScreen(
                    content: content,
                    art: model.idleArt,
                    artCaption: model.resume.first?.title,
                    passage: model.preferences.idlePassage
                ) {
                    idleVisible = false
                }
            } else {
                QuietDashboard(
                    model: model,
                    onOpen: onOpen,
                    onClose: onClose,
                    onOpenInbox: onOpenInbox,
                    onShowIdle: idleContent == nil ? nil : { idleVisible = true }
                )
            }
        }
        .environment(\.hearth, hearth.accessible(highContrast: true, reduceTransparency: true))
        .transaction {
            $0.animation = nil
            $0.disablesAnimations = true
        }
        .simultaneousGesture(DragGesture(minimumDistance: 0).updating($isTouching) { _, touching, _ in touching = true })
        .onChange(of: isTouching) { interactionCount += 1 }
        .task(id: LoadTrigger(pageSize: pageSize, isSceneActive: scenePhase == .active)) {
            guard scenePhase == .active else { return }
            await model.load(pageSize: pageSize)
        }
        // One sleep per pause. The idle screen never disables the system idle timer, so auto-lock still applies,
        // and nothing here reports to the reading or listening trackers.
        .task(id: idleArming) {
            let arming = idleArming
            guard arming.isArmed else { return }
            try? await Task.sleep(for: .seconds(arming.delay.rawValue))
            guard !Task.isCancelled else { return }
            idleVisible = true
        }
        .task {
            let locked = NotificationCenter.default
                .notifications(named: UIApplication.protectedDataWillBecomeUnavailableNotification)
                .map { _ in () }
            for await _ in locked {
                isProtectedDataAvailable = false
            }
        }
        .task {
            let unlocked = NotificationCenter.default
                .notifications(named: UIApplication.protectedDataDidBecomeAvailableNotification)
                .map { _ in () }
            for await _ in unlocked {
                isProtectedDataAvailable = true
            }
        }
        .onChange(of: conditions) { _, current in
            if !QuietIdlePolicy.allowsIdleScreen(model.preferences, current) {
                idleVisible = false
            }
        }
        .onChange(of: isProfileAvailable, initial: true) { _, available in
            if !available {
                idleVisible = false
                onClose()
            }
        }
        .accessibilityIdentifier("quiet-display")
    }
}

private struct QuietDashboard: View {
    let model: QuietDisplayModel
    let onOpen: (Book) -> Void
    let onClose: () -> Void
    let onOpenInbox: (() -> Void)?
    let onShowIdle: (() -> Void)?

    @State private var calendarMonth = Date.now

    @Environment(\.hearth) private var hearth
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                header
                if case .failed(let message) = model.refreshState {
                    failureNotice(message)
                }
                resumeSection
                shelfSection
                calendarSection
                if model.preferences.showsHighlights {
                    highlightsSection
                }
                actionsSection
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 20)
            .frame(maxWidth: HearthAdaptive.wideBreakpoint, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(hearth.bg.ignoresSafeArea())
        .onChange(of: model.refreshState) { _, state in
            switch state {
            case .idle, .refreshing: break
            case .finished: AccessibilityNotification.Announcement("Refresh finished").post()
            case .failed(let message): AccessibilityNotification.Announcement(message).post()
            }
        }
    }

    private var header: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 6) {
                Overline("Quiet display")
                Text(Date.now, format: .dateTime.weekday(.wide).month(.wide).day())
                    .font(.hearthScreenTitle)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
            }
            Spacer(minLength: 0)
            Button(action: onClose) {
                Image(systemName: "xmark")
                    .font(.hearthUI(15, weight: .bold))
                    .foregroundStyle(hearth.text)
                    .frame(width: 44, height: 44)
                    .background(Circle().fill(hearth.bgElevated))
                    .overlay(Circle().strokeBorder(hearth.outline, lineWidth: 1.5))
                    .contentShape(Circle())
            }
            .buttonStyle(QuietPressStyle())
            .accessibilityLabel("Close quiet display")
            .accessibilityShowsLargeContentViewer {
                Label("Close", systemImage: "xmark")
            }
            .accessibilityIdentifier("quiet-display-close")
        }
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title)
                .font(.hearthDisplay(22))
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            content()
        }
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .font(.hearthBody)
            .foregroundStyle(hearth.text)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func failureNotice(_ message: String) -> some View {
        let shape = RoundedRectangle(cornerRadius: Hearth.radiusInner, style: .continuous)
        return VStack(alignment: .leading, spacing: 12) {
            Text("Couldn't refresh")
                .font(.hearthUI(16, weight: .bold))
                .foregroundStyle(hearth.text)
                .accessibilityAddTraits(.isHeader)
            note(message)
            QuietActionButton(title: "Try again", systemImage: "arrow.clockwise", prominent: true) {
                Task { await model.refresh() }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(shape.strokeBorder(hearth.outline, lineWidth: 3))
    }

    private var resumeSection: some View {
        section("Resume") {
            if model.resume.isEmpty {
                note(model.hasLoaded ? "Nothing in progress. Pick a book from your shelves below." : "Loading your books.")
            } else {
                ForEach(Array(model.resume.enumerated()), id: \.element.uniqueId) { item in
                    QuietBookRow(book: item.element, status: model.status(for: item.element), isPrimary: item.offset == 0) {
                        onOpen(item.element)
                    }
                }
            }
        }
    }

    private var shelfSection: some View {
        section("Shelves") {
            if model.shelf.isEmpty {
                note(model.hasLoaded ? "No books here yet. Add a source or import a file from the Library." : "Loading your books.")
            } else {
                ForEach(model.shelf, id: \.uniqueId) { book in
                    QuietBookRow(book: book, status: model.status(for: book)) {
                        onOpen(book)
                    }
                }
            }
            if model.pager.pageCount > 1 {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) {
                        previousPageButton(expands: false)
                        pageLabel.frame(maxWidth: .infinity)
                        nextPageButton(expands: false)
                    }
                    VStack(alignment: .leading, spacing: 10) {
                        pageLabel
                        previousPageButton(expands: true)
                        nextPageButton(expands: true)
                    }
                }
            }
        }
    }

    private var pageLabel: some View {
        Text(model.pager.label(forPage: model.page))
            .font(.hearthUI(15, weight: .semibold))
            .foregroundStyle(hearth.text)
            .fixedSize()
    }

    private func previousPageButton(expands: Bool) -> some View {
        QuietActionButton(title: "Previous page", systemImage: "chevron.left", expands: expands) {
            turnPage(by: -1)
        }
        .disabled(model.page == 0)
    }

    private func nextPageButton(expands: Bool) -> some View {
        QuietActionButton(title: "Next page", systemImage: "chevron.right", expands: expands) {
            turnPage(by: 1)
        }
        .disabled(model.page >= model.pager.pageCount - 1)
    }

    private func turnPage(by delta: Int) {
        Task {
            await model.turnPage(by: delta)
            AccessibilityNotification.Announcement(model.pager.label(forPage: model.page)).post()
        }
    }

    private var calendarSection: some View {
        section("Calendar") {
            if dynamicTypeSize.isAccessibilitySize {
                ForEach(QuietCalendarMonth.recentDays(count: 7, daily: model.daily)) { day in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(day.date, format: .dateTime.weekday(.wide).month(.abbreviated).day())
                            .font(.hearthUI(16, weight: day.isToday ? .bold : .semibold))
                        Text(QuietCalendarMonth.activityText(seconds: day.seconds))
                            .font(.hearthBody)
                    }
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityElement(children: .combine)
                }
            } else {
                QuietCalendarGrid(month: QuietCalendarMonth(containing: calendarMonth, daily: model.daily), showsActivity: true)
                Text("Filled circle: time with a book that day. Square outline: today.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.text)
                    .fixedSize(horizontal: false, vertical: true)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) {
                        monthButton(title: "Previous month", systemImage: "chevron.left", delta: -1)
                        monthButton(title: "Next month", systemImage: "chevron.right", delta: 1)
                    }
                    VStack(spacing: 10) {
                        monthButton(title: "Previous month", systemImage: "chevron.left", delta: -1)
                        monthButton(title: "Next month", systemImage: "chevron.right", delta: 1)
                    }
                }
            }
        }
    }

    private func monthButton(title: String, systemImage: String, delta: Int) -> some View {
        let calendar = Calendar.current
        let target = calendar.date(byAdding: .month, value: delta, to: calendarMonth)
        let isFuture = target.map { calendar.compare($0, to: .now, toGranularity: .month) == .orderedDescending } ?? true
        return QuietActionButton(title: title, systemImage: systemImage) {
            if let target {
                calendarMonth = target
            }
        }
        .disabled(isFuture)
    }

    private var highlightsSection: some View {
        section("Highlights") {
            if model.highlights.isEmpty {
                note(model.hasLoaded ? "No highlights yet. Mark a passage while reading and it appears here." : "Loading your highlights.")
            } else {
                ForEach(model.highlights) { quote in
                    VStack(alignment: .leading, spacing: 8) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("“\(quote.annotation.text.trimmingCharacters(in: .whitespacesAndNewlines))”")
                                .font(.hearthDisplay(18, weight: .regular))
                            Text(quote.book.title)
                                .font(.hearthCaption.weight(.semibold))
                        }
                        .foregroundStyle(hearth.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityElement(children: .combine)
                        if model.preferences.idleContent != nil {
                            let isChosen = model.isIdlePassage(quote)
                            QuietActionButton(
                                title: isChosen ? "Shown on idle screen" : "Use on idle screen",
                                systemImage: isChosen ? "checkmark" : "text.quote"
                            ) {
                                model.usePassage(quote)
                            }
                            .disabled(isChosen)
                        }
                    }
                }
            }
        }
    }

    private var actionsSection: some View {
        section("Sync") {
            note(syncStatus)
            QuietActionButton(
                title: model.refreshState == .refreshing ? "Refreshing" : "Refresh now",
                systemImage: "arrow.clockwise",
                prominent: true
            ) {
                Task { await model.refresh() }
            }
            .disabled(model.refreshState == .refreshing)
            .accessibilityIdentifier("quiet-display-refresh")
            if let onOpenInbox {
                QuietActionButton(title: "Inbox", systemImage: "tray", action: onOpenInbox)
                    .accessibilityIdentifier("quiet-display-inbox")
            }
            if let onShowIdle {
                QuietActionButton(title: "Show idle screen", systemImage: "moon", action: onShowIdle)
            }
            Text("Choose highlights and the idle screen in Settings, under Appearance.")
                .font(.hearthCaption)
                .foregroundStyle(hearth.text)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private var syncStatus: String {
        var sentences: [String] = []
        switch model.refreshState {
        case .idle, .failed: break
        case .refreshing: sentences.append("Refreshing sources and progress.")
        case .finished: sentences.append("Refresh finished.")
        }
        if let date = model.lastSyncDate {
            sentences.append("Last synced \(date.formatted(date: .abbreviated, time: .shortened)).")
        } else {
            sentences.append("Not synced yet.")
        }
        if model.pendingSyncCount > 0 {
            sentences.append(
                model.pendingSyncCount == 1 ? "1 change is waiting to sync." : "\(model.pendingSyncCount) changes are waiting to sync."
            )
        }
        return sentences.joined(separator: " ")
    }
}
#endif
