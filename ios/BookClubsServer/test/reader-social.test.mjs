import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { anchorFor, audienceOf, createPoller, draftProblems, gateFor, limits, linkedMoment, locatorPattern, mergePages, momentRequest,
  momentsQuery, placeOf, quoteFrom, replyRequest, size } from "../public/reader/passages.mjs";

const source = (name) => readFileSync(new URL("../public/reader/" + name, import.meta.url), "utf8");
const copy = { id: "copy-1", files: [{ index: 0, contentType: "application/epub+zip" }, { index: 1, contentType: "application/pdf" }] };
const locator = "epubcfi(/6/4!/4/2/1:0,/1:12)";
const steps = [{ id: "a", label: "Part one", trackPosition: 0.3 }, { id: "b", label: "Part two", trackPosition: 0.7 }, { id: "c", label: "The end", trackPosition: 1 }];

test("a selection becomes a bounded plain quote and says when it was shortened", () => {
  assert.deepEqual(quoteFrom("  The lan­tern\tswung.\r\n\r\n  It was   late. \u0007"), { quote: "The lantern swung.\nIt was late.", shortened: false, selected: 31 });
  assert.deepEqual(quoteFrom(" \n\t "), { quote: "", shortened: false, selected: 0 });
  assert.equal(quoteFrom("x".repeat(limits.quote)).shortened, false, "exactly the limit is kept whole");

  const long = quoteFrom(("lantern ".repeat(100)).trim());
  assert.equal(long.shortened, true);
  assert.equal(long.selected, 799);
  assert.ok(size(long.quote) <= limits.quote);
  assert.match(long.quote, /lantern…$/u, "the cut falls on a word break and is marked");

  const unbroken = quoteFrom("é".repeat(700));
  assert.equal([...unbroken.quote].length, limits.quote, "a selection without breaks is cut at the limit, ellipsis included");
  // Counted as the server counts: code points after NFC.
  assert.equal([...quoteFrom("𝔘".repeat(650)).quote].length, limits.quote);
  assert.equal(size("é"), 1);
  assert.equal(size("  𝔘𝔘  "), 2);
});

test("an anchor is only made for an EPUB file of the open copy with a CFI the server accepts", () => {
  assert.deepEqual(anchorFor(copy, 0, locator), { copyID: "copy-1", fileIndex: 0, locator });
  assert.equal(anchorFor(copy, 1, locator), null, "a PDF has no passages");
  assert.equal(anchorFor(copy, 2, locator), null);
  assert.equal(anchorFor(null, 0, locator), null);
  for (const bad of [null, "", "/6/4", "epubcfi()", "epubcfi(/6/4 )", 'epubcfi(/6/4[a"b])', "epubcfi(/6/4[<b>])", "epubcfi(/6/4)\n", "epubcfi(" + "/2".repeat(1001) + ")"]) {
    assert.equal(anchorFor(copy, 0, bad), null, String(bad));
  }
  assert.ok(locatorPattern.test("epubcfi(/6/14[chap05]!/4/2[intro]/3:0,/5:22)"));
});

test("a passage is only navigable when it is unconcealed, current, and in the open file of the open copy", () => {
  const moment = (passage, extra = {}) => ({ id: "m", concealed: false, passage, ...extra });
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 0, locator, current: true }), copy, 0), "here");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 0, locator, current: true }), copy, 1), "other-file", "open as the PDF part");
  assert.equal(placeOf(moment({ copyID: "copy-0", fileIndex: null, locator: null, current: false }), copy, 0), "earlier-copy");
  assert.equal(placeOf(moment({ copyID: "copy-0", fileIndex: 0, locator, current: true }), copy, 0), "earlier-copy", "a copy id that is not the open copy is never followed");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 0, locator, current: false }), copy, 0), "earlier-copy");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 1, locator, current: true }), copy, 0), "unusable", "anchors never point into a PDF");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 0, locator: "javascript:alert(1)", current: true }), copy, 0), "unusable");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 9, locator, current: true }), copy, 0), "unusable");
  assert.equal(placeOf(moment(null), copy, 0), "none");
  assert.equal(placeOf(moment(null, { concealed: true }), copy, 0), "concealed");
  assert.equal(placeOf(moment({ copyID: "copy-1", fileIndex: 0, locator, current: true }, { concealed: true }), copy, 0), "concealed",
    "a concealed moment is never located, whatever it carries");
});

