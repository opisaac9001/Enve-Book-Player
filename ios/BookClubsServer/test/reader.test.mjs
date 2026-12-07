import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import test from "node:test";
import { ArchiveError, limits, normalizePath, openArchive, resolvePath } from "../public/reader/archive.mjs";
import { sanitizeCSS, sanitizeDeclarations } from "../public/reader/css.mjs";
import { createBookLoader } from "../public/reader/foliate-book.mjs";
import { chapterPolicy } from "../public/reader/sanitize.mjs";
import { createSaver } from "../public/reader/saver.mjs";
import * as Timeline from "../public/reader/timeline.mjs";
import { parseXML, serializeXML, XMLError } from "../public/reader/xml.mjs";
import { publicAssets, readerPolicy } from "../src/homelab/reader-assets.mjs";
import { openDatabase } from "../src/homelab/sqlite.mjs";
import { readerRoutes } from "../src/reader.mjs";
import { harmlessEPUB, hostileEPUB, pixel, zip } from "./fixtures/reader-fixtures.mjs";
import { origin, startLab } from "./fixtures/reader-lab.mjs";

const blob = (buffer) => new Blob([buffer]);
const container = '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>' +
  '<rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>';
const opf = (items, spine) => '<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata/><manifest>' + items +
  "</manifest><spine>" + spine + "</spine></package>";
const chapter = (body) => '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head><body>' + body + "</body></html>";
const book = (entries) => blob(zip([{ name: "mimetype", data: "application/epub+zip", store: true },
  { name: "META-INF/container.xml", data: container }, ...entries]));
const oneChapter = (body, extra = []) => book([
  { name: "book.opf", data: opf('<item id="c" href="c.xhtml" media-type="application/xhtml+xml"/>', '<itemref idref="c"/>') },
  { name: "c.xhtml", data: body }, ...extra]);

