import Testing
import WebKit

@testable import enve

@Suite(.serialized)
@MainActor
struct BilingualPageTests {
    @Test func keepsOrderAndDuplicateSentences() {
        let page = BilingualPage(text: "The light faded. The light faded.\n\nAnother line.")
        #expect(page.sentences == ["The light faded.", "The light faded.", "Another line."])
        #expect(BilingualPage(text: " \n\t").sentences.isEmpty)
    }

    @Test func longPassageRetainsEveryCharacter() {
        let text = String(repeating: "旅", count: 2021)
        let page = BilingualPage(text: text)
        #expect(page.sentences.joined() == text)
        #expect(page.sentences.allSatisfy { $0.count <= 1000 })
    }

    @Test func readiumUsesOnlyTheVisiblePassage() async throws {
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 352, height: 480))
        web.loadHTMLString("""
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0}section{height:100vh}</style>
            <section>First page.</section>
            <section><p>Visible <em>words</em> here.</p><p>Second paragraph.</p>
            <span hidden>Private note.</span></section>
            <section>Last page.</section>
            """, baseURL: nil)
        for _ in 0..<100 {
            if !web.isLoading, web.url != nil { break }
            try await Task.sleep(for: .milliseconds(40))
        }
        _ = try await web.evaluateJavaScript("window.scrollTo(0, document.querySelectorAll('section')[1].offsetTop); true")
        try await Task.sleep(for: .milliseconds(100))
        let text = try await web.evaluateJavaScript(ReadiumPassage.script) as? String
        #expect(text == "Visible words here.\nSecond paragraph.")
    }
}