test("the default spoiler gate is the first checkpoint at or after the passage, and never a guess when that is unknown", () => {
  assert.equal(gateFor(steps, new Set(), 0.1), "a");
  assert.equal(gateFor(steps, new Set(["a", "b"]), 0.1), "a", "the passage decides, not how far the reader has checked in");
  assert.equal(gateFor(steps, new Set(), 0.3), "a");
  assert.equal(gateFor(steps, new Set(), 0.31), "b");
  assert.equal(gateFor(steps, new Set(), 1), "c");
  const unplaced = steps.map(({ id, label }) => ({ id, label, trackPosition: null }));
  assert.equal(gateFor(unplaced, new Set(["a"]), 0.9), "b", "without positions it is the reader's next checkpoint");
  assert.equal(gateFor(unplaced, new Set(["a"]), 0.9, true), null, "away from their own place the reader must choose");
  assert.equal(gateFor(unplaced, new Set(["a", "b", "c"]), 0.9), null);
  assert.equal(gateFor([], new Set(), 0.5), null);
  assert.equal(gateFor([steps[0], { id: "z", label: "Loose", trackPosition: null }], new Set(), 0.9), "a", "partly placed plans fall back to the next checkpoint");
});

test("a draft cannot be reviewed while empty, oversized, or a spoiler without its checkpoint", () => {
  const draft = { quote: "The lantern swung.", body: "Why now?", spoiler: true, checkpointID: "a" };
  assert.deepEqual(draftProblems(draft), {});
  assert.deepEqual(Object.keys(draftProblems({ quote: " ", body: "\n", spoiler: true, checkpointID: "" })), ["quote", "body", "checkpoint"]);
  assert.deepEqual(draftProblems({ ...draft, spoiler: false, checkpointID: "" }), {}, "an open conversation needs no checkpoint");
  assert.match(draftProblems({ ...draft, quote: "q".repeat(limits.quote + 7) }).quote, /7 characters over the 600 limit/u);
  assert.match(draftProblems({ ...draft, body: "b".repeat(limits.body + 1) }).body, /1 characters over the 1000 limit/u);
  assert.deepEqual(draftProblems({ ...draft, quote: "q".repeat(limits.quote), body: "b".repeat(limits.body) }), {});
});

test("what is posted is exactly the reviewed draft and its anchor, and nothing about the reader's own place", () => {
  const anchor = anchorFor(copy, 0, locator);
  const request = momentRequest({ quote: " The lantern swung. ", body: " Why now? ", spoiler: true, checkpointID: "a" }, anchor);
  assert.deepEqual(request, { kind: "quote", body: "Why now?", quote: "The lantern swung.", checkpointID: "a", isSpoiler: true, passage: anchor });
  assert.deepEqual(Object.keys(request).sort(), ["body", "checkpointID", "isSpoiler", "kind", "passage", "quote"]);
  assert.deepEqual(Object.keys(request.passage).sort(), ["copyID", "fileIndex", "locator"]);
  assert.equal(momentRequest({ quote: "q", body: "b", spoiler: true, checkpointID: "" }, anchor).isSpoiler, false, "no checkpoint, no spoiler flag the server would refuse");
  assert.equal(momentRequest({ quote: "q", body: "b", spoiler: false, checkpointID: "" }, anchor).checkpointID, null);
  assert.deepEqual(replyRequest("root", " Agreed. "), { kind: "reply", body: "Agreed.", parentID: "root" });
  assert.match(audienceOf({ spoiler: true, checkpointID: "b" }, steps), /checked in at “Part two”/u);
  assert.match(audienceOf({ spoiler: false, checkpointID: "b" }, steps), /Every member/u);
  assert.match(audienceOf({ spoiler: true, checkpointID: "gone" }, steps), /Every member/u, "the confirmation never promises a gate that will not be sent");
});

