import SwiftUI

struct EnveLibraryReadingGoalCard: View {
    let provider: EnveLibraryProvider
    let sourceName: String

    @Environment(\.hearth) private var hearth
    @State private var goal: EnveLibraryProvider.ReadingGoal?
    @State private var account: EnveLibraryProvider.GoalAccount?
    @State private var draft = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        Group {
            if let goal {
                JournalCard("\(goal.year.formatted(.number.grouping(.never))) reading goal") {
                    Text(sourceName)
                        .font(.hearthCaption)
                        .foregroundStyle(hearth.textSecondary)
                    if let target = goal.goalBooks {
                        Text("\(goal.completedBooks) of \(target) books finished")
                        ProgressView(value: Double(min(goal.completedBooks, target)), total: Double(target))
                            .tint(hearth.ember)
                    } else {
                        Text("Books finished this year: \(goal.completedBooks)")
                    }
                    if account != nil {
                        TextField("Books to finish this year", text: $draft)
                            .keyboardType(.numberPad)
                            .textFieldStyle(.roundedBorder)
                        HStack {
                            Button("Save goal") {
                                guard let target = Int(draft), (1...1000).contains(target) else { return }
                                Task { await save(year: goal.year, target: target) }
                            }
                            .disabled(Int(draft).map { !(1...1000).contains($0) } ?? true)
                            if account?.settings.yearlyReadingGoals[String(goal.year)] != nil {
                                Button("Clear goal", role: .destructive) { Task { await save(year: goal.year, target: nil) } }
                            }
                            Button("Cancel") { account = nil; error = nil }
                        }
                    } else {
                        Button(goal.goalBooks == nil ? "Set goal" : "Edit goal") {
                            Task { await startEditing(year: goal.year) }
                        }
                    }
                    if let error {
                        Text(error).font(.hearthCaption).foregroundStyle(hearth.statusError)
                    }
                }
                .disabled(busy)
            } else if let error {
                JournalCard(sourceName) {
                    Text(error).font(.hearthCaption).foregroundStyle(hearth.statusError)
                    Button("Retry") { Task { await load() } }
                }
            }
        }
        .task { await load() }
    }

    private func load() async {
        error = nil
        do { goal = try await provider.annualReadingGoal() }
        catch is CancellationError { return }
        catch { self.error = "Could not load your reading goal." }
    }

    private func startEditing(year: Int) async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            let account = try await provider.goalAccount()
            draft = account.settings.yearlyReadingGoals[String(year)].map(String.init) ?? ""
            self.account = account
        } catch is CancellationError {
            return
        } catch {
            self.error = "Could not load your reading goal."
        }
    }

    private func save(year: Int, target: Int?) async {
        guard !busy, let account else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            if try await provider.saveReadingGoal(year: year, target: target, account: account) {
                self.account = nil
                await load()
            } else {
                self.account = try await provider.goalAccount()
                error = "Your goal changed on another device. Save again to confirm."
            }
        } catch is CancellationError {
            return
        } catch {
            self.error = "Could not save your reading goal."
        }
    }
}
