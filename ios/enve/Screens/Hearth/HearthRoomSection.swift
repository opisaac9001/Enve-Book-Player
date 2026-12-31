#if os(iOS)
import SwiftUI

struct HearthRoomSection<MenuItems: View>: View {
    let session: ProfileSession
    let desk: [Book]
    let arrivals: [Book]
    let goal: ReadingGoalProgress?
    let width: CGFloat
    @ViewBuilder let menu: (Book) -> MenuItems

    @Environment(EnveEngine.self) private var engine
    @Environment(\.scenePhase) private var scenePhase

    @State private var finished: [Book] = []
    @State private var passage: HearthRoomPassage?
    @State private var milestone: HearthRoomMilestone?
    @State private var sheet: HearthRoomSheet?
    @State private var showsEditor = false
    @State private var showsAppearance = false

    private var store: HearthRoomStore { session.hearthRoom }
    private var timer: HearthFocusTimer { session.focusTimer }
    private var account: HearthRoomAccount? { session.hearthRoomAccount(for: store.device.syncConnectionID) }

    private var rows: HearthRoomRows {
        HearthRoomRows(desk: desk, arrivals: arrivals, finished: finished)
    }

    private var shelvesToken: String {
        HearthRoomRows(desk: desk, arrivals: arrivals).token
    }

    private var status: HearthRoomStatus {
        HearthRoomStatus(
            queueCount: engine.playback.queue.entries.count,
            goal: goal,
            milestone: milestone,
            passage: passage,
            offersInbox: !session.hearthRoomConnections.isEmpty
        )
    }

    private var passageKey: String {
        let reference = store.device.passage
        return [reference?.bookStableId ?? "", reference?.annotationId ?? "", shelvesToken].joined(separator: "\n")
    }

    private var milestoneKey: String {
        [store.device.trophyID ?? "", String(goal?.completedMinutes ?? -1), shelvesToken].joined(separator: "\n")
    }

    private var syncKey: String {
        [
            store.device.syncConnectionID?.uuidString ?? "",
            String(scenePhase == .active),
            String(store.status == .pending),
        ].joined(separator: "|")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let account, store.conflict != nil {
                HearthRoomConflictCard(store: store, account: account)
                    .padding(.horizontal, 24)
            }
            HearthRoomView(
                room: store.room,
                device: store.device,
                rows: rows,
                width: width,
                status: status,
                timer: timer,
                onAction: handle,
                menu: menu
            )
        }
        .task(id: shelvesToken) {
            let books = await HearthRoomRows.recentlyFinished(session: session)
            guard !Task.isCancelled else { return }
            finished = books
        }
        .task(id: passageKey) {
            guard let reference = store.device.passage else {
                passage = nil
                return
            }
            let verified = await HearthRoomPassage.verified(reference, session: session)
            guard !Task.isCancelled else { return }
            passage = verified
        }
        .task(id: milestoneKey) {
            guard let id = store.device.trophyID else {
                milestone = nil
                return
            }
            let earned = await HearthRoomMilestones.load(session: session, goal: goal)
            guard !Task.isCancelled else { return }
            milestone = earned.first { $0.id == id }
        }
        .task(id: syncKey) {
            guard scenePhase == .active, let account else { return }
            await store.synchronize(with: account)
        }
        .task(id: timer.phase) {
            if case .running(let endsAt) = timer.phase {
                try? await Task.sleep(for: .seconds(max(0, endsAt.timeIntervalSinceNow) + 0.2))
                guard !Task.isCancelled else { return }
                timer.settle()
                if timer.phase == .idle {
                    PlatformHaptics.impact(.medium)
                }
                return
            }
            guard timer.phase == .idle, timer.lastSitting != nil else { return }
            let sessions = await session.historyStore.loadReadingSessions() + session.historyStore.loadListeningSessions()
            guard !Task.isCancelled else { return }
            timer.credit(sessions: sessions)
        }
        .sheet(item: $sheet) { sheet in
            sheetContent(sheet)
                .enveEnvironment(session: session)
                .hearthPresentationBackground()
        }
        .fullScreenCover(isPresented: $showsEditor) {
            HearthRoomEditor(session: session, rows: rows)
                .enveEnvironment(session: session)
        }
        .navigationDestination(isPresented: $showsAppearance) {
            AppearanceScreen(profileSession: session)
        }
    }

    @ViewBuilder
    private func sheetContent(_ sheet: HearthRoomSheet) -> some View {
        switch sheet {
        case .inbox:
            ReaderDeliveryInbox(session: session)
        case .stack: HearthRoomStackSheet()
        case .timer: HearthRoomTimerSheet(session: session)
        case .day: HearthRoomDaySheet(session: session)
        case .goal: HearthRoomGoalSheet(goal: goal)
        case .trophy: HearthRoomTrophySheet(session: session, goal: goal)
        case .passage: HearthRoomPassageSheet(session: session, framed: passage)
        }
    }

    private func handle(_ action: HearthRoomAction) {
        switch action {
        case .appearance:
            showsAppearance = true
        case .customize:
            showsEditor = true
        case .object(let object):
            switch object {
            case .lamp:
                store.cycleLighting()
                PlatformHaptics.selection()
            case .stack: sheet = .stack
            case .hourglass: sheet = .timer
            case .calendar: sheet = .day
            case .plant: sheet = .goal
            case .trophy: sheet = .trophy
            case .quote: sheet = .passage
            case .envelope: sheet = .inbox
            }
        }
    }
}
#endif