test("links, list queries and pages are read strictly", () => {
  const id = "0a1b2c3d-0000-4000-8000-00000000abcd";
  assert.equal(linkedMoment(new URLSearchParams({ moment: id })), id);
  for (const bad of ["", "general", id.toUpperCase(), id + "/../x", "<script>"]) assert.equal(linkedMoment(new URLSearchParams({ moment: bad })), null, bad);
  assert.equal(linkedMoment(new URLSearchParams()), null);
  assert.equal(momentsQuery(), "moments?passages=current");
  assert.equal(momentsQuery({ reveal: true, before: "17.abc" }), "moments?passages=current&reveal=true&before=17.abc");
  assert.deepEqual(mergePages([{ id: 1 }, { id: 2 }], [{ id: 2 }, { id: 3 }, { id: 3 }]).map(({ id }) => id), [1, 2, 3]);
});

test("refreshing runs only while the panel is open, a bounded number of times, and backs off on failure", async () => {
  const timers = [];
  const setTimer = (run, delay) => { timers.push({ run, delay }); return timers.length; };
  const clearTimer = (handle) => { if (handle) timers[handle - 1] = null; };
  const fire = async () => {
    const pending = timers.findLast(Boolean);
    timers[timers.indexOf(pending)] = null;
    await pending.run();
  };
  let active = true;
  let loads = 0;
  let outcome = () => {};
  const poller = createPoller({ load: async () => { loads += 1; outcome(); }, active: () => active, interval: 1000, rounds: 3, setTimer, clearTimer });
  assert.equal(poller.waiting, false, "nothing is scheduled until the panel is opened");

  poller.touch();
  assert.equal(timers.findLast(Boolean).delay, 1000);
  await fire();
  await fire();
  await fire();
  assert.equal(loads, 3);
  assert.equal(poller.waiting, false, "the rounds are spent, so it stops until the reader does something");

  poller.touch();
  outcome = () => { throw Object.assign(new Error("offline"), { status: 503 }); };
  await fire();
  assert.equal(timers.findLast(Boolean).delay, 2000, "a failure doubles the wait");
  await fire();
  assert.equal(timers.findLast(Boolean).delay, 4000);
  outcome = () => {};
  poller.touch();
  assert.equal(timers.findLast(Boolean).delay, 1000);

  active = false;
  await fire();
  assert.equal(loads, 5, "a closed or hidden panel is not refreshed");
  assert.equal(poller.waiting, false);
  active = true;
  poller.wake();
  assert.equal(poller.waiting, true);
  poller.pause();
  assert.equal(poller.waiting, false);

  poller.touch();
  outcome = () => { throw Object.assign(new Error("signed out"), { status: 401 }); };
  await fire();
  assert.equal(poller.waiting, false, "a refusal ends refreshing");
  poller.touch();
  poller.stop();
  poller.touch();
  assert.equal(poller.waiting, false);
});

test("the reader never builds markup from conversation text and leaves the page's defences alone", () => {
  for (const name of ["conversations.mjs", "passages.mjs", "reader.mjs", "epub-view.mjs", "dom.mjs"]) {
    assert.doesNotMatch(source(name), /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\(|new Function|DOMParser|srcdoc/u, name);
  }
  const page = source("index.html");
  assert.doesNotMatch(page, /<script(?![^>]*\bsrc="\/reader\/reader\.mjs")|\son[a-z]+=|style=/u, "no inline script, handler or style enters the reader page");
  assert.match(page, /id="selection"[^>]*role="group"[^>]*hidden/u, "the selection control starts hidden");
  assert.match(page, />Discuss selected passage</u);
  const talk = source("conversations.mjs");
  assert.ok(!/\/position|\/progress|\/sharing|\/presence|\/complete/u.test(talk), "conversations.mjs must not write places, progress, sharing, presence or check-ins");
  assert.match(source("epub-view.mjs"), /view\.getCFI\(index, range\)/u, "anchors come from Foliate's CFI for the rendered chapter");
});
