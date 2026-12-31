import SwiftUI

struct ComicReaderSettingsScreen: View {
    @Environment(\.hearth) private var hearth
    @Environment(\.profileSession) private var profileSession
    @State private var appearance = ClassicReaderAppearance()

    private var defaults: UserDefaults { profileSession?.defaults ?? .standard }

    var body: some View {
        SettingsScaffold(
            overline: "Reading",
            title: "Comic reader",
            subtitle: "Choose how Enve loads comics, magnifies small lettering and moves on to the next issue."
        ) {
            SourcesCard {
                Overline("Page loading")
                SettingsChoiceRow(
                    title: "Stream",
                    caption: ComicPageLoadingMode.onDemand.description,
                    systemImage: "network",
                    isSelected: appearance.comicPageLoadingMode == .onDemand
                ) {
                    select(.onDemand)
                }
                SettingsChoiceRow(
                    title: "Preload",
                    caption: ComicPageLoadingMode.sessionCache.description,
                    systemImage: "arrow.down.circle",
                    isSelected: appearance.comicPageLoadingMode == .sessionCache
                ) {
                    select(.sessionCache)
                }
            }

            SourcesCard {
                Text(
                    "This setting applies to every stream-capable comic source. Local files and comics saved with Download always open from the device."
                )
                .font(.hearthCaption)
                .foregroundStyle(hearth.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
            }

            SourcesCard {
                Overline("Small lettering")
                toggle(
                    "Hold to magnify",
                    caption: "Press and hold a page to magnify the lettering under your finger. With one-handed zoom on, use Inspect in the reader’s toolbar instead.",
                    isOn: binding(\.comicHoldToInspect)
                )
                toggle(
                    "Page overview",
                    caption: "Show a small map of the page while you are zoomed in. Drag inside it to move around, or drag its handle to another corner.",
                    isOn: binding(\.comicOverviewMap)
                )
                toggle(
                    "Stronger contrast",
                    caption: "Deepen faint ink and pale scans. The page itself is never changed, so turning this off restores it exactly.",
                    isOn: binding(\.comicContrastBoost)
                )
            }

            SourcesCard {
                Overline("Next issue")
                toggle(
                    "Ready the next issue",
                    caption: "Once Enve has offered the next issue, it may fetch that issue’s opening page so it opens without a wait. One page at most, only when the issue follows directly in the same library, and never on restricted data, in Low Power Mode or when memory is short. Nothing counts as read until you open it.",
                    isOn: binding(\.comicPrepareNextIssue)
                )
            }
        }
        .onAppear {
            appearance = ClassicReaderAppearance.load(defaults: defaults)
        }
    }

    private func toggle(_ title: String, caption: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.hearthUI(15, weight: .medium))
                    .foregroundStyle(hearth.text)
                Text(caption)
                    .font(.hearthCaption)
                    .foregroundStyle(hearth.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .tint(hearth.ember)
    }

    private func binding(_ keyPath: WritableKeyPath<ClassicReaderAppearance, Bool>) -> Binding<Bool> {
        Binding(
            get: { appearance[keyPath: keyPath] },
            set: { value in
                update { $0[keyPath: keyPath] = value }
            }
        )
    }

    private func select(_ mode: ComicPageLoadingMode) {
        guard appearance.comicPageLoadingMode != mode else { return }
        update { $0.comicPageLoadingMode = mode }
    }

    // Reloads first so a change made in an open reader is not overwritten by this screen's older copy.
    private func update(_ change: (inout ClassicReaderAppearance) -> Void) {
        var stored = ClassicReaderAppearance.load(defaults: defaults)
        change(&stored)
        stored.persist(defaults: defaults)
        appearance = stored
        PlatformHaptics.selection()
    }
}
