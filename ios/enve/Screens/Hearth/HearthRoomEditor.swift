#if os(iOS)
import SwiftUI

struct HearthRoomEditor: View {
    let session: ProfileSession
    let rows: HearthRoomRows

    @Environment(EnveEngine.self) private var engine
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @State private var room: HearthRoom
    @State private var device: HearthRoomDevicePreferences
    @State private var selected: HearthRoom.Object?
    @State private var dropTarget: HearthRoom.Placement?
    @FocusState private var boardFocused: Bool

    private typealias Placement = HearthRoom.Placement

    init(session: ProfileSession, rows: HearthRoomRows) {
        self.session = session
        self.rows = rows
        var device = session.hearthRoom.device
        // A connection that was removed or signed out can no longer hold the room.
        if let id = device.syncConnectionID, !session.hearthRoomConnections.contains(where: { $0.id == id }) {
            device.syncConnectionID = nil
        }
        _room = State(initialValue: session.hearthRoom.room)
        _device = State(initialValue: device)
    }

    private var store: HearthRoomStore { session.hearthRoom }
    private var hiddenPlacement: Placement { Placement(row: .desk, side: .hidden) }

    var body: some View {
        NavigationStack {
            GeometryReader { geo in
                ScrollView {
                    VStack(alignment: .leading, spacing: 28) {
                        preview(width: HearthAdaptive.contentWidth(for: geo.size.width, maximum: HearthAdaptive.wideReadableWidth))
                        VStack(alignment: .leading, spacing: 28) {
                            displaySection
                            looksSection
                            placementSection(width: geo.size.width)
                            deviceSection
                            accountSection
                            resetSection
                        }
                        .padding(.horizontal, 24)
                    }
                    .hearthReadableFrame(width: geo.size.width, maximum: HearthAdaptive.wideReadableWidth)
                    .padding(.vertical, 16)
                }
                .scrollIndicators(.hidden)
            }
            .background(HearthBackground())
            .navigationTitle("Reading room")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("hearth-room-editor-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") { apply() }
                        .fontWeight(.semibold)
                        .accessibilityIdentifier("hearth-room-editor-apply")
                }
            }
        }
        .tint(hearth.ember)
        // An account copy adopted while the editor is open becomes the draft's base, unless the draft already differs.
        .onChange(of: store.room) { old, new in
            if room == old { room = new }
        }
        .accessibilityIdentifier("hearth-room-editor")
    }

    private func preview(width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Overline("Preview")
                .padding(.horizontal, 24)
            HearthRoomView(
                room: room,
                device: device,
                rows: rows,
                width: width,
                status: HearthRoomStatus(queueCount: engine.playback.queue.entries.count),
                isPreview: true,
                timer: session.focusTimer,
                onAction: { _ in }
            ) { _ in
                EmptyView()
            }
            .allowsHitTesting(false)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Room preview")
            .accessibilityValue(HearthRoomSummary.line(for: room))
        }
    }

    private var displaySection: some View {
        section("On Hearth") {
            SourcesCard {
                ForEach(HearthRoomDevicePreferences.Display.allCases, id: \.self) { display in
                    choiceRow(display.title, isSelected: device.display == display) {
                        device.display = display
                    }
                    .accessibilityIdentifier("hearth-room-display-\(display.rawValue)")
                }
            }
            note("Replacing swaps Continue Reading, Continue Listening and Recently Added for the room. Every other shelf stays where it is.")
        }
    }

    private var looksSection: some View {
        section("Look") {
            chips("Shelves", HearthRoom.Shelves.allCases, title: \.title, selection: $room.shelves)
            chips("Bindings", HearthRoom.Material.allCases, title: \.title, selection: $room.material)
            chips("Season", HearthRoom.Season.allCases, title: \.title, selection: $room.season)
            chips("Objects", HearthRoom.Ornament.allCases, title: \.title, selection: $room.ornament)
            note("Desk tools keeps every action within reach, even with no objects out.")
        }
    }

    private func placementSection(width: CGFloat) -> some View {
        section("Where things sit") {
            board
            note(
                selected.map { "\($0.title) is picked up. Tap an end of a shelf to set it down, or Put away to hide it." }
                    ?? "Drag an object to either end of a shelf, or tap it and then tap where it goes. With a keyboard, Space picks the next object, arrows move it and Delete puts it away."
            )
            if HearthRoomLayout.collapses(width: width, dynamicTypeSize: dynamicTypeSize) {
                note("At this width or text size the objects gather in a Desk tools strip above the shelves.")
            }
            SourcesCard {
                ForEach(HearthRoom.Object.available) { object in
                    placementPicker(object)
                }
            }
        }
    }

    private var board: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(Placement.Row.allCases) { row in
                HStack(alignment: .bottom, spacing: 10) {
                    slot(Placement(row: row, side: .left))
                    VStack(spacing: 6) {
                        Text(row.title)
                            .font(.hearthUI(12, weight: .medium))
                            .foregroundStyle(hearth.textSecondary)
                            .multilineTextAlignment(.center)
                        HearthRoomShelfBoard(style: room.shelves)
                    }
                    .frame(maxWidth: .infinity)
                    slot(Placement(row: row, side: .right))
                }
            }
            slot(hiddenPlacement)
        }
        .padding(14)
        .background(hearth.bgElevated, in: RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous))
        .hearthOutlined(RoundedRectangle(cornerRadius: Hearth.radiusCard, style: .continuous), raised: boardFocused)
        .focusable()
        .focused($boardFocused)
        .onKeyPress { press in
            handleKey(press.key)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Placement board")
    }

    private func slot(_ placement: Placement) -> some View {
        let objects = HearthRoom.Object.available.filter { placement.matches(room.placement[$0]) }
        let isHidden = placement.side == .hidden
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        return HStack(spacing: 2) {
            if isHidden {
                Label("Put away", systemImage: "archivebox")
                    .font(.hearthUI(12, weight: .medium))
                    .foregroundStyle(hearth.textTertiary)
                    .padding(.leading, 8)
            }
            ForEach(objects) { object in
                objectToken(object)
            }
            if isHidden {
                Spacer(minLength: 0)
            }
        }
        .frame(minWidth: 52, maxWidth: isHidden ? .infinity : nil, minHeight: 52)
        .padding(.horizontal, 2)
        .background {
            shape
                .fill(dropTarget == placement ? hearth.emberSoft : hearth.bgSunken)
                .overlay {
                    shape.strokeBorder(
                        selected == nil ? hearth.hairline : hearth.ember,
                        style: StrokeStyle(lineWidth: 1, dash: [4, 3])
                    )
                }
        }
        .contentShape(shape)
        .onTapGesture {
            guard let selected else { return }
            move(selected, to: placement)
            self.selected = nil
        }
        .dropDestination(for: String.self) { payload, _ in
            dropTarget = nil
            // Any text can be dropped here, so only a single known object identifier moves.
            guard payload.count == 1,
                let object = HearthRoom.Object(rawValue: payload[0]),
                HearthRoom.Object.available.contains(object)
            else { return false }
            move(object, to: placement)
            selected = nil
            return true
        } isTargeted: { isTargeted in
            if isTargeted {
                dropTarget = placement
            } else if dropTarget == placement {
                dropTarget = nil
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(placement.title)
        .accessibilityAddTraits(selected == nil ? [] : .isButton)
        .accessibilityHint(selected.map { "Sets the \($0.title.lowercased()) down here" } ?? "")
    }

    private func objectToken(_ object: HearthRoom.Object) -> some View {
        let isSelected = selected == object
        return Button {
            selected = isSelected ? nil : object
            PlatformHaptics.selection()
        } label: {
            Image(systemName: object.systemImage)
                .font(.hearthUI(18, weight: .medium))
                .foregroundStyle(isSelected ? hearth.readableOnEmber : hearth.ember)
                .frame(width: 44, height: 44)
                .background(isSelected ? hearth.ember : .clear, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(PressableStyle())
        .draggable(object.rawValue) {
            Label(object.title, systemImage: object.systemImage)
                .font(.hearthBody)
                .foregroundStyle(hearth.text)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(hearth.bgElevated, in: Capsule())
        }
        .accessibilityLabel(object.title)
        .accessibilityValue(room.placement[object].title)
        .accessibilityHint(isSelected ? "Picked up. Choose where it goes." : "Picks it up to move")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("hearth-room-place-\(object.rawValue)")
    }

    private func placementPicker(_ object: HearthRoom.Object) -> some View {
        let selection = Binding<Placement> {
            Placement.choices.first { $0.matches(room.placement[object]) } ?? hiddenPlacement
        } set: { choice in
            move(object, to: choice)
        }
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            HStack(spacing: 12) {
                Image(systemName: object.systemImage)
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 24)
                    .accessibilityHidden(true)
                Text(object.title)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                Spacer(minLength: 0)
            }
            .accessibilityHidden(true)
            Picker(object.title, selection: selection) {
                ForEach(Placement.choices, id: \.self) { choice in
                    Text(choice.title).tag(choice)
                }
            }
            .labelsHidden()
            .tint(hearth.ember)
            .accessibilityLabel("\(object.title) position")
            .accessibilityIdentifier("hearth-room-position-\(object.rawValue)")
        }
    }

    private var deviceSection: some View {
        section("On this device") {
            chips("Lighting", HearthRoomDevicePreferences.Lighting.allCases, title: \.title, selection: $device.lighting)
            chips("Size", HearthRoomDevicePreferences.Size.allCases, title: \.title, selection: $device.size)
            SourcesCard {
                toggle("Glow and light effects", systemImage: "sparkles", isOn: $device.effects)
                toggle("Hold still", systemImage: "pause.circle", isOn: $device.stillness)
                toggle("Hide titles and passages", systemImage: "eye.slash", isOn: $device.privacy)
            }
            note("Lighting, size, effects, privacy and motion never leave this device. Neither do your framed passage and chosen milestone.")
        }
    }

    @ViewBuilder
    private var accountSection: some View {
        let connections = session.hearthRoomConnections
        section("Account") {
            if connections.isEmpty {
                note("Your room is kept on this device. Sign in to an Enve Library server, with server sync on for this profile, to keep it on your account too.")
            } else {
                SourcesCard {
                    choiceRow("This device only", isSelected: device.syncConnectionID == nil) {
                        device.syncConnectionID = nil
                    }
                    ForEach(connections) { connection in
                        choiceRow(connection.name, isSelected: device.syncConnectionID == connection.id) {
                            device.syncConnectionID = connection.id
                        }
                    }
                }
                .accessibilityIdentifier("hearth-room-account")
                note(accountStatus(connections))
                if device.syncConnectionID == store.device.syncConnectionID,
                    let account = session.hearthRoomAccount(for: store.device.syncConnectionID)
                {
                    HearthRoomConflictCard(store: store, account: account)
                }
            }
        }
    }

    private var resetSection: some View {
        section("Start over") {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { resetButtons }
                VStack(alignment: .leading, spacing: 10) { resetButtons }
            }
            note("Both change only this draft until you apply it.")
        }
    }

    @ViewBuilder
    private var resetButtons: some View {
        QuietButton(title: "Reset", systemImage: "arrow.counterclockwise") {
            room = room.resetToStandard()
            device = device.resetToStandard()
            selected = nil
        }
        .accessibilityIdentifier("hearth-room-editor-reset")
        QuietButton(title: "Clear decorations", systemImage: "wand.and.stars.inverse") {
            room = room.clearingDecorations()
            selected = nil
        }
        .accessibilityIdentifier("hearth-room-editor-clear")
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline(title)
                .accessibilityAddTraits(.isHeader)
            content()
        }
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.textTertiary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func chips<Value: Hashable>(
        _ title: String, _ values: [Value], title label: KeyPath<Value, String>, selection: Binding<Value>
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.hearthUI(13, weight: .semibold))
                .foregroundStyle(hearth.textSecondary)
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(values, id: \.self) { value in
                        HearthChip(title: value[keyPath: label], isSelected: selection.wrappedValue == value) {
                            selection.wrappedValue = value
                            PlatformHaptics.selection()
                        }
                        .accessibilityAddTraits(selection.wrappedValue == value ? .isSelected : [])
                    }
                }
            }
            .scrollIndicators(.hidden)
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(title)
    }

    private func choiceRow(_ title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: isSelected ? "largecircle.fill.circle" : "circle")
                    .foregroundStyle(isSelected ? hearth.ember : hearth.textTertiary)
                    .frame(minWidth: 24)
                    .accessibilityHidden(true)
                Text(title)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableStyle())
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private func toggle(_ title: String, systemImage: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            HStack(spacing: 12) {
                Image(systemName: systemImage)
                    .foregroundStyle(hearth.ember)
                    .frame(minWidth: 24)
                    .accessibilityHidden(true)
                Text(title)
                    .font(.hearthBody)
                    .foregroundStyle(hearth.text)
            }
        }
        .tint(hearth.ember)
    }

    private func accountStatus(_ connections: [ServerConnection]) -> String {
        guard let id = device.syncConnectionID, let name = connections.first(where: { $0.id == id })?.name else {
            return "Your room is kept on this device only."
        }
        guard id == store.device.syncConnectionID else {
            return "The room starts syncing with \(name) when you apply."
        }
        switch store.status {
        case .local, .synced:
            return "Up to date with \(name). Lighting, size, effects, privacy and motion stay on this device."
        case .pending:
            return store.conflict == nil
                ? "Changes are waiting to be sent to \(name)."
                : "\(name) has a different version. Choose which one to keep."
        case .unsupported:
            return "\(name) does not offer room settings yet. Your room stays on this device."
        case .failed:
            return "Couldn't reach \(name). Your room is safe here and is sent the next time Hearth opens."
        }
    }

    private func move(_ object: HearthRoom.Object, to placement: Placement) {
        var updated = placement
        // A hidden object keeps its last row on the wire, so it returns to the same shelf.
        if placement.side == .hidden {
            updated.row = room.placement[object].row
        }
        room.placement[object] = updated
    }

    private func handleKey(_ key: KeyEquivalent) -> KeyPress.Result {
        let objects = HearthRoom.Object.available
        if key == .space {
            let next = selected.flatMap { objects.firstIndex(of: $0) }.map { ($0 + 1) % objects.count } ?? 0
            selected = objects[next]
            return .handled
        }
        guard let selected else { return .ignored }
        var placement = room.placement[selected]
        let shelves = Placement.Row.allCases
        switch key {
        case .leftArrow:
            placement.side = .left
        case .rightArrow:
            placement.side = .right
        case .upArrow, .downArrow:
            let index = shelves.firstIndex(of: placement.row) ?? 0
            placement.row = shelves[min(max(index + (key == .upArrow ? -1 : 1), 0), shelves.count - 1)]
            if placement.side == .hidden { placement.side = .left }
        case .delete, .deleteForward:
            placement.side = .hidden
        case .escape:
            self.selected = nil
            return .handled
        default:
            return .ignored
        }
        room.placement[selected] = placement
        return .handled
    }

    private func apply() {
        // Fields only the web editor owns always come from the stored copy, never from an older draft.
        store.apply(room: room.adoptingWebOnlyFields(from: store.room), device: device)
        if let account = session.hearthRoomAccount(for: device.syncConnectionID) {
            Task { await store.synchronize(with: account) }
        }
        PlatformHaptics.impact(.light)
        dismiss()
    }
}
#endif
