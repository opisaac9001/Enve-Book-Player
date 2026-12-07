// Passage conversations without the DOM: quote bounds, anchors, the spoiler gate, drafts and the refresh schedule.

export const limits = { quote: 600, body: 1000 };
// A CFI Foliate wrote for this reader's sanitised chapters, never one from a source file.
export const locatorPattern = /^epubcfi\([^\u0000- \u007f"'<>\\]{1,2000}\)$/u;
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/u;

// Counted as the server counts: code points after NFC and trimming.
export const size = (text) => [...text.normalize("NFC").trim()].length;

// Soft hyphens and controls dropped, spaces collapsed, paragraphs kept as line breaks.
export function quoteFrom(selected) {
  const plain = String(selected ?? "").normalize("NFC").replace(/[­​﻿]/gu, "")
    .replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/gu, "")
    .replace(/[^\S\n]*\n\s*/gu, "\n").replace(/[^\S\n]+/gu, " ").trim();
  const points = [...plain];
  if (points.length <= limits.quote) return { quote: plain, shortened: false, selected: points.length };
  const head = points.slice(0, limits.quote - 1).join("");
  const stop = Math.max(head.lastIndexOf(" "), head.lastIndexOf("\n"));
  return { quote: (stop > head.length - 80 ? head.slice(0, stop) : head).trimEnd() + "…", shortened: true, selected: points.length };
}

export function anchorFor(copy, fileIndex, locator) {
  const file = copy?.files?.[fileIndex];
  if (!copy?.id || !file || file.index !== fileIndex || file.contentType !== "application/epub+zip") return null;
  if (typeof locator !== "string" || !locatorPattern.test(locator)) return null;
  return { copyID: copy.id, fileIndex, locator };
}

// Only "here" may be navigated to.
export function placeOf(moment, copy, fileIndex) {
  const passage = moment?.passage;
  if (moment?.concealed) return "concealed";
  if (!passage || typeof passage !== "object") return "none";
  if (passage.current !== true || !copy?.id || passage.copyID !== copy.id) return "earlier-copy";
  if (!Number.isInteger(passage.fileIndex) || typeof passage.locator !== "string" || !locatorPattern.test(passage.locator)) return "unusable";
  const file = copy.files?.[passage.fileIndex];
  if (!file || file.index !== passage.fileIndex || file.contentType !== "application/epub+zip") return "unusable";
  return passage.fileIndex === fileIndex ? "here" : "other-file";
}

// First checkpoint at or after the passage; without positions, the reader's next one unless they are away from their place.
export function gateFor(checkpoints, completedIDs, fraction, away = false) {
  const placed = checkpoints.filter(({ trackPosition }) => Number.isFinite(trackPosition));
  if (Number.isFinite(fraction) && placed.length === checkpoints.length && checkpoints.length) {
    return checkpoints.find(({ trackPosition }) => trackPosition >= fraction)?.id ?? null;
  }
  return away ? null : checkpoints.find(({ id }) => !completedIDs.has(id))?.id ?? null;
}

export function draftProblems({ quote, body, spoiler, checkpointID }) {
  const problems = {};
  const quoteSize = size(quote);
  const bodySize = size(body);
  if (!quoteSize) problems.quote = "The quote is empty. Keep at least a few words of the passage.";
  else if (quoteSize > limits.quote) problems.quote = `The quote is ${quoteSize - limits.quote} characters over the ${limits.quote} limit. Trim it to continue.`;
  if (!bodySize) problems.body = "Write what you want to say about this passage.";
  else if (bodySize > limits.body) problems.body = `Your note is ${bodySize - limits.body} characters over the ${limits.body} limit.`;
  if (spoiler && !checkpointID) problems.checkpoint = "Choose the checkpoint this spoiler waits for, or turn spoiler protection off.";
  return problems;
}

export function momentRequest({ quote, body, spoiler, checkpointID }, anchor) {
  return { kind: "quote", body: body.normalize("NFC").trim(), quote: quote.normalize("NFC").trim(),
    checkpointID: checkpointID || null, isSpoiler: Boolean(spoiler && checkpointID), passage: anchor };
}

export function replyRequest(parentID, body) {
  return { kind: "reply", body: body.normalize("NFC").trim(), parentID };
}

export function audienceOf({ spoiler, checkpointID }, checkpoints) {
  const label = checkpoints.find(({ id }) => id === checkpointID)?.label;
  if (spoiler && label) return `Members who have checked in at “${label}” will see it. For everyone else it stays hidden until they check in there or choose to reveal spoilers.`;
  return "Every member of this club will see the quote and your note straight away, wherever they are in the book.";
}

export function linkedMoment(params) {
  const id = params.get("moment");
  return id && uuid.test(id) ? id : null;
}

export function momentsQuery({ reveal = false, before = null } = {}) {
  const query = new URLSearchParams({ passages: "current" });
  if (reveal) query.set("reveal", "true");
  if (before) query.set("before", before);
  return "moments?" + query;
}

export function mergePages(first, older) {
  const seen = new Set(first.map(({ id }) => id));
  return [...first, ...older.filter(({ id }) => !seen.has(id) && seen.add(id))];
}

// Bounded: `rounds` refreshes after the last touch(), backing off on failure.
export function createPoller({ load, active, interval = 30_000, rounds = 40, setTimer = setTimeout, clearTimer = clearTimeout }) {
  let timer = null;
  let remaining = 0;
  let failures = 0;
  let running = false;
  let stopped = false;

  const plan = () => {
    clearTimer(timer);
    timer = null;
    if (stopped || running || remaining <= 0 || !active()) return;
    timer = setTimer(tick, Math.min(300_000, interval * 2 ** failures));
  };

  async function tick() {
    timer = null;
    if (stopped || running || !active()) return;
    running = true;
    remaining -= 1;
    try {
      await load();
      failures = 0;
    } catch (error) {
      failures += 1;
      // A refusal won't improve by retrying.
      if ([401, 403, 404].includes(error?.status)) remaining = 0;
    } finally {
      running = false;
      plan();
    }
  }

  return {
    touch() { remaining = rounds; failures = 0; plan(); },
    wake: plan,
    pause() { clearTimer(timer); timer = null; },
    stop() { stopped = true; clearTimer(timer); timer = null; },
    get waiting() { return timer !== null; },
  };
}
