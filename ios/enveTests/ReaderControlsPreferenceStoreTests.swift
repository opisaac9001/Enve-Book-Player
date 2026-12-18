#if os(iOS)
import Foundation
import Testing
@testable import enve

@MainActor
struct ReaderControlsPreferenceStoreTests {
    private typealias RGB = ReaderControlContrast.RGB

    @Test func contrastRatioMatchesWCAGExtremes() {
        let ratio = ReaderControlContrast.contrastRatio(RGB(hex: 0x000000), RGB(hex: 0xFFFFFF))
        #expect(abs(ratio - 21) < 0.01)
        #expect(ReaderControlContrast.contrastRatio(RGB(hex: 0x777777), RGB(hex: 0x777777)) == 1)
    }

    @Test func matchPagePicksDarkControlsOnDarkComic() {
        let contrast = ReaderControlContrast(scheme: .matchPage, page: RGB(hex: 0x141414))
        #expect(contrast.resolvedIsDark)
        #expect(contrast.rating == .readable)
    }

    @Test(arguments: [0xFFFFFF, 0xEFE9DC])
    func matchPagePicksLightControlsOnPalePages(_ hex: Int) {
        let contrast = ReaderControlContrast(scheme: .matchPage, page: RGB(hex: hex))
        #expect(!contrast.resolvedIsDark)
        #expect(contrast.rating == .readable)
    }

    @Test func fixedSchemesIgnoreThePage() {
        #expect(ReaderControlContrast(scheme: .dark, page: RGB(hex: 0xFFFFFF)).resolvedIsDark)
        #expect(!ReaderControlContrast(scheme: .light, page: RGB(hex: 0x000000)).resolvedIsDark)
    }

    @Test func matchPageIsNeverWorseThanEitherFixedScheme() {
        for hex in [0x000000, 0x141414, 0x5A5A5A, 0x9A9A9A, 0xEFE9DC, 0xFFFFFF] {
            let page = RGB(hex: hex)
            let matched = ReaderControlContrast(scheme: .matchPage, page: page).ratio
            #expect(matched >= ReaderControlContrast(scheme: .light, page: page).ratio)
            #expect(matched >= ReaderControlContrast(scheme: .dark, page: page).ratio)
        }
    }

    @Test func storeKeepsPreferencesPerProfile() {
        let first = UserDefaults(suiteName: "ReaderControlsPreferenceStoreTests-\(UUID().uuidString)")!
        let second = UserDefaults(suiteName: "ReaderControlsPreferenceStoreTests-\(UUID().uuidString)")!
        let store = ReaderControlsPreferenceStore(defaults: { first })
        #expect(store.scheme == .matchPage)

        store.scheme = .dark

        let reloaded = ReaderControlsPreferenceStore(defaults: { first })
        #expect(reloaded.scheme == .dark)
        #expect(ReaderControlsPreferenceStore(defaults: { second }).scheme == .matchPage)
    }
}
#endif
