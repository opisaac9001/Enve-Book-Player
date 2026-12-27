#if os(iOS)
@preconcurrency import ReadiumShared
import SwiftUI

struct ReaderVoiceNotesPanel: View {
    @ObservedObject var model: ClassicReaderModel
    let profileSession: ProfileSession
    let recorder: ReaderVoiceRecorder
    let onSaved: ([ReaderVoiceNote]) -> Void

    @Environment(\.hearth) private var hearth
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var anchor: Anchor?
    @State private var saveFailed = false

    private struct Anchor {
        let locatorJSON: String
        let excerpt: String?
        let chapterTitle: String?
        let progress: Double?
        let narration: ReaderVoiceNoteAnchor
    }

    private var store: ReaderVoiceNoteStore { ReaderVoiceNoteStore(profileStorage: profileSession.storage) }
    private var bookID: String { model.book.stableId }
    private var isCapturing: Bool {
        recorder.phase == .recording || recorder.phase == .reviewing || recorder.phase == .requesting
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            header
            if recorder.phase == .recording || recorder.phase == .reviewing {
                capture
            }
            if recorder.phase == .denied {
                status("Microphone access is off. Allow it in Settings to record voice notes.")
            } else if recorder.phase == .failed || saveFailed {
                status("Couldn’t record this voice note.")
            }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 4)
        .interactiveDismissDisabled(isCapturing)
    }

    private var header: some View {
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 1) {
                Text("Your voice note")
                    .font(.hearthUI(13, weight: .medium))
                    .foregroundStyle(hearth.textSecondary)
                Text(narrationHint)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
                    .lineLimit(2)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button(action: startRecording) {
                Image(systemName: "mic.fill")
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.ember)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(PressableStyle())
            .disabled(isCapturing || currentLocator == nil)
            .accessibilityLabel(model.pendingSelection == nil ? "Record a voice note here" : "Record a voice note on the selected passage")
            .accessibilityHint(narrationHint)
        }
    }

    private var capture: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let excerpt = anchor?.excerpt {
                Text("“\(excerpt)”")
                    .font(.hearthDisplay(14, weight: .regular))
                    .foregroundStyle(hearth.textSecondary)
                    .lineLimit(2)
            }
            HStack(spacing: 12) {
                Image(systemName: recorder.phase == .recording ? "record.circle" : "waveform")
                    .foregroundStyle(recorder.phase == .recording ? hearth.statusError : hearth.textTertiary)
                    .accessibilityHidden(true)
                Text(PlaybackTime.clock(recorder.elapsed))
                    .font(.hearthUI(15, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(hearth.text)
                    .accessibilityLabel(recorder.phase == .recording
                        ? "Recording, \(PlaybackTime.clock(recorder.elapsed))"
                        : "Recorded \(PlaybackTime.clock(recorder.elapsed))")
                HStack(spacing: 2) {
                    ForEach(Array(recorder.levels.enumerated()), id: \.offset) { _, level in
                        Capsule()
                            .fill(hearth.ember)
                            .frame(width: 3, height: 4 + CGFloat(level) * 22)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)
                .animation(reduceMotion ? nil : .linear(duration: 0.08), value: recorder.levels)
                .accessibilityHidden(true)
            }
            if let time = anchor?.narration.narrationTime {
                Text("Linked to the narration at \(PlaybackTime.clock(time))")
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textTertiary)
            }
            HStack(spacing: 10) {
                if recorder.phase == .recording {
                    Spacer()
                    EmberButton(title: "Stop") { recorder.stop() }
                } else {
                    QuietButton(title: "Discard", systemImage: "trash") {
                        recorder.conclude()
                        anchor = nil
                    }
                    Spacer()
                    EmberButton(title: "Save") { save() }
                }
            }
        }
        .padding(12)
        .background {
            RoundedRectangle(cornerRadius: 12).strokeBorder(hearth.hairline, lineWidth: 1)
        }
    }

    private func status(_ text: String) -> some View {
        Text(text)
            .font(.hearthCaption)
            .foregroundStyle(hearth.statusError)
    }

    private var currentLocator: String? {
        model.pendingSelection?.locatorJSON ?? model.lastKnownLocatorJSON
    }

    private var narrationHint: String {
        let controller = profileSession.playback.composition.controller
        guard controller.isPlaying else { return "Recorded in your voice, separate from narrator clips." }
        return "The audiobook pauses while you record and resumes after."
    }

    private func startRecording() {
        guard let locator = currentLocator else { return }
        let controller = profileSession.playback.composition.controller
        let selection = model.pendingSelection?.locator
        let excerpt = selection?.text.highlight?.trimmingCharacters(in: .whitespacesAndNewlines)
        anchor = Anchor(
            locatorJSON: model.annotationController.markRecovery?.stamp(locator) ?? locator,
            excerpt: excerpt.flatMap { $0.isEmpty ? nil : String($0.prefix(200)) },
            chapterTitle: model.currentSectionTitle,
            progress: selection?.locations.totalProgression ?? model.currentProgress,
            narration: .capture(
                readerBookID: bookID,
                linkedAudiobookID: profileSession.playback.linker.linkedAudiobook(for: model.book)?.stableId,
                playingBookID: controller.currentBook?.stableId,
                position: controller.livePosition ?? controller.progress
            )
        )
        saveFailed = false
        guard let url = try? store.draftURL(bookID: bookID) else {
            saveFailed = true
            return
        }
        Task { await recorder.record(to: url) }
    }

    private func save() {
        guard let anchor else { return }
        let note = ReaderVoiceNote(
            id: UUID(),
            createdAt: .now,
            duration: recorder.elapsed,
            locatorJSON: anchor.locatorJSON,
            excerpt: anchor.excerpt,
            chapterTitle: anchor.chapterTitle,
            narrationTime: anchor.narration.narrationTime,
            narrationBookID: anchor.narration.narrationBookID,
            progress: anchor.progress
        )
        do {
            onSaved(try store.save(note, recordingAt: store.draftURL(bookID: bookID), bookID: bookID))
            PlatformHaptics.impact(.light)
        } catch {
            saveFailed = true
            return
        }
        recorder.conclude()
        self.anchor = nil
    }
}
#endif
