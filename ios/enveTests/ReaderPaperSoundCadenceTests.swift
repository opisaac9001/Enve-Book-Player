import Testing
@testable import enve

struct ReaderPaperSoundCadenceTests {
    @Test func firstAndUnhurriedTurnsKeepTheFullRustle() {
        let full = ReaderPaperSoundCadence.Shape(volume: 1, rate: 1)
        #expect(ReaderPaperSoundCadence.pageTurn(sincePrevious: nil) == full)
        #expect(ReaderPaperSoundCadence.pageTurn(sincePrevious: .seconds(3)) == full)
    }

    @Test func quickTurnsAreLighterAndBrisker() {
        let quick = ReaderPaperSoundCadence.pageTurn(sincePrevious: .milliseconds(150))
        let steady = ReaderPaperSoundCadence.pageTurn(sincePrevious: .milliseconds(800))
        #expect(quick.volume < steady.volume)
        #expect(quick.rate > steady.rate)
        #expect(quick.volume >= 0.549)
        #expect(quick.rate <= 1.301)
    }

    @Test func riffleScalesWithSpeedAndClamps() {
        let still = ReaderPaperSoundCadence.riffle(speed: 0)
        let fast = ReaderPaperSoundCadence.riffle(speed: 10)
        #expect(abs(still.volume - 0.35) < 0.0001 && abs(still.rate - 0.8) < 0.0001)
        #expect(abs(fast.volume - 1) < 0.0001 && abs(fast.rate - 1.5) < 0.0001)
        #expect(ReaderPaperSoundCadence.riffle(speed: 0.6).volume > still.volume)
    }
}