// The two text-level rewrites Foliate applies to every stylesheet, style element and style attribute (epub.js replaceCSS).
function foliateReplaceCSS(css) {
  const urls = [];
  const imports = [];
  const replaced = css.replace(/url\(\s*["']?([^'"\n]*?)\s*["']?\s*\)/giu, (_, url) => { urls.push(url); return `url("${url}")`; })
    .replace(/@import\s*["']([^"'\n]*?)["']/giu, (_, url) => { imports.push(url); return `@import "${url}"`; });
  return { urls, imports, replaced };
}

function elements(root) {
  const found = [];
  const pending = [root];
  while (pending.length) {
    const node = pending.pop();
    found.push(node);
    for (const child of node.childNodes.toReversed()) if (child.nodeType === 1) pending.push(child);
  }
  return found;
}

test("archive paths are normalised and anything outside the book is refused", () => {
  assert.equal(normalizePath("OEBPS/./text//one.xhtml"), "OEBPS/text/one.xhtml");
  for (const name of ["../evil", "a/../b", "/absolute", "C:\\windows", "a\\b", "nul\u0000byte", "", "a/..", 7]) {
    assert.equal(normalizePath(name), null, String(name));
  }
  assert.deepEqual(resolvePath("OEBPS/text/one.xhtml", "../images/a%20b.png#frag"), { path: "OEBPS/images/a b.png", fragment: "frag" });
  assert.deepEqual(resolvePath("OEBPS/text/one.xhtml", "#note"), { path: "OEBPS/text/one.xhtml", fragment: "note" });
  assert.deepEqual(resolvePath("one.xhtml", "/root.css?v=2"), { path: "root.css", fragment: null });
  for (const reference of ["http://attacker.invalid/a.png", "//attacker.invalid/a.png", "javascript:alert(1)", "data:text/html,x", "blob:https://x/y",
    "file:///etc/passwd", "mailto:a@b", "../../../outside.png", "../../../../etc/passwd", "a%00b.png", "%E0%A4%A", "back\\slash.png", "", "  ",
    "%2e%2e/%2e%2e/%2e%2e/outside.png", "JAVASCRIPT:alert(1)", " javascript:alert(1)"]) {
    assert.equal(resolvePath("OEBPS/text/one.xhtml", reference), null, reference);
  }
});

test("hostile archives are refused before or while they are read", async () => {
  const refused = async (buffer, pattern) => assert.rejects(openArchive(blob(buffer)), (error) => error instanceof ArchiveError && pattern.test(error.message));
  await assert.rejects(openArchive({ size: limits.archiveBytes + 1 }), /larger than the 64 MB/u);
  await refused(Buffer.from("this is not a zip archive at all"), /not a readable EPUB/u);
  for (const name of ["../escape.txt", "/absolute.txt", "nested/../../escape.txt", "back\\slash.txt", "C:/drive.txt"]) {
    await refused(zip([{ name, data: "x" }]), /unsafe file names/u);
  }
  await refused(zip([{ name: "a/b.txt", data: "1" }, { name: "a//b.txt", data: "2" }]), /more than once/u);
  await refused(zip([{ name: "cafe\u0301.txt", data: "1" }, { name: "caf\u00e9.txt", data: "2" }]), /more than once/u);
  await refused(zip([{ name: "locked.txt", data: "x", encrypted: true }]), /encrypted/u);
  await refused(zip(Array.from({ length: limits.entries + 1 }, (_, index) => ({ name: "f" + index, data: "", store: true }))), /more files/u);
  await refused(zip(Array.from({ length: 3 }, (_, index) => ({ name: "big" + index, data: "x", declaredSize: 100 * 1_048_576 }))), /expands to more/u);

  // A header that understates the size cannot make the reader inflate past it.
  const lying = await openArchive(blob(zip([{ name: "bomb.xhtml", data: Buffer.alloc(8 * 1_048_576), declaredSize: 64 },
    { name: "honest.txt", data: "hello" }])));
  await assert.rejects(lying.bytes("bomb.xhtml", limits.documentBytes), /too large/u);
  assert.equal(await lying.text("honest.txt", 100), "hello");
  await assert.rejects(lying.bytes("honest.txt", 2), /too large/u);
  assert.equal(await lying.bytes("missing.txt", 100), null);
  await lying.close();
});

test("the XML reader is strict, bounded and never expands document-defined entities", () => {
  const root = parseXML('<?xml version="1.0"?><!DOCTYPE html [ <!ENTITY a "aaaa"> <!ENTITY b "&a;&a;&a;"> ]>' +
    '<r xmlns="urn:x" xmlns:e="urn:e"><e:c e:k="v" plain="1 &lt; 2">caf&eacute;&#160;&#x41;&b;&unknown;<![CDATA[<raw>]]></e:c><!-- note --></r>');
  const [child] = root.childNodes;
  assert.deepEqual([root.localName, root.namespaceURI, child.localName, child.namespaceURI], ["r", "urn:x", "c", "urn:e"]);
  assert.deepEqual(child.attributes.map(({ localName, namespaceURI, value }) => [localName, namespaceURI, value]), [["k", "urn:e", "v"], ["plain", null, "1 < 2"]]);
  assert.equal(child.childNodes.map(({ nodeValue }) => nodeValue).join(""), "caf\u00e9\u00a0A&b;&unknown;<raw>");
  assert.equal(parseXML(serializeXML(root)).childNodes[0].attributes[1].value, "1 < 2");
  assert.ok(!serializeXML(parseXML("<a>\u0001\ufffe<b t='\u0002x'/></a>")).match(/[\u0001\u0002\ufffe]/u));

  for (const source of ["<a><b></a></b>", "<a>", "<a></a><b/>", "text only", "<a x=1/>", "<a x='1' x='2'/>", "<a><![CDATA[open</a>", "<1a/>",
    "<a b:c:d='1'/>", "<a><!-- unterminated</a>", "<!DOCTYPE a [", "<a/>trailing", "", "<a <b/>/>"]) {
    assert.throws(() => parseXML(source), XMLError, source);
  }
  assert.throws(() => parseXML("<a>".repeat(300) + "</a>".repeat(300)), /nested too deeply/u);
  assert.throws(() => parseXML("<r>" + "<a/>".repeat(250_001) + "</r>"), /too large/u);
  assert.throws(() => parseXML("<a " + Array.from({ length: 200 }, (_, index) => `k${index}="v"`).join(" ") + "/>"), /too many attributes/u);
  // Deep nesting must fail by the depth cap, not by exhausting the call stack.
  assert.throws(() => parseXML("<a>".repeat(200_000)), XMLError);
});

test("stylesheets lose every fetch that does not resolve inside the book", () => {
  const resolve = (reference) => (reference === "img/a.png" || reference === "f.woff2" ? reference : null);
  const css = sanitizeCSS(`@import url(http://attacker.invalid/a.css); @IMPORT "b.css"; @import 'c;d.css' screen;
    body { background: URL( "img/a.png" ) no-repeat; cursor: url(http://attacker.invalid/c.cur), auto; }
    a::before { content: "url(http://kept-as-text.invalid)"; } /* url(http://attacker.invalid/comment) */
    @font-face { font-family: f; src: url(f.woff2) format("woff2"), url(//attacker.invalid/f.woff); }
    .b { background: image-set("http://attacker.invalid/set.png" 1x); list-style: url(/v1/me); width: expression(alert(1)); }
    .c { background: -webkit-image-set(url(img/a.png) 1x); mask: element(#x); x: src("http://attacker.invalid/s"); }`, resolve);
  assert.ok(!/attacker\.invalid|@import|\/v1\/me|expression|image-set/iu.test(css), css);
  assert.match(css, /background: url\("img\/a\.png"\) no-repeat/u);
  assert.match(css, /src: url\("f\.woff2"\) format\("woff2"\), none/u);
  assert.match(css, /content: "url\\28 http:\/\/kept-as-text\.invalid\)"/u);
  for (const refused of ["p { b\\61 ckground: url(http://attacker.invalid/x) }", "p {} </style><script>alert(1)</script>", 'p { content: "unterminated }',
    "p { background: url(img/a.png }", "x".repeat(1_048_577), "p { background: image-set('a' 1x }"]) {
    assert.equal(sanitizeCSS(refused, resolve), "", refused.slice(0, 40));
  }
  assert.equal(sanitizeDeclarations("margin: 0; background: url('img/a.png')", resolve), 'margin: 0; background: url("img/a.png")');
  assert.equal(sanitizeDeclarations("color: red } body { background: url(img/a.png)", resolve), "");
  assert.equal(sanitizeDeclarations("x: 1; @import 'a.css'", resolve), "");
});

test("filtered CSS stays inert when Foliate rewrites it with its own regular expressions", () => {
  const resolve = (reference) => (reference === "img/a.png" ? "img/a.png" : null);
  const hostile = [
    'p::before{content:"url(;}p{background-image:/*)*/url(https://evil.example/x.png);/*"*/}',
    'p{--a:xurl("x);}p{background:url(https://evil.example/i.png);--b:")}',
    "p{content:\"@import 'https://evil.example/z.css'\"}",
    "p{content:'URL( https://evil.example/q.png )'; background: url(img/a.png)}",
    'p{content:"a\\"url(https://evil.example/e.png)"}',
    "p{background:myurl(https://evil.example/m.png)}",
    'a{content:"x" url(img/a.png) "@import \'https://evil.example/s.css\'"}',
    "@font-face{font-family:\"url(https://evil.example/f.woff)\";src:url(img/a.png)}",
  ];
  for (const source of hostile) {
    const filtered = sanitizeCSS(source, resolve);
    const { urls, imports, replaced } = foliateReplaceCSS(filtered);
    assert.deepEqual(urls.filter((url) => url !== "img/a.png"), [], source + " -> " + filtered);
    assert.deepEqual(imports, [], source + " -> " + filtered);
    assert.equal(replaced, filtered, "Foliate's pass must not change the filtered sheet: " + source);
  }
  for (const source of ['content:"url(;background-image:/*)*/url(https://evil.example/y.png);/*"*/', "content:'url(';background:url(https://evil.example/d.png)"]) {
    const filtered = sanitizeDeclarations(source, resolve);
    const { urls, replaced } = foliateReplaceCSS(filtered);
    assert.deepEqual(urls, [], source + " -> " + filtered);
    assert.equal(replaced, filtered);
  }
  assert.equal(sanitizeCSS('p::before{content:"(c) me@example.org"}', resolve), 'p::before{content:"\\28 c) me\\40 example.org"}');
});

test("the audio timeline follows Audiobookshelf's track offsets and chapter rules", () => {
  const files = [{ index: 0 }, { index: 1 }, { index: 2 }];
  const timing = { source: "audiobookshelf", duration: 600, tracks: [{ index: 0, start: 0, duration: 100 }, { index: 1, start: 100, duration: 300 }, { index: 2, start: 400, duration: 200 }],
    chapters: [{ start: 0, end: 50, title: "One" }, { start: 50, end: 350, title: "" }, { start: 360, end: 601, title: "Three" }] };
  const timeline = Timeline.providerTimeline(files, timing);
  assert.deepEqual(timeline.starts, [0, 100, 400]);
  assert.deepEqual(timeline.chapters.map(({ title, end }) => [title, end]), [["One", 50], ["Chapter 2", 350], ["Three", 600]]);
  // Timing that does not describe exactly these files is not a timeline.
  for (const wrong of [null, undefined, { ...timing, tracks: timing.tracks.slice(0, 2) }, { ...timing, duration: 0 },
    { ...timing, tracks: [{ index: 1, start: 0, duration: 100 }, ...timing.tracks.slice(1)] }, { ...timing, tracks: timing.tracks.map((track) => ({ ...track, duration: NaN })) }]) {
    assert.equal(Timeline.providerTimeline(files, wrong), null);
  }
  assert.equal(Timeline.bookTime(timeline, 1, 25.5), 125.5);
  assert.deepEqual(Timeline.trackAt(timeline, 125.5), { position: 1, seconds: 25.5 });
  assert.deepEqual(Timeline.trackAt(timeline, 100), { position: 1, seconds: 0 });
  assert.deepEqual(Timeline.trackAt(timeline, 600), { position: 2, seconds: 200 });
  assert.deepEqual(Timeline.trackAt(timeline, 9999), { position: 2, seconds: 200 });
  assert.deepEqual(Timeline.trackAt(timeline, -5), { position: 0, seconds: 0 });
  assert.equal(Timeline.fraction(timeline, 150), 0.25);
  assert.equal(Timeline.fraction(timeline, 700), 1);
  // start <= t < end, first match; a gap between chapters has no current chapter.
  assert.equal(Timeline.chapterAt(timeline, 50).title, "Chapter 2");
  assert.equal(Timeline.chapterAt(timeline, 49.999).title, "One");
  assert.equal(Timeline.chapterAt(timeline, 355), null);
  // Back: within three seconds of a chapter's start goes to the previous chapter, later restarts it; the first chapter or a gap restarts the book.
  assert.equal(Timeline.previousStop(timeline, 52), 0);
  assert.equal(Timeline.previousStop(timeline, 53.5), 50);
  assert.equal(Timeline.previousStop(timeline, 30), 0);
  assert.equal(Timeline.previousStop(timeline, 355), 0);
  assert.equal(Timeline.previousStop(timeline, 362), 50);
  assert.equal(Timeline.nextStop(timeline, 10), 50);
  assert.equal(Timeline.nextStop(timeline, 355), 50);
  assert.equal(Timeline.nextStop(timeline, 400), null);

  // Without chapters, parts are the stops. Measured durations build the same kind of timeline.
  const measured = Timeline.measuredTimeline([100, 300, 200]);
  assert.deepEqual([measured.duration, measured.starts], [600, [0, 100, 400]]);
  assert.equal(Timeline.previousStop(measured, 102), 0);
  assert.equal(Timeline.previousStop(measured, 104), 100);
  assert.equal(Timeline.nextStop(measured, 100), 400);
  assert.equal(Timeline.nextStop(measured, 450), null);
  // A long first part and a short second one: time, not file size, decides the fraction.
  const uneven = Timeline.measuredTimeline([3000, 600]);
  assert.equal(Timeline.fraction(uneven, Timeline.bookTime(uneven, 1, 0)).toFixed(4), "0.8333");
});

test("Foliate only ever receives sanitised, well-formed XHTML from a hostile book", async () => {
  const loader = await createBookLoader(blob(hostileEPUB()));
  const source = await loader.loadText("OEBPS/text/chapter1.xhtml");
  const root = parseXML(source);
  const all = elements(root);
  const allowed = new Set(["html", "head", "meta", "title", "link", "style", "body", "h1", "p", "a", "span", "img", "div"]);
  assert.deepEqual([...new Set(all.map(({ localName }) => localName))].filter((name) => !allowed.has(name)), []);
  assert.ok(all.every(({ namespaceURI }) => namespaceURI === "http://www.w3.org/1999/xhtml"));

  const head = root.childNodes[0];
  assert.equal(head.localName, "head");
  assert.deepEqual(head.childNodes[0].attributes.map(({ name, value }) => [name, value]),
    [["http-equiv", "Content-Security-Policy"], ["content", chapterPolicy]]);
  assert.equal(all.filter(({ localName }) => localName === "meta").length, 1);
  assert.match(chapterPolicy, /script-src 'none'/u);
  assert.match(chapterPolicy, /connect-src 'none'/u);
  assert.match(chapterPolicy, /form-action 'none'/u);
  assert.ok(!/'self'|\*|https?:/u.test(chapterPolicy));

  const attributes = all.flatMap(({ localName, attributes: list }) => list.map((entry) => [localName, entry.name, entry.value]));
  const names = new Set(["xmlns", "xmlns:epub", "lang", "http-equiv", "content", "rel", "type", "href", "src", "alt", "style", "id", "class"]);
  assert.deepEqual(attributes.filter(([, name]) => !names.has(name)), []);
  assert.ok(attributes.every(([, name]) => !name.toLowerCase().startsWith("on")));
  // Every reference that survives is a relative path to something inside the book.
  const references = attributes.filter(([, name]) => name === "href" || name === "src").map(([, , value]) => value);
  assert.deepEqual(references.sort(), ["../images/pixel.png", "../images/pixel.png", "../styles/hostile.css", "chapter2.xhtml#target"]);
  assert.ok(!/attacker\.invalid|javascript:|data:|__bookProbe|\/v1\/|srcdoc|formaction|<script|onerror|@import/iu.test(source), source);
  assert.match(source, /HOSTILE-FIXTURE-VISIBLE heading/u);
  assert.match(source, /HOSTILE-FIXTURE-SAFE sentence/u);
  assert.match(source, /<div id="second" class="b">/u);
  assert.match(source, /<p style="background:none; color: red">styled paragraph<\/p><p>escaped style<\/p>|<p>escaped style<\/p>/u);

  // The stylesheet, the package file and the table of contents go through the same boundary.
  const css = await loader.loadText("OEBPS/styles/hostile.css");
  assert.ok(!/attacker\.invalid|@import|\/v1\/me/iu.test(css), css);
  assert.match(css, /\.ok \{ background: url\("\.\.\/images\/pixel\.png"\); \}/u);
  const pack = parseXML(await loader.loadText("OEBPS/content.opf"));
  const packed = elements(pack);
  assert.ok(packed.every(({ namespaceURI }) => namespaceURI !== "http://www.w3.org/1999/xhtml"));
  assert.deepEqual(packed.filter(({ localName }) => localName === "itemref").map(({ attributes: list }) => list[0].value), ["c1", "bad", "c2"]);
  const hrefs = packed.filter(({ localName }) => localName === "item").map(({ attributes: list }) => list.find(({ name }) => name === "href").value);
  assert.ok(!hrefs.includes("../outside.xhtml") && !hrefs.includes("text/missing.xhtml"), hrefs.join());
  const nav = await loader.loadText("OEBPS/nav.xhtml");
  assert.match(nav, /<nav epub:type="toc">/u);
  assert.ok(!/attacker\.invalid/u.test(nav));

  // Malformed XHTML is replaced by a notice; nothing from it reaches a browser parser.
  const malformed = await loader.loadText("OEBPS/text/malformed.xhtml");
  assert.match(malformed, /not valid XHTML/u);
  assert.ok(!/<img|<script|attacker|\/v1\/me/u.test(malformed));
  parseXML(malformed);

  // Only bitmap pictures (by signature) and fonts are released as data; scripts, SVG and mislabelled files are not.
  assert.equal((await loader.loadBlob("OEBPS/images/pixel.png")).type, "image/png");
  for (const path of ["OEBPS/images/fake.png", "OEBPS/images/vector.svg", "OEBPS/text/evil.js", "OEBPS/text/chapter1.xhtml", "OEBPS/content.opf",
    "../../etc/passwd", "OEBPS/text/overlay.smil"]) {
    assert.equal(await loader.loadBlob(path), null, path);
  }
  for (const path of ["OEBPS/text/evil.js", "OEBPS/images/vector.svg", "OEBPS/text/overlay.smil", "mimetype", "../outside.xhtml", "/etc/passwd"]) {
    assert.equal(await loader.loadText(path), null, path);
  }
  assert.equal(loader.getSize("OEBPS/images/pixel.png"), pixel.length);
  assert.equal(loader.getSize("../outside"), 0);
  await loader.close();
});

test("a harmless book keeps its structure, styles, pictures and internal links", async () => {
  const loader = await createBookLoader(blob(harmlessEPUB()));
  const source = await loader.loadText("OEBPS/text/chapter1.xhtml");
  parseXML(source);
  assert.match(source, /<link rel="stylesheet" type="text\/css" href="\.\.\/styles\/book\.css"\/>/u);
  assert.match(source, /<p class="lead">HARMLESS-FIXTURE-VISIBLE opening line\.<\/p>/u);
  assert.match(source, /<a href="chapter3\.xhtml#ending">the ending<\/a> or the <a href="#start">top<\/a>/u);
  assert.match(source, /caf\u00e9\u00a0\u2014 done/u);
  assert.match(source, /<img src="\.\.\/images\/pixel\.png" alt="A single dot"\/>/u);
  assert.match(source, /<th colspan="2">Table<\/th>/u);
  assert.match(await loader.loadText("OEBPS/styles/book.css"), /\.mark \{ background: url\("\.\.\/images\/pixel\.png"\); \}/u);
  assert.match(await loader.loadText("META-INF/container.xml"), /full-path="OEBPS\/content\.opf"/u);
  assert.equal(await loader.loadText("META-INF/encryption.xml"), null);
  await loader.close();
});

test("books the reader cannot show safely are refused with a reason", async () => {
  const encryption = (algorithm) => ({ name: "META-INF/encryption.xml", data: '<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" ' +
    'xmlns:enc="http://www.w3.org/2001/04/xmlenc#"><enc:EncryptedData><enc:EncryptionMethod Algorithm="' + algorithm + '"/>' +
    '<enc:CipherData><enc:CipherReference URI="c.xhtml"/></enc:CipherData></enc:EncryptedData></encryption>' });
  await assert.rejects(createBookLoader(oneChapter(chapter("<p>x</p>"), [encryption("http://www.w3.org/2001/04/xmlenc#aes256-cbc")])), /rights management/u);
  await (await createBookLoader(oneChapter(chapter("<p>x</p>"), [encryption("http://www.idpf.org/2008/embedding")]))).close();
  await assert.rejects(createBookLoader(blob(zip([{ name: "mimetype", data: "application/epub+zip" }]))), /missing parts/u);
  await assert.rejects(createBookLoader(book([{ name: "book.opf", data: "<package><unclosed></package>" }])), /missing parts/u);
  await assert.rejects(createBookLoader(book([{ name: "book.opf", data: opf('<item id="s" href="s.svg" media-type="image/svg+xml"/>', '<itemref idref="s"/>') },
    { name: "s.svg", data: "<svg xmlns='http://www.w3.org/2000/svg'/>" }])), /no readable chapters/u);

  // Names and ids that would upset Foliate's CSS regex or a saved CFI are escaped or dropped, not passed through.
  const awkward = await createBookLoader(book([
    { name: "book.opf", data: opf('<item id="c" href="c.xhtml" media-type="application/xhtml+xml"/><item id="i" href="it%27s%20(1).png" media-type="image/png"/>',
      '<itemref idref="c" id="bad&quot;id"/>') },
    { name: "c.xhtml", data: chapter('<p id="ok">a</p><p id="has&quot;quote">b</p><p id="has&lt;angle">c</p><img src="it%27s%20(1).png" alt=""/>' +
      '<p style="background:url(&quot;it%27s%20%281%29.png&quot;)">d</p>') },
    { name: "it's (1).png", data: pixel, store: true }]));
  const awkwardChapter = await awkward.loadText("c.xhtml");
  assert.match(awkwardChapter, /<p id="ok">a<\/p><p>b<\/p><p>c<\/p><img src="it%27s%20%281%29\.png" alt=""\/>/u);
  assert.deepEqual(foliateReplaceCSS(awkwardChapter.match(/style="([^"]*)"/u)[1].replaceAll("&quot;", '"')).urls, ["it%27s%20%281%29.png"]);
  assert.ok(!(await awkward.loadText("book.opf")).includes("bad"));
  assert.equal((await awkward.loadBlob("it%27s%20%281%29.png")).type, "image/png");

  // An oversized chapter and a chapter nested past the parser's limit become notices instead of breaking the book.
  const large = await createBookLoader(oneChapter(chapter("<p>" + "x".repeat(limits.documentBytes) + "</p>")));
  assert.match(await large.loadText("c.xhtml"), /too large for the browser reader/u);
  const deep = await createBookLoader(oneChapter(chapter("<div>".repeat(400) + "</div>".repeat(400))));
  assert.match(await deep.loadText("c.xhtml"), /not valid XHTML/u);
  // A very large number of small nodes is cut off with a visible note rather than rendered without bound.
  const many = await createBookLoader(oneChapter(chapter("<i>x</i>".repeat(70_000))));
  assert.match(await many.loadText("c.xhtml"), /rest of this chapter is too large/u);
});

test("the saver writes one place at a time, retries what failed and cannot resurrect a forgotten place", async () => {
  const calls = [];
  const events = [];
  const saver = createSaver({
    write: (fields, keepalive) => new Promise((resolve, reject) => { calls.push({ fields, keepalive, resolve, reject }); }),
    remove: async () => { events.push("remove"); },
    refused: (error) => events.push("refused " + error.status),
    troubled: () => events.push("troubled"),
  });
  const settle = () => new Promise((resolve) => setImmediate(resolve));
  const fail = (status) => Object.assign(new Error("failed"), { status });
  const sent = () => calls.map(({ fields }) => fields.n);

  // One write at a time, always of the newest place.
  saver.queue({ n: 1 }, true);
  saver.flush();
  saver.queue({ n: 2 });
  saver.queue({ n: 3 });
  saver.flush();
  assert.deepEqual(sent(), [1]);
  // Leaving the page sends the newest place at once, past the write still in flight.
  saver.flush(true);
  assert.deepEqual([sent(), calls[1].keepalive], [[1, 3], true]);
  calls[0].resolve();
  calls[1].resolve();
  await settle();
  saver.flush();
  assert.deepEqual(sent(), [1, 3], "a place already sent is not sent twice");

  // A transient failure, from the place or from shared progress, is retried with the same place.
  saver.queue({ n: 4 }, true);
  saver.flush();
  calls[2].reject(fail(500));
  await settle();
  assert.deepEqual(events, ["troubled"]);
  saver.flush();
  assert.deepEqual(sent(), [1, 3, 4, 4]);
  // A newer place waiting when a write fails is the one retried.
  saver.queue({ n: 5 });
  calls[3].reject(new TypeError("network"));
  await settle();
  saver.flush();
  assert.deepEqual(sent(), [1, 3, 4, 4, 5]);
  calls[4].resolve();
  await settle();
  // A place the server calls invalid is dropped, not retried.
  saver.queue({ n: 6 }, true);
  saver.flush();
  calls[5].reject(fail(400));
  await settle();
  saver.flush();
  assert.deepEqual(sent(), [1, 3, 4, 4, 5, 6]);

  // Forgetting waits for the write in flight, and neither that write's place nor one observed meanwhile comes back.
  saver.queue({ n: 7 }, true);
  saver.flush();
  const forgetting = saver.forget();
  saver.queue({ n: 8 }, true);
  saver.flush(true);
  await settle();
  assert.deepEqual([sent().at(-1), events.includes("remove")], [7, false], "the delete has not been sent while a save is in flight");
  calls[6].reject(fail(503));
  await forgetting;
  assert.equal(events.at(-1), "remove");
  saver.flush();
  await settle();
  assert.deepEqual(sent(), [1, 3, 4, 4, 5, 6, 7], "nothing is written after the delete until the reader moves again");
  // Later movement is saved again.
  saver.queue({ n: 9 }, true);
  saver.flush();
  assert.equal(sent().at(-1), 9);

  // A refusal stops saving for good and is reported once.
  calls[7].reject(fail(401));
  await settle();
  assert.equal(events.at(-1), "refused 401");
  saver.queue({ n: 10 }, true);
  saver.flush(true);
  assert.equal(calls.length, 8);
  assert.equal(events.filter((event) => event === "troubled").length, 2, "each run of failures is announced once");
  saver.stop();
});

test("the vendored Foliate modules are byte-for-byte the pinned source and recorded in the notice", () => {
  const notice = readFileSync(new URL("../public/vendor/NOTICE.md", import.meta.url), "utf8");
  for (const name of ["view.js", "epub.js", "epubcfi.js", "progress.js", "overlayer.js", "text-walker.js", "paginator.js", "fixed-layout.js"]) {
    const vendored = readFileSync(new URL("../public/vendor/foliate/" + name, import.meta.url));
    assert.ok(notice.includes(createHash("sha256").update(vendored).digest("hex")), name + " checksum is missing from NOTICE.md");
    const pinned = new URL("../../ThirdParty/foliate-js/" + name, import.meta.url);
    if (existsSync(pinned)) assert.ok(vendored.equals(readFileSync(pinned)), name + " differs from ThirdParty/foliate-js");
  }
  // The reader constructs Foliate's EPUB class and <foliate-view>; this guards against quietly swapping the engine out.
  const view = readFileSync(new URL("../public/reader/epub-view.mjs", import.meta.url), "utf8");
  assert.match(view, /from "\.\.\/vendor\/foliate\/epub\.js"/u);
  assert.match(view, /vendor\/foliate\/view\.js/u);
  assert.match(view, /createElement\("foliate-view"\)/u);
});

test("static assets come from a fixed table and only the reader page gets the reader policy", async (t) => {
  const assets = publicAssets();
  assert.ok(assets.has("/reader/") && assets.has("/reader/reader.mjs") && assets.has("/vendor/foliate/view.js") && assets.has("/vendor/pdfjs/pdf.worker.mjs"));
  assert.ok([...assets.keys()].every((path) => /^\/(?:[A-Za-z0-9][A-Za-z0-9._-]*\/)*[A-Za-z0-9][A-Za-z0-9._-]*$|^\/(?:reader\/)?$/u.test(path)));
  assert.ok(![...assets.keys()].some((path) => /\.(?:map|html|json|sqlite|sql)$/u.test(path)));
  assert.ok(!/unsafe-eval|wasm-unsafe-eval|script-src[^;]*(?:unsafe-inline|blob:|data:|\*)/u.test(readerPolicy), readerPolicy);
  assert.match(readerPolicy, /script-src 'self';/u);
  // Chapters are blob: frames that inherit this policy with the reader page as their only ancestor, so that page must be allowed and nothing else.
  const directive = (policy, name) => policy.split(";").map((part) => part.trim()).find((part) => part.startsWith(name + " "));
  assert.equal(directive(readerPolicy, "frame-ancestors"), "frame-ancestors 'self'");
  assert.equal(directive(readerPolicy, "frame-src"), "frame-src blob:");
  assert.equal(directive(chapterPolicy, "script-src"), "script-src 'none'");
  assert.equal(directive(chapterPolicy, "frame-ancestors"), undefined, "a meta policy cannot carry frame-ancestors; the inherited header governs it");

  const lab = await startLab({ mediaDirectory: null });
  t.after(lab.stop);
  const base = origin(lab.server);
  const strict = "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
  const home = await fetch(base + "/");
  assert.equal(home.headers.get("Content-Security-Policy"), strict);
  const reader = await fetch(base + "/reader/");
  assert.equal(reader.status, 200);
  assert.equal(reader.headers.get("Content-Security-Policy"), readerPolicy);
  assert.equal(directive(home.headers.get("Content-Security-Policy"), "frame-ancestors"), "frame-ancestors 'none'", "only the reader page may be an ancestor, and only of itself");
  assert.match(reader.headers.get("Content-Type"), /^text\/html/u);
  assert.equal(reader.headers.get("X-Content-Type-Options"), "nosniff");
  for (const path of ["/reader/reader.mjs", "/vendor/foliate/paginator.js", "/vendor/pdfjs/pdf.worker.mjs", "/app.mjs", "/v1/discovery"]) {
    const response = await fetch(base + path);
    assert.equal(response.status, 200, path);
    assert.equal(response.headers.get("Content-Security-Policy"), strict, path);
  }
  assert.match((await fetch(base + "/vendor/foliate/view.js")).headers.get("Content-Type"), /^text\/javascript/u);
  for (const path of ["/reader", "/reader/index.html", "/reader/../../src/worker.mjs", "/reader/%2e%2e/%2e%2e/package.json", "/package.json", "/src/worker.mjs",
    "/vendor/", "/vendor/foliate", "/.env", "/data/book-club.sqlite", "/migrations/0010_reader.sql", "/reader//reader.mjs", "/reader/reader.mjs/", "/vendor/pdfjs/pdf.mjs.map"]) {
    assert.equal((await fetch(base + path)).status, 404, path);
  }
  assert.equal((await fetch(base + "/reader/", { method: "POST" })).status, 404);
  const tagged = await fetch(base + "/reader/reader.css");
  const cached = await fetch(base + "/reader/reader.css", { headers: { "If-None-Match": tagged.headers.get("ETag") } });
  assert.equal(cached.status, 304);

  // Without hosted media (the Worker runtime) positions answer "unavailable" and the feature is not advertised.
  const member = await lab.account("No Media");
  const unavailable = await member.request(`clubs/${crypto.randomUUID()}/reads/${crypto.randomUUID()}/position`);
  assert.equal(unavailable.code, "reader_unavailable");
  assert.ok(!(await lab.anonymous("discovery")).features.includes("reader-positions"));
});

test("saved positions are private, validated, bound to the current copy and removed with access", async (t) => {
  const lab = await startLab();
  t.after(lab.stop);
  assert.ok((await lab.anonymous("discovery")).features.includes("reader-positions"), "worker.mjs must register readerRoutes; see reader-integration.txt");
  const host = await lab.account("Host", { host: true });
  const [ada, ben, outsider] = await Promise.all([lab.account("Ada"), lab.account("Ben"), lab.account("Outsider")]);
  const { club, read, copy } = await lab.clubWithCopy(host, "epub");
  await lab.join(ada, host, club);
  await lab.join(ben, host, club);
  const position = read + "/position";
  const cfi = "epubcfi(/6/4!/4/2/10,/1:0,/1:42)";
  const valid = { copyID: copy.id, fileIndex: 0, kind: "epub", fraction: 0.25, locator: cfi };

  assert.deepEqual(await ada.request(position, "GET", undefined, 200), { position: null });
  for (const [change, status] of [
    [{ fraction: 1.5 }, 400], [{ fraction: -0.1 }, 400], [{ fraction: "0.5" }, 400], [{ kind: "pdf" }, 400], [{ kind: "audio" }, 400],
    [{ kind: "html" }, 400], [{ locator: "7:0.5" }, 400], [{ locator: "epubcfi(/6/4 <script>)" }, 400], [{ locator: "epubcfi(" + "/2".repeat(1100) + ")" }, 400],
    [{ locator: null }, 400], [{ page: 3 }, 400], [{ audioSeconds: 4 }, 400], [{ fileIndex: 1 }, 400], [{ fileIndex: -1 }, 400], [{ fileIndex: "0" }, 400],
    [{ copyID: crypto.randomUUID() }, 409], [{ copyID: 7 }, 400],
  ]) {
    const refused = await ada.request(position, "PUT", { ...valid, ...change });
    assert.ok(refused.error, JSON.stringify(change));
    await ada.request(position, "PUT", { ...valid, ...change }, status);
  }
  assert.deepEqual(await ada.request(position, "GET", undefined, 200), { position: null });

  const saved = (await ada.request(position, "PUT", valid, 200)).position;
  assert.deepEqual({ ...saved, updatedAt: 0 }, { copyID: copy.id, fileIndex: 0, kind: "epub", fraction: 0.25, page: null, locator: cfi, audioSeconds: null,
    observedAt: saved.observedAt, updatedAt: 0 });
  assert.ok(Math.abs(saved.observedAt - Date.now()) < 5_000 && saved.observedAt === saved.updatedAt, "a write without observedAt is ordered by the server's clock");
  assert.deepEqual((await ada.request(position, "GET", undefined, 200)).position, saved);
  // The identity always comes from the session: a body cannot write for someone else, and nobody else can read the row.
  await ben.request(position, "PUT", { ...valid, fraction: 0.9, accountID: ada.id, account_id: ada.id }, 200);
  assert.equal((await ada.request(position, "GET", undefined, 200)).position.fraction, 0.25);
  assert.equal((await ben.request(position, "GET", undefined, 200)).position.fraction, 0.9);
  assert.deepEqual(await host.request(position, "GET", undefined, 200), { position: null });
  assert.deepEqual(await lab.admin.request(position, "GET", undefined, 200), { position: null });
  await outsider.request(position, "GET", undefined, 404);
  await outsider.request(position, "PUT", valid, 404);
  await outsider.request(position, "DELETE", undefined, 404);
  await lab.anonymous(position, "GET", undefined, 401);
  const readDetail = JSON.stringify(await host.request(read, "GET", undefined, 200)) + JSON.stringify(await host.request(club, "GET", undefined, 200));
  assert.ok(!readDetail.includes("epubcfi") && !readDetail.includes('"locator"'), "club data must not carry anyone's reading position");
  assert.deepEqual((await host.request(read, "GET", undefined, 200)).progress, [], "saving a place must not share progress");

  // Browser sessions need the CSRF token for writes, like every other route.
  const browser = await fetch(origin(lab.server) + "/v1/browser/sessions", { method: "POST",
    headers: { "Content-Type": "application/json", Origin: origin(lab.server) }, body: JSON.stringify({ username: ada.username, password: ada.password }) });
  const cookie = browser.headers.getSetCookie()[0].split(";")[0];
  const viaCookie = (init = {}) => fetch(origin(lab.server) + "/v1/" + position, { ...init,
    headers: { Cookie: cookie, Origin: origin(lab.server), "Content-Type": "application/json", ...init.headers } });
  assert.equal((await viaCookie({ method: "PUT", body: JSON.stringify(valid) })).status, 403);
  const { csrfToken } = await (await fetch(origin(lab.server) + "/v1/me", { headers: { Cookie: cookie } })).json();
  assert.equal((await viaCookie({ method: "PUT", body: JSON.stringify({ ...valid, fraction: 0.3 }), headers: { "X-CSRF-Token": csrfToken } })).status, 200);
  assert.equal((await (await viaCookie()).json()).position.fraction, 0.3);

  // Revocation during a slow request body: the membership check passed, the write must still be refused.
  const encoder = new TextEncoder();
  const text = JSON.stringify({ ...valid, fraction: 0.99 });
  let finish;
  const slow = fetch(origin(lab.server) + "/v1/" + position, { method: "PUT", duplex: "half",
    headers: { Authorization: "Bearer " + ben.token, "Content-Type": "application/json" },
    body: new ReadableStream({ start(controller) {
      controller.enqueue(encoder.encode(text.slice(0, 10)));
      finish = () => { controller.enqueue(encoder.encode(text.slice(10))); controller.close(); };
    } }) });
  await new Promise((resolve) => setTimeout(resolve, 150));
  await host.request(club + "/members/" + ben.id, "DELETE", undefined, 200);
  finish();
  const raced = await slow;
  assert.equal(raced.status, 409, JSON.stringify(await raced.clone().json()));
  await ben.request(position, "GET", undefined, 404);
  const DB = openDatabase(lab.database);
  t.after(() => DB.close());
  const rowsFor = (account) => DB.prepare("SELECT count(*) AS n FROM reader_positions WHERE account_id = ?").bind(account.id).first().n;
  assert.equal(rowsFor(ben), 0, "a removed member's place is deleted with the membership");
  assert.equal(rowsFor(ada), 1);

  // A write whose authority vanished after the route's checks changes nothing and says so, including a delete with nothing to delete.
  const stale = (method, account, tokenHash) => readerRoutes({ method, path: [...position.split("/")], env: { DB, CLUB_MEDIA: {} }, user: account.id,
    tokenHash, now: Date.now(), requireMembership: async () => ({}), requireRead: async () => ({}),
    sql: (query, ...args) => DB.prepare(query).bind(...args),
    first(query, ...args) { return this.sql(query, ...args).first(); }, run(query, ...args) { return this.sql(query, ...args).run(); } });
  await assert.rejects(stale("DELETE", ada, "0".repeat(64)), (error) => error.status === 409);
  await assert.rejects(stale("DELETE", outsider, "0".repeat(64)), (error) => error.status === 409);
  assert.equal((await ada.request(position, "GET", undefined, 200)).position.fraction, 0.3, "a refused delete leaves the row alone");

  // Places are ordered by when the reader was there (observedAt), not by the order their requests arrive or finish.
  // Every earlier write in this test was stamped by the server, so these times start from now and step by a millisecond.
  const base = Date.now();
  const observe = (fraction, observedAt, expected = 200) => ada.request(position, "PUT", { ...valid, fraction, observedAt }, expected);
  assert.deepEqual((({ fraction, observedAt }) => [fraction, observedAt])((await observe(0.8, base + 2)).position), [0.8, base + 2]);
  const late = (await observe(0.2, base + 1)).position;
  assert.deepEqual([late.fraction, late.observedAt], [0.8, base + 2], "an older place arriving later is answered with the stored, newer one");
  assert.equal((await ada.request(position, "GET", undefined, 200)).position.fraction, 0.8);
  assert.equal((await observe(0.81, base + 2)).position.fraction, 0.81, "the same observation time is accepted, so a retry is harmless");
  // A real overlap: the older place's request is already in flight when the newer one arrives and completes.
  const olderText = JSON.stringify({ ...valid, fraction: 0.3, observedAt: base + 3 });
  let finishOlder;
  const older = fetch(origin(lab.server) + "/v1/" + position, { method: "PUT", duplex: "half",
    headers: { Authorization: "Bearer " + ada.token, "Content-Type": "application/json" },
    body: new ReadableStream({ start(controller) {
      controller.enqueue(encoder.encode(olderText.slice(0, 10)));
      finishOlder = () => { controller.enqueue(encoder.encode(olderText.slice(10))); controller.close(); };
    } }) });
  await new Promise((resolve) => setTimeout(resolve, 150));
  assert.equal((await observe(0.9, base + 4)).position.fraction, 0.9);
  finishOlder();
  const overlapped = await older;
  assert.equal(overlapped.status, 200);
  assert.equal((await overlapped.json()).position.fraction, 0.9, "the request that started first but carried the older place does not win by finishing last");
  assert.deepEqual((({ fraction, observedAt }) => [fraction, observedAt])((await ada.request(position, "GET", undefined, 200)).position), [0.9, base + 4]);
  // observedAt is bounded like shared progress: a valid time no more than two minutes ahead of the server.
  for (const observedAt of [Date.now() + 600_000, -5, 0, 1.5, "now", {}]) await observe(0.95, observedAt, 400);
  assert.equal((await ada.request(position, "GET", undefined, 200)).position.fraction, 0.9);
  // Without observedAt (older clients) the server's time is used, which is newer than every place stored above.
  assert.equal((await ada.request(position, "PUT", { ...valid, fraction: 0.5 }, 200)).position.fraction, 0.5);
  assert.equal((await observe(0.1, base + 5)).position.fraction, 0.5);
  // No live session, no write, whatever the observation time.
  const sessionless = { method: "PUT", path: [...position.split("/")], env: { DB, CLUB_MEDIA: {} }, user: ada.id, tokenHash: "0".repeat(64), now: Date.now(),
    requireMembership: async () => ({}), requireRead: async () => ({}), body: async () => ({ ...valid, fraction: 0.6, observedAt: Date.now() }),
    sql: (query, ...args) => DB.prepare(query).bind(...args),
    first(query, ...args) { return this.sql(query, ...args).first(); }, run(query, ...args) { return this.sql(query, ...args).run(); } };
  await assert.rejects(readerRoutes(sessionless), (error) => error.status === 409);
  assert.equal(DB.prepare("SELECT fraction FROM reader_positions WHERE account_id = ?").bind(ada.id).first().fraction, 0.5);

  await ada.request(position, "DELETE", undefined, 200);
  await ada.request(position, "DELETE", undefined, 200);
  assert.deepEqual(await ada.request(position, "GET", undefined, 200), { position: null });

  // Replacing the hosted copy invalidates every place saved against the old one.
  await ada.request(position, "PUT", valid, 200);
  const replacement = await lab.importCopy(host, club, read, "pdf");
  assert.notEqual(replacement.id, copy.id);
  assert.deepEqual(await ada.request(position, "GET", undefined, 200), { position: null });
  assert.equal((await ada.request(position, "PUT", valid, 409)).code, "copy_changed");
  await ada.request(position, "PUT", { copyID: replacement.id, fileIndex: 0, kind: "epub", fraction: 0.1, locator: cfi }, 400);
  await ada.request(position, "PUT", { copyID: replacement.id, fileIndex: 0, kind: "pdf", fraction: 0.5, page: 0 }, 400);
  await ada.request(position, "PUT", { copyID: replacement.id, fileIndex: 0, kind: "pdf", fraction: 0.5, page: 2.5 }, 400);
  assert.equal((await ada.request(position, "PUT", { copyID: replacement.id, fileIndex: 0, kind: "pdf", fraction: 0.5, page: 2 }, 200)).position.page, 2);
  await host.request(read + "/copy", "DELETE", undefined, 200);
  assert.deepEqual(await ada.request(position, "GET", undefined, 200), { position: null });
  assert.equal(DB.prepare("SELECT count(*) AS n FROM reader_positions").bind().first().n, 0);

  // Audio positions name a track and a time inside it. The manifest carries Audiobookshelf's own timing.
  const audio = await lab.clubWithCopy(host, "audio");
  await lab.join(ada, host, audio.club);
  const track = { copyID: audio.copy.id, fileIndex: 1, kind: "audio", fraction: 0.7, audioSeconds: 12.5 };
  assert.equal(audio.copy.files.length, 2);
  // The reader's `file` parameter and saved fileIndex rely on a file's index being its position in the manifest.
  assert.deepEqual(audio.copy.files.map(({ index }) => index), [0, 1]);
  const timeline = Timeline.providerTimeline(audio.copy.files, audio.copy.timing);
  assert.deepEqual(timeline.chapters.map(({ title }) => title), ["Setting out", "The long middle", "Arrival"]);
  assert.equal(timeline.starts[1], audio.copy.timing.tracks[0].duration);
  assert.equal(Timeline.chapterAt(timeline, Timeline.bookTime(timeline, 1, 12.5)).title, "Arrival");
  // An unknown whole-book fraction is allowed for audio only; the track position stays exact.
  assert.deepEqual((({ fraction, audioSeconds, fileIndex }) => [fraction, audioSeconds, fileIndex])(
    (await ada.request(audio.read + "/position", "PUT", { ...track, fraction: null }, 200)).position), [null, 12.5, 1]);
  assert.equal((await ada.request(audio.read + "/position", "GET", undefined, 200)).position.fraction, null);
  const { schemas } = JSON.parse(readFileSync(new URL("../protocol/openapi.json", import.meta.url), "utf8")).components;
  assert.deepEqual([schemas.ReaderPosition.properties.fraction.type, schemas.ReaderPositionInput.properties.fraction.type], [["number", "null"], ["number", "null"]]);
  await ada.request(position, "PUT", { ...valid, fraction: null }, 400);
  await ada.request(audio.read + "/position", "PUT", { ...track, fileIndex: 2 }, 400);
  await ada.request(audio.read + "/position", "PUT", { ...track, audioSeconds: -1 }, 400);
  await ada.request(audio.read + "/position", "PUT", { ...track, kind: "epub", locator: cfi, audioSeconds: undefined }, 400);
  assert.equal((await ada.request(audio.read + "/position", "PUT", track, 200)).position.audioSeconds, 12.5);
  // Leaving the club, deleting the club and deleting the account all take the saved place with them.
  await ada.request(audio.club + "/leave", "POST", {}, 200);
  assert.equal(DB.prepare("SELECT count(*) AS n FROM reader_positions").bind().first().n, 0);
  await host.request(audio.read + "/position", "PUT", { ...track, fileIndex: 0 }, 200);
  await host.request(audio.club, "DELETE", undefined, 200);
  assert.equal(DB.prepare("SELECT count(*) AS n FROM reader_positions").bind().first().n, 0);
});
