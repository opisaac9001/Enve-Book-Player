import CoreGraphics
import Foundation
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct ReaderCurlTuningTests {
    private let size = CGSize(width: 300, height: 500)

    @Test func standardTuningLeavesTheCurlUnchanged() {
        let tuned = ReaderCurlLeafLayout(size: size, isRightToLeft: false, tuning: .standard)
        let plain = ReaderCurlLeafLayout(size: size, isRightToLeft: false)
        #expect(tuned.naturalLift == min(size.width * 0.1, size.height * 0.11))
        let translation = CGPoint(x: -120, y: -20)
        #expect(tuned.tracking(translation: translation, corner: .bottom) == plain.tracking(translation: translation, corner: .bottom))
        #expect(ReaderCurlTuning.standard.durationScale == 1)
        #expect(ReaderCurlTuning.standard.rollScale == 1)
    }

    @Test func outOfRangeValuesAreClamped() {
        let tuning = ReaderCurlTuning(speed: 9, stiffness: -1, dragSensitivity: .nan, cornerLift: 4)
        #expect(tuning.speed == ReaderCurlTuning.speedRange.upperBound)
        #expect(tuning.stiffness == 0)
        #expect(tuning.dragSensitivity == ReaderCurlTuning.sensitivityRange.lowerBound)
        #expect(tuning.cornerLift == 1)
    }

    @Test func fasterSpeedShortensTheLanding() {
        let slow = motion(ReaderCurlTuning(speed: 0.5))
        let standard = motion(.standard)
        let fast = motion(ReaderCurlTuning(speed: 2))
        #expect(slow.duration > standard.duration)
        #expect(standard.duration > fast.duration)
        #expect(fast.duration > 0)
    }

    @Test func stiffPaperLiftsLessAndSettlesSoonerThanSoftPaper() {
        let soft = ReaderCurlTuning(stiffness: 0)
        let stiff = ReaderCurlTuning(stiffness: 1)
        #expect(layout(soft).naturalLift > layout(stiff).naturalLift)
        #expect(soft.rollScale > stiff.rollScale)
        #expect(motion(soft).duration > motion(stiff).duration)
    }

    @Test func dragSensitivityScalesHowFarTheLeafFollowsTheFinger() {
        let translation = CGPoint(x: -60, y: 0)
        let low = layout(ReaderCurlTuning(dragSensitivity: 0.5)).tracking(translation: translation, corner: .bottom)
        let high = layout(ReaderCurlTuning(dragSensitivity: 1.5)).tracking(translation: translation, corner: .bottom)
        #expect(abs(high.progress - 3 * low.progress) < 0.001)
    }

    @Test func cornerLiftRaisesTheTipOfAStraightSwipe() {
        let translation = CGPoint(x: -150, y: 0)
        let flat = layout(ReaderCurlTuning(cornerLift: 0)).tracking(translation: translation, corner: .bottom)
        let high = layout(ReaderCurlTuning(cornerLift: 1)).tracking(translation: translation, corner: .bottom)
        #expect(size.height - high.tip.y > size.height - flat.tip.y)
    }

    @Test func qualityDegradesWithHeatPowerAndDroppedFrames() {
        #expect(ReaderCurlQuality.resolve(thermal: .nominal, lowPower: false, dropRatio: 0) == .full)
        #expect(ReaderCurlQuality.resolve(thermal: .fair, lowPower: true, dropRatio: 0) == .reduced)
        #expect(ReaderCurlQuality.resolve(thermal: .serious, lowPower: false, dropRatio: 0) == .reduced)
        #expect(ReaderCurlQuality.resolve(thermal: .critical, lowPower: false, dropRatio: 0) == .minimal)
        #expect(ReaderCurlQuality.resolve(thermal: .nominal, lowPower: false, dropRatio: 0.3) == .reduced)
        #expect(ReaderCurlQuality.resolve(thermal: .nominal, lowPower: false, dropRatio: 0.6) == .minimal)
        #expect(!ReaderCurlQuality.reduced.drawsShadows)
        #expect(ReaderCurlQuality.minimal.frameRate.maximum <= 60)
    }

    @Test func droppedFramesDecayAfterSmoothTurns() {
        let monitor = ReaderCurlQualityMonitor()
        monitor.record(dropped: 20, frames: 20)
        #expect(monitor.dropRatio > 0.2)
        for _ in 0..<6 { monitor.record(dropped: 0, frames: 30) }
        #expect(monitor.dropRatio < 0.05)
        monitor.record(dropped: 3, frames: 3)
        #expect(monitor.dropRatio < 0.05)
    }

    @Test func cadenceQuickensBackToBackTurnsAndRecoversAfterAPause() {
        var cadence = ReaderCurlCadence()
        #expect(cadence.pace(at: 10) == 1)
        let second = cadence.pace(at: 10.2)
        #expect(second < 1)
        var pace = second
        for step in 1...30 { pace = cadence.pace(at: 10.2 + Double(step) * 0.1) }
        #expect(pace == ReaderCurlCadence.floor)
        #expect(cadence.pace(at: 20) == 1)
        #expect(cadence.pace(at: 19) == 1)
    }

    @Test func demoLiftsTheCornerAndAlwaysFallsBackWithoutTurning() {
        let demo = ReaderCurlDemo(layout: layout(.standard))
        #expect(!demo.geometry(at: 0).isFolded)
        #expect(demo.geometry(at: 1.4).isFolded)
        #expect(demo.geometry(at: 1.4).progress < ReaderCurlReleasePolicy.travelThreshold * 3)
        #expect(!demo.geometry(at: ReaderCurlDemo.duration).isFolded)
        var time = 0.0
        while time <= ReaderCurlDemo.duration {
            #expect(demo.progress(at: time) <= ReaderCurlDemo.peak + 0.0001)
            time += 1.0 / 120
        }
        #expect(demo.isFinished(at: ReaderCurlDemo.duration))
        #expect(!demo.isTouching(at: 2))
    }

    @Test func preferencesRoundTripPerDefaultsDomainAndReset() throws {
        let suite = "enve.tests.curl.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = ReaderCurlPreferenceStore(defaults: defaults)
        #expect(store.tuning == .standard)
        #expect(!store.hasSeenDemo)

        store.tuning.speed = 1.6
        store.tuning.haptics = true
        store.tuning.reverseTexture = false
        store.tuning.cornerLift = 7
        store.hasSeenDemo = true

        let reopened = ReaderCurlPreferenceStore(defaults: defaults)
        #expect(reopened.tuning.speed == 1.6)
        #expect(reopened.tuning.haptics)
        #expect(!reopened.tuning.reverseTexture)
        #expect(reopened.tuning.cornerLift == 1)
        #expect(reopened.hasSeenDemo)

        reopened.resetTuning()
        #expect(reopened.tuning == .standard)
        #expect(reopened.hasSeenDemo)
    }

    private func layout(_ tuning: ReaderCurlTuning) -> ReaderCurlLeafLayout {
        ReaderCurlLeafLayout(size: size, isRightToLeft: false, tuning: tuning)
    }

    private func motion(_ tuning: ReaderCurlTuning) -> ReaderCurlMotion {
        let leaf = layout(tuning)
        return ReaderCurlMotion(layout: leaf, from: leaf.initialGeometry(corner: .bottom), committing: true, velocityX: 0)
    }
}
