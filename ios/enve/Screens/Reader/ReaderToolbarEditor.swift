#if os(iOS)
import SwiftUI

extension ReaderDockTool {
    var title: String {
        switch self {
        case .contents: "Contents"
        case .appearance: "Appearance"
        case .search: "Search"
        case .librarian: "Librarian"
        }
    }

    var icon: String {
        switch self {
        case .contents: "list.bullet"
        case .appearance: "textformat.size"
        case .search: "magnifyingglass"
        case .librarian: "books.vertical"
        }
    }
}

struct ReaderToolbarEditor: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.dismiss) private var dismiss
    @AppStorage(ReaderToolbarOptions.key) private var options = ReaderToolbarOptions()
    @Binding var tapEdges: Bool

    private typealias Action = ReaderToolbarOptions.Action
    private typealias Layout = ReaderToolbarOptions.Layout

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    gestures
                    toolbar
                    indicators
                }
                .padding(20)
                .font(.hearthUI(15, weight: .medium))
                .foregroundStyle(hearth.text)
            }
            .background(hearth.bg)
            .navigationTitle("Reading controls")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .tint(hearth.ember)
    }

    private var gestures: some View {
        VStack(alignment: .leading, spacing: 12) {
            Overline("Reading hand")
            Picker("Reading hand", selection: Binding(get: { options.layout.hand }, set: { side in
                options.layout.reach(side)
                if side != .automatic { tapEdges = true }
            })) {
                ForEach(ReaderToolbarOptions.Hand.allCases, id: \.self) { Text($0.rawValue) }
            }
            .pickerStyle(.segmented)
            Toggle("Tap the edges", isOn: $tapEdges)
            if tapEdges {
                HStack(spacing: 3) {
                    zone("Left", \.left)
                    zone("Center", \.center)
                    zone("Right", \.right)
                }
                HStack {
                    Text("Edge width")
                    Slider(value: $options.layout.edgeWidth, in: 0.08...0.4, step: 0.01)
                        .accessibilityLabel("Edge width")
                    Text(options.layout.edgeWidth, format: .percent.precision(.fractionLength(0)))
                        .monospacedDigit()
                }
                Text("Keep one zone for Tools. Automatic mirrors the edges for right-to-left books.")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
            }
        }
    }

    private func zone(_ title: String, _ key: WritableKeyPath<Layout, Action>) -> some View {
        let current = options.layout[keyPath: key]
        return Menu {
            ForEach(Action.allCases, id: \.self) { action in
                Button {
                    var layout = options.layout
                    layout[keyPath: key] = action
                    if ![layout.left, layout.center, layout.right].contains(.tools) {
                        if key == \Layout.center { layout.left = .tools }
                        else { layout.center = .tools }
                    }
                    options.layout = layout
                } label: {
                    if current == action { Label(action.rawValue, systemImage: "checkmark") }
                    else { Text(action.rawValue) }
                }
            }
        } label: {
            VStack(spacing: 8) {
                Text(title).font(.hearthCaption).foregroundStyle(hearth.textSecondary)
                Image(systemName: current == .tools ? "ellipsis" : current == .next ? "arrow.right" : "arrow.left")
                    .frame(height: 22)
                Text(current.rawValue).font(.hearthUI(13, weight: .semibold))
            }
            .frame(maxWidth: .infinity, minHeight: 108)
            .background(current == .tools ? hearth.bgElevated : hearth.ember.opacity(0.12),
                        in: RoundedRectangle(cornerRadius: Hearth.radiusInner))
        }
        .accessibilityLabel("\(title) tap zone")
        .accessibilityValue(current.rawValue)
    }

    private var toolbar: some View {
        VStack(alignment: .leading, spacing: 8) {
            Overline("Toolbar order")
            let tools = options.layout.orderedTools
            ForEach(Array(tools.enumerated()), id: \.element) { index, tool in
                HStack {
                    Label(tool.title, systemImage: tool.icon)
                    Spacer()
                    Button {
                        var order = tools
                        order.swapAt(index, index - 1)
                        options.layout.order = order
                    } label: {
                        Image(systemName: "arrow.up").frame(width: 44, height: 44)
                    }
                    .disabled(index == 0)
                    .accessibilityLabel("Move \(tool.title) earlier")
                    Button {
                        var order = tools
                        order.swapAt(index, index + 1)
                        options.layout.order = order
                    } label: {
                        Image(systemName: "arrow.down").frame(width: 44, height: 44)
                    }
                    .disabled(index + 1 == tools.count)
                    .accessibilityLabel("Move \(tool.title) later")
                    let hidden = options.layout.hidden.contains(tool)
                    Button {
                        if hidden { options.layout.hidden.removeAll { $0 == tool } }
                        else { options.layout.hidden.append(tool) }
                    } label: {
                        Image(systemName: hidden ? "eye.slash" : "eye").frame(width: 44, height: 44)
                    }
                    .accessibilityLabel("\(hidden ? "Show" : "Hide") \(tool.title)")
                }
            }
            Text("Hidden tools stay in More when available for this book.")
                .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            HStack {
                Text("Toolbar opacity")
                Slider(value: $options.layout.opacity, in: 0.45...1)
                    .accessibilityLabel("Toolbar opacity")
            }
        }
    }

    private var indicators: some View {
        VStack(alignment: .leading, spacing: 14) {
            Overline("On the page")
            Toggle("Distraction-free reading", isOn: $options.layout.quiet)
            Toggle("Thin progress line", isOn: $options.layout.minimalProgress)
            Toggle("Paper edge shadow", isOn: $options.layout.edgeShadow)
            Toggle("Use printed page labels when available", isOn: $options.layout.showPrintedPages)
            HStack {
                Text("Page indicator")
                Spacer()
                Picker("Page indicator", selection: $options.layout.indicator) {
                    ForEach(ReaderToolbarOptions.Indicator.allCases, id: \.self) { Text($0.rawValue) }
                }.labelsHidden()
            }
            if options.layout.quiet {
                Text("Pages open without overlays. Tap the Tools zone to bring the controls back.")
                    .font(.hearthCaption).foregroundStyle(hearth.textSecondary)
            }
        }
    }
}
#endif
