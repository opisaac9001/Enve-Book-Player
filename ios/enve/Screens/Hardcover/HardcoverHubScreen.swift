import SwiftUI

struct HardcoverHubScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.mantelInset) private var mantelInset
    @Environment(\.scenePhase) private var scenePhase

    @State private var username: String?
    @State private var goal: HardcoverReadingGoalLegacy?
    @State private var feed: [HardcoverFeedActivity] = []
    @State private var lists: [HardcoverUserList] = []
    @State private var connectionError: String?
    @State private var goalError: String?
    @State private var feedError: String?
    @State private var listsError: String?
    @State private var loaded = false

    private var isConnected: Bool { SettingsManager.shared.hardcoverApiKey != nil }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                HardcoverScreenHeader(
                    overline: "Your reading circle",
                    title: "Hardcover",
                    line: username.map { "@\($0)" }
                )

                if !isConnected {
                    invitation
                    compareCard
                } else {
                    if let connectionError {
                        errorLine(connectionError)
                    }

                    if !loaded {
                        HardcoverLoading(line: "Calling on Hardcover.")
                    } else {
                        if let goal {
                            goalCard(goal)
                        } else if let goalError {
                            errorLine("Reading goal: \(goalError)")
                        }
                        if let feedError { errorLine("Activity: \(feedError)") }
                        circleSection
                        if let listsError { errorLine("Lists: \(listsError)") }
                        if !lists.isEmpty {
                            listsSection
                        }
                        compareCard
                        doorways
                    }
                }
            }
            .padding(.top, 8)
            .padding(.bottom, mantelInset + 16)
        }
        .scrollIndicators(.hidden)
        .background(HearthBackground())
        .toolbar(.hidden, for: .navigationBar)
        .hearthInteractiveBack()
        .task { await hardcoverLoadHub() }
        .refreshable { await hardcoverLoadHub() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { startAutomaticComparison() }
        }
    }

    // Opt-in only; the coordinator throttles itself and never blocks the Hub from loading.
    private func startAutomaticComparison() {
        Task { await HardcoverReconciliationCoordinator.shared.automaticPass() }
    }

    private var compareCard: some View {
        NavigationLink {
            HardcoverReconciliationScreen()
        } label: {
            HardcoverCard {
                HStack(alignment: .firstTextBaseline) {
                    Overline("Compare libraries")
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.hearthUI(11, weight: .semibold))
                        .foregroundStyle(hearth.textTertiary)
                }
                HStack(spacing: 12) {
                    Image(systemName: "arrow.left.arrow.right")
                        .font(.hearthUI(20, weight: .medium))
                        .foregroundStyle(hearth.ember)
                    Text(isConnected
                        ? "See where Enve and Hardcover disagree on shelves, ratings and progress, then choose what to keep."
                        : "Connect Hardcover to preview differences with your Enve library.")
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .multilineTextAlignment(.leading)
                }
            }
        }
        .buttonStyle(PressableStyle())
        .accessibilityIdentifier("hardcover.compare")
        .padding(.horizontal, 24)
    }

    private var invitation: some View {
        VStack(spacing: 24) {
            ZStack {
                EmberGlow(tint: hearth.ember, isBreathing: true, intensity: 0.5)
                    .frame(height: 160)
                Image(systemName: "book.closed.fill")
                    .font(.hearthUI(40))
                    .foregroundStyle(hearth.ember)
            }

            VStack(spacing: 10) {
                Text("Reading is better in company.")
                    .font(.hearthDisplay(24, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.center)
                Text(
                    "Hardcover keeps your goals, your lists, and your friends' evenings. Connect it once and your finished books find their way there."
                )
                .font(.hearthBody)
                .foregroundStyle(hearth.textSecondary)
                .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 16)

            NavigationLink {
                HardcoverScreen()
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "link")
                        .font(.hearthUI(15, weight: .semibold))
                    Text("Connect Hardcover")
                        .font(.hearthUI(16, weight: .semibold))
                }
                .foregroundStyle(hearth.onEmber)
                .padding(.horizontal, 24)
                .padding(.vertical, 14)
                .background(hearth.ember, in: Capsule())
            }
            .buttonStyle(PressableStyle())
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.top, 24)
    }

    private func errorLine(_ message: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle")
                .font(.hearthUI(12))
            Text(message)
                .font(.hearthCaption)
        }
        .foregroundStyle(hearth.statusWarn)
        .padding(.horizontal, 24)
    }

    private func goalCard(_ goal: HardcoverReadingGoalLegacy) -> some View {
        NavigationLink {
            HardcoverGoalScreen()
        } label: {
            HardcoverCard {
                HStack(alignment: .firstTextBaseline) {
                    Overline("\(goal.year) reading goal")
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.hearthUI(11, weight: .semibold))
                        .foregroundStyle(hearth.textTertiary)
                }
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("\(goal.current)")
                        .font(.hearthDisplay(36))
                        .foregroundStyle(hearth.text)
                    Text("of \(goal.target) books")
                        .font(.hearthUI(15))
                        .foregroundStyle(hearth.textSecondary)
                }
                Ribbon(progress: goal.progress, tint: hearth.ember)
                Text(hardcoverGoalLine(goal))
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
        }
        .buttonStyle(PressableStyle())
        .padding(.horizontal, 24)
    }

    private func hardcoverGoalLine(_ goal: HardcoverReadingGoalLegacy) -> String {
        let remaining = goal.target - goal.current
        if remaining <= 0 { return "Done, with the year still going." }
        return remaining == 1 ? "One book to go." : "\(remaining) books to go."
    }

    private var circleSection: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .firstTextBaseline) {
                Overline("The circle")
                Spacer()
                NavigationLink {
                    HardcoverActivityScreen()
                } label: {
                    Text("See all")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                }
            }
            .padding(.horizontal, 24)

            if feed.isEmpty {
                Text("Your circle is quiet for now. Follow readers on Hardcover and their evenings appear here.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .padding(.horizontal, 24)
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(feed.prefix(3)) { activity in
                        HardcoverActivityRow(activity: activity)
                        if activity.id != feed.prefix(3).last?.id {
                            Rectangle().fill(hearth.hairline).frame(height: 1)
                        }
                    }
                }
                .padding(.horizontal, 24)
            }
        }
    }

    private var listsSection: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .firstTextBaseline) {
                Overline("Your lists")
                Spacer()
                NavigationLink {
                    HardcoverListsScreen()
                } label: {
                    Text("See all")
                        .font(.hearthUI(13, weight: .medium))
                        .foregroundStyle(hearth.ember)
                }
            }
            .padding(.horizontal, 24)

            VStack(alignment: .leading, spacing: 0) {
                ForEach(lists.prefix(3)) { list in
                    NavigationLink {
                        HardcoverListBooksScreen(list: list)
                    } label: {
                        HardcoverListRow(list: list)
                    }
                    .buttonStyle(PressableStyle())
                    if list.id != lists.prefix(3).last?.id {
                        Rectangle().fill(hearth.hairline).frame(height: 1)
                    }
                }
            }
            .padding(.horizontal, 24)
        }
    }

    private var doorways: some View {
        VStack(alignment: .leading, spacing: 14) {
            ShelfHeader(title: "Rooms")
            VStack(spacing: 1) {
                hardcoverDoorway(glyph: "books.vertical", title: "Your shelf there", line: "Reading, wanting, finished") {
                    HardcoverShelfScreen()
                }
                hardcoverDoorway(glyph: "chart.line.uptrend.xyaxis", title: "Trending", line: "What readers are picking up") {
                    HardcoverTrendingScreen()
                }
                hardcoverDoorway(glyph: "magnifyingglass", title: "Search", line: "Books and readers on Hardcover") {
                    HardcoverSearchScreen()
                }
                hardcoverDoorway(glyph: "person.2", title: "Friends", line: "Following and followers") {
                    HardcoverFriendsScreen()
                }
                hardcoverDoorway(glyph: "clock", title: "History", line: "Everything you finished") {
                    HardcoverHistoryScreen()
                }
                hardcoverDoorway(glyph: "link", title: "Linked books", line: "Pairs that share their progress") {
                    HardcoverLinkScreen()
                }
                hardcoverDoorway(glyph: "person.circle", title: "Profile", line: "Your page and your numbers") {
                    HardcoverProfileScreen()
                }
                hardcoverDoorway(glyph: "key", title: "Connection", line: "Disconnect or update your API key") {
                    HardcoverScreen()
                }
            }
            .background {
                RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                    .fill(hearth.bgElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous)
                            .strokeBorder(hearth.hairline, lineWidth: 1)
                    }
            }
            .clipShape(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
            .padding(.horizontal, 24)
        }
    }

    private func hardcoverDoorway<Destination: View>(
        glyph: String,
        title: String,
        line: String,
        @ViewBuilder destination: @escaping () -> Destination
    ) -> some View {
        NavigationLink {
            destination()
        } label: {
            HStack(spacing: 14) {
                Image(systemName: glyph)
                    .font(.hearthUI(16, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 26)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.hearthUI(15, weight: .medium))
                        .foregroundStyle(hearth.text)
                    Text(line)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textTertiary)
                }
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.hearthUI(11, weight: .semibold))
                    .foregroundStyle(hearth.textTertiary)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 13)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
    }

    private func hardcoverLoadHub() async {
        guard isConnected else { return }
        startAutomaticComparison()
        connectionError = nil
        goalError = nil
        feedError = nil
        listsError = nil

        do {
            username = try await HardcoverService.shared.getCurrentUser().username
        } catch {
            connectionError = error.localizedDescription
        }

        do { goal = try await HardcoverService.shared.getReadingGoal() }
        catch { goal = nil; goalError = error.localizedDescription }
        do { feed = try await HardcoverService.shared.getActivityFeed(limit: 10) }
        catch { feed = []; feedError = error.localizedDescription }
        do { lists = try await HardcoverService.shared.getUserLists() }
        catch { lists = []; listsError = error.localizedDescription }
        loaded = true
    }
}

struct HardcoverListRow: View {
    let list: HardcoverUserList

    @Environment(\.hearth) private var hearth

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: list.isPublic ? "globe" : "lock")
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.ember)
                .frame(width: 26)
            VStack(alignment: .leading, spacing: 3) {
                Text(list.name)
                    .font(.hearthDisplay(16, weight: .semibold))
                    .foregroundStyle(hearth.text)
                    .lineLimit(1)
                if let description = list.description, !description.isEmpty {
                    Text(description)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                        .lineLimit(1)
                }
                Text(hardcoverCountLine)
                    .font(.hearthUI(11))
                    .foregroundStyle(hearth.textTertiary)
            }
            Spacer()
            Image(systemName: "chevron.right")
                .font(.hearthUI(11, weight: .semibold))
                .foregroundStyle(hearth.textTertiary)
        }
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }

    private var hardcoverCountLine: String {
        let count = list.booksCount == 1 ? "1 book" : "\(list.booksCount) books"
        return "\(count) · \(list.isPublic ? "Public" : "Private")"
    }
}
