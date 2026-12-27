#if os(iOS)
import SwiftUI

struct StorytellerCopySheet: View {
    let copy: StorytellerBookCopy
    @Environment(\.dismiss) private var dismiss
    @Environment(\.hearth) private var hearth
    @State private var destination: StorytellerBookCopy.Destination?
    @State private var includePlaces = true
    @State private var running = false
    @State private var result: String?
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            Form {
                Text(copy.source.title).font(.hearthDisplay(22))
                if let result {
                    Label(result, systemImage: "checkmark.circle")
                } else {
                    Section("Destination") {
                        ForEach(copy.destinations, id: \.id) { item in
                            Button {
                                destination = item.id
                                failure = nil
                            } label: {
                                HStack {
                                    Text(item.name)
                                    Spacer()
                                    if destination == item.id { Image(systemName: "checkmark") }
                                }
                            }
                        }
                    }
                    Section {
                        Toggle("Include reading data", isOn: $includePlaces)
                    } footer: {
                        Text("Copies the downloaded format and leaves the original in place. Progress uses your sync settings. Recent places, bookmarks, highlights and notes stay in Enve.")
                    }
                    if let failure { Text(failure).foregroundStyle(hearth.statusError) }
                    if running {
                        ProgressView("Copying…")
                    } else {
                        Button("Copy book") {
                            guard let destination else { return }
                            running = true
                            failure = nil
                            Task {
                                defer { running = false }
                                do { result = try await copy.copy(to: destination, includePlaces: includePlaces) }
                                catch { failure = error.localizedDescription }
                            }
                        }.disabled(destination == nil)
                    }
                }
            }
            .disabled(running)
            .navigationTitle("Copy to another source")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(result == nil ? "Cancel" : "Done") { dismiss() }.disabled(running)
                }
            }
        }
        .interactiveDismissDisabled(running)
        .onAppear { destination = copy.destinations.first?.id }
    }
}
#endif
