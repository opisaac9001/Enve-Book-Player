@preconcurrency import ReadiumNavigator
import Testing

@testable import enve

@MainActor
@Suite(.serialized)
struct ReaderSpreadScriptTests {
    private static let notLoaded: Result<Any, Error> = .failure(EPUBNavigatorViewController.EPUBError.spreadNotLoaded)

    /// Stands in for the navigator: its own identity per test, so no other reader's request supersedes these.
    @MainActor private final class Target {
        var calls = 0
        var reanchors = 0
    }

    private func run(
        _ target: Target, retryDelay: Duration = .milliseconds(1), _ answer: @escaping @MainActor (Int) -> Result<Any, Error>
    ) -> Task<Void, Never> {
        ReaderSpreadScript.evaluate(
            on: target, retryDelay: retryDelay,
            { target in
                target.calls += 1
                return answer(target.calls)
            },
            reanchor: { $0.reanchors += 1 }
        )
    }

    @Test func retriesUntilTheResourceHasLoaded() async {
        let target = Target()
        await run(target) { $0 < 4 ? Self.notLoaded : .success(true) }.value
        #expect(target.calls == 4)
    }

    @Test func aLateSuccessReanchorsThePosition() async {
        let target = Target()
        await run(target) { $0 < 3 ? Self.notLoaded : .success(true) }.value
        #expect(target.reanchors == 1)
    }

    /// A resumed book opened upright: the late script finds no spread style to add or remove, so nothing reflows.
    @Test func aLateSuccessThatChangedNothingKeepsThePosition() async {
        let target = Target()
        await run(target) { $0 < 3 ? Self.notLoaded : .success(false) }.value
        #expect(target.calls == 3)
        #expect(target.reanchors == 0)
    }

    @Test func theWrappedScriptRunsUpstreamsScriptAndReportsTheChange() {
        let wrapped = ReaderSpreadScript.reportingChange("(function() { upstream(); })();")
        #expect(wrapped.contains("(function() { upstream(); })();"))
        #expect(wrapped.contains("return before !== !!document.getElementById('enveSpreadColumns');"))
    }

    @Test func chapterStartsCarryTheRequestedState() {
        #expect(ReaderSpreadScript.chapterStarts(enabled: true).hasSuffix("})(true);"))
        #expect(ReaderSpreadScript.chapterStarts(enabled: false).hasSuffix("})(false);"))
    }

    /// Only sections the book marks as chapters or parts move; ordinary headings never do.
    @Test func chapterStartsFollowExplicitChapterSemantics() {
        let script = ReaderSpreadScript.chapterStarts(enabled: true)
        #expect(script.contains(#"/(^|\s)(chapter|part)(\s|$)/"#))
        #expect(script.contains(#"/(^|\s)doc-(chapter|part)(\s|$)/"#))
    }

    /// The spacer stays out of text, selection and accessibility, so locators and indexes never land on it.
    @Test func chapterStartGapsAreHiddenAndOnlyApplyToAnActualSpread() {
        let script = ReaderSpreadScript.chapterStarts(enabled: true)
        #expect(script.contains("spacer.setAttribute('aria-hidden', 'true')"))
        #expect(script.contains("visibility:hidden !important"))
        #expect(script.contains("computed.columnCount === '2'"))
        #expect(script.contains("computed.writingMode === 'horizontal-tb'"))
    }

    /// Right-to-left spreads count columns from the right edge and scroll into negative offsets.
    @Test func chapterStartsMirrorForRightToLeftSpreads() {
        let script = ReaderSpreadScript.chapterStarts(enabled: true)
        #expect(script.contains("state.rtl = getComputedStyle(root).direction === 'rtl'"))
        #expect(script.contains("state.rtl ? -se.scrollLeft : se.scrollLeft"))
        #expect(script.contains("se.scrollLeft = state.rtl ? -target : target"))
    }

    @Test func theSpreadScriptStillReportsAChangeWithChapterStartsAppended() {
        let wrapped = ReaderSpreadScript.reportingChange(ReaderSpreadScript.chapterStarts(enabled: true))
        #expect(wrapped.contains("data-enve-spread-gap"))
        #expect(wrapped.hasSuffix("return before !== !!document.getElementById('enveSpreadColumns');\n})();"))
    }

    @Test func aFirstTimeSuccessKeepsThePosition() async {
        let target = Target()
        await run(target) { _ in .success(true) }.value
        #expect(target.calls == 1)
        #expect(target.reanchors == 0)
    }

    @Test func otherFailuresAreNotRetried() async {
        let target = Target()
        await run(target) { _ in .failure(EPUBNavigatorViewController.EPUBError.publicationRestricted) }.value
        #expect(target.calls == 1)
        #expect(target.reanchors == 0)
    }

    @Test func givesUpAfterTheAttemptLimit() async {
        let target = Target()
        await run(target) { _ in Self.notLoaded }.value
        #expect(target.calls == ReaderSpreadScript.attempts)
        #expect(target.reanchors == 0)
    }

    /// The newer request is issued from inside the older one's first attempt, so the order does not depend on timing.
    @Test func aNewerRequestSupersedesAWaitingOne() async {
        let target = Target()
        var newer: Task<Void, Never>?
        var newerCalls = 0
        let older = run(target) { _ in
            newer = ReaderSpreadScript.evaluate(
                on: target, retryDelay: .milliseconds(1),
                { _ in
                    newerCalls += 1
                    return .success(true)
                },
                reanchor: { _ in Issue.record("the newer request succeeded at once") }
            )
            return Self.notLoaded
        }
        await older.value
        await newer?.value
        #expect(target.calls == 1)
        #expect(newerCalls == 1)
        #expect(target.reanchors == 0)
    }

    /// A reader closed while its resource has not loaded: the wait does not keep it alive and stops polling.
    @Test func aClosedReaderIsReleasedAndNoLongerPolled() async {
        var target: Target? = Target()
        weak let released = target
        var calls = 0
        let wait = ReaderSpreadScript.evaluate(
            on: target!, retryDelay: .milliseconds(1),
            { _ in
                calls += 1
                return Self.notLoaded
            },
            reanchor: { _ in }
        )
        while calls == 0 { await Task.yield() }
        target = nil
        #expect(released == nil)
        await wait.value
        #expect(calls < ReaderSpreadScript.attempts)
    }
}
