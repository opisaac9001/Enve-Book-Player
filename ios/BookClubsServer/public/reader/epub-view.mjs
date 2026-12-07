// EPUB surface: Foliate parses, paginates and reports CFIs; it is fed only through the loader in foliate-book.mjs.

import { EPUB } from "../vendor/foliate/epub.js";
import { Overlayer } from "../vendor/foliate/overlayer.js";
import "../vendor/foliate/view.js";
import { ArchiveError, ReaderError } from "./archive.mjs";
import { button, node, percent, select } from "./dom.mjs";
import { createBookLoader } from "./foliate-book.mjs";
import { locatorPattern } from "./passages.mjs";

const colors = { paper: ["#29271f", "#fffcf5", "#8a3a1c"], sepia: ["#3b2f1e", "#f6ead2", "#8a3a1c"], night: ["#ece5d3", "#24221b", "#f0a877"] };
const families = { serif: 'Georgia, "Iowan Old Style", "Times New Roman", serif', sans: 'system-ui, "Helvetica Neue", Arial, sans-serif' };
const startTimeout = 20_000;
const selectionPause = 350;
const markLimit = 200;
// Relocations Foliate makes itself, not the reader moving on.
const settling = new Set(["anchor", "navigation", "selection"]);

function bookStyles({ theme, size, family, leading, align }) {
  const [ink, paper, link] = colors[theme] ?? colors.paper;
  const face = families[family];
  return `
    html { color: ${ink} !important; background: ${paper} !important; font-size: ${size}% !important; ${face ? `font-family: ${face} !important;` : ""} }
    body { color: inherit !important; background: transparent !important; ${face ? "font-family: inherit !important;" : ""} }
    ${face ? "p, li, blockquote, dd, dt, td, th, div, span, h1, h2, h3, h4, h5, h6 { font-family: inherit !important; }" : ""}
    p, li, blockquote, dd, dt, td, th, div, span, h1, h2, h3, h4, h5, h6 { color: inherit !important; }
    ${leading === "publisher" ? "" : `p, li, blockquote, dd { line-height: ${leading} !important; }`}
    p, li, blockquote, dd { hyphens: auto; -webkit-hyphens: auto; overflow-wrap: break-word; ${align === "publisher" ? "" : `text-align: ${align} !important;`} }
    a:link, a:visited { color: ${link} !important; }
    img { max-width: 100%; height: auto; }
  `;
}

function flatten(items, depth, out) {
  for (const item of items ?? []) {
    if (out.length >= 2000) return out;
    if (item.href && item.label) out.push({ item, depth: Math.min(depth, 6) });
    flatten(item.subitems, depth + 1, out);
  }
  return out;
}

const text = (value) => (typeof value === "string" ? value : value && typeof value === "object" ? Object.values(value).find((entry) => typeof entry === "string") ?? "" : "");

export async function openEPUBView({ blob, stage, settings, saveSettings, lastLocation, lastFraction, onPlace, onMetadata, onSelection, onPassage, onEscape }) {
  // Font de-obfuscation needs WebCrypto, which browsers expose only on secure origins.
  const loader = await createBookLoader(blob, { deobfuscate: Boolean(globalThis.crypto?.subtle) });
  let book;
  try {
    book = await new EPUB(loader).init();
  } catch (error) {
    await loader.close();
    throw error instanceof ArchiveError ? error : new ArchiveError("The browser reader could not open this EPUB. Download it to read in another app.");
  }
  const view = document.createElement("foliate-view");
  stage.replaceChildren(view);
  await view.open(book);
  const fixed = view.isFixedLayout;
  // One controller per chapter document, ended with its frame.
  const chapters = new Map();
  const marks = new Set();
  let selection = null;
  let focused = null;
  // "jumping" until Foliate lands on a conversation's passage, then "settled" until the reader moves.
  let looking = null;
  const destroy = async () => {
    for (const controller of chapters.values()) controller.abort();
    chapters.clear();
    marks.clear();
    view.close();
    view.remove();
    book.destroy();
    await loader.close();
  };
  const creators = [book.metadata?.author].flat().filter(Boolean).map((entry) => text(entry.name ?? entry)).filter(Boolean);
  onMetadata({ author: creators.join(", ") });

  const contents = flatten(book.toc, 0, []);
  let place = null;
  // Chapter boundaries become tick marks on the slider, as in Grimmory's reader.
  const boundaries = view.getSectionFractions().filter((fraction) => fraction > 0.001 && fraction < 0.999);
  const ticks = boundaries.length <= 200 && node("datalist", { id: "reader-sections" }, boundaries.map((fraction) => node("option", { value: Math.round(fraction * 1000) })));
  const slider = node("input", { type: "range", min: 0, max: 1000, step: 1, value: 0, "aria-label": "Position in the book", list: ticks ? ticks.id : undefined });
  const caption = node("span", { "aria-live": "off" }, "");
  slider.addEventListener("change", () => {
    looking = null;
    view.goToFraction(Number(slider.value) / 1000).catch(() => {});
  });
  const backButton = button("↩ Back", () => { looking = null; view.history.back(); }, { hidden: true, "aria-label": "Back to where you were" });
  view.history.addEventListener("index-change", () => { backButton.hidden = !view.history.canGoBack; });

  const apply = () => {
    const { renderer } = view;
    if (fixed) {
      renderer.setAttribute("zoom", settings.fit === "width" ? "fit-width" : "fit-page");
      return;
    }
    renderer.setStyles(bookStyles(settings));
    for (const locator of marks) draw(locator);
    renderer.setAttribute("flow", settings.flow === "scrolled" ? "scrolled" : "paginated");
    renderer.setAttribute("max-column-count", settings.columns === "one" ? "1" : "2");
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) renderer.removeAttribute("animated");
    else renderer.setAttribute("animated", "");
  };

  const turn = (move) => () => {
    looking = null;
    return move();
  };
  const moves = { ArrowLeft: turn(() => view.goLeft()), ArrowRight: turn(() => view.goRight()), PageUp: turn(() => view.prev()), PageDown: turn(() => view.next()) };
  const key = (event) => {
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) return false;
    // Shift with an arrow or page key extends a selection; only Shift+Space turns the page.
    const move = event.key === " " ? (event.shiftKey ? moves.PageUp : moves.PageDown) : event.shiftKey ? null : moves[event.key];
    if (!move) return false;
    move();
    event.preventDefault();
    return true;
  };

  // Marks are Foliate's overlay; the book's document is untouched.
  const draw = (locator) => view.addAnnotation({ value: locator }).catch(() => {});
  view.addEventListener("draw-annotation", ({ detail }) => {
    const [, , accent] = colors[settings.theme] ?? colors.paper;
    detail.draw(detail.annotation.value === focused ? Overlayer.highlight : Overlayer.underline, { color: accent, width: 2 });
  });
  view.addEventListener("create-overlay", () => { for (const locator of marks) draw(locator); });
  view.addEventListener("show-annotation", ({ detail: { value, range } }) => {
    // A press that ends a selection is not opening a conversation.
    if (marks.has(value) && range?.startContainer?.ownerDocument?.getSelection()?.isCollapsed !== false) onPassage?.(value);
  });

  const choose = (next) => {
    if (next?.text === selection?.text && next?.locator === selection?.locator && next?.doc === selection?.doc) return;
    selection = next;
    // The page on screen, not the saved place.
    onSelection?.(next && { text: next.text, locator: next.locator, low: next.low, away: Boolean(looking),
      fraction: Number.isFinite(place?.fraction) ? Math.min(1, Math.max(0, place.fraction)) : null, chapter: place?.tocItem?.label ?? "" });
  };
  const selected = (doc, index) => {
    const chosen = doc.getSelection();
    if (!chosen?.rangeCount || chosen.isCollapsed) return null;
    const words = chosen.toString();
    if (!words.trim()) return null;
    const range = chosen.getRangeAt(0);
    let locator = null;
    try {
      locator = view.getCFI(index, range);
    } catch { /* a range Foliate cannot address has no locator */ }
    const frame = doc.defaultView?.frameElement?.getBoundingClientRect();
    const box = range.getBoundingClientRect();
    const area = stage.getBoundingClientRect();
    return { doc, text: words, locator: typeof locator === "string" && locatorPattern.test(locator) ? locator : null,
      low: Boolean(frame) && frame.top + (box.top + box.bottom) / 2 > area.top + area.height / 2 };
  };
  const attach = (doc, index) => {
    // A removed frame leaves its document without a window.
    for (const [old, controller] of chapters) {
      if (old.defaultView) continue;
      controller.abort();
      chapters.delete(old);
      if (selection?.doc === old) choose(null);
    }
    const controller = new AbortController();
    const { signal } = controller;
    chapters.set(doc, controller);
    doc.addEventListener("keydown", (event) => {
      if (event.key === "Escape") onEscape?.(event);
      else key(event);
    }, { signal });
    if (!onSelection) return;
    let timer;
    doc.addEventListener("selectionchange", () => {
      clearTimeout(timer);
      timer = setTimeout(() => choose(selected(doc, index)), selectionPause);
    }, { signal });
    signal.addEventListener("abort", () => clearTimeout(timer));
  };

  const relocated = (detail) => {
    place = detail;
    const fraction = Number.isFinite(detail.fraction) ? Math.min(1, Math.max(0, detail.fraction)) : 0;
    const label = detail.tocItem?.label ?? "";
    slider.value = String(Math.round(fraction * 1000));
    slider.setAttribute("aria-valuetext", percent(fraction) + (label ? ", " + label : ""));
    const minutes = !fixed && Number.isFinite(detail.time?.section) ? Math.max(1, Math.round(detail.time.section)) : null;
    caption.textContent = [label, percent(fraction), minutes && `about ${minutes} min left in chapter`].filter(Boolean).join(" · ");
    // Falls back from the exact place to the chapter, then to the bare spine step, which always validates.
    const index = detail.section?.current ?? 0;
    const locator = [detail.cfi, view.getCFI(index), `epubcfi(/6/${(index + 1) * 2})`].find((candidate) =>
      typeof candidate === "string" && locatorPattern.test(candidate));
    // A look at someone's passage is not reading progress.
    if (!looking) onPlace({ kind: "epub", fraction, locator, label });
  };
  view.addEventListener("relocate", ({ detail }) => relocated(detail));
  // Registered after Foliate's own renderer listener, so view.lastLocation is already this relocation.
  view.renderer.addEventListener("relocate", ({ detail: { reason } }) => {
    if (looking !== "settled" || settling.has(reason)) return;
    looking = null;
    relocated(view.lastLocation);
  });
  view.addEventListener("link", () => { looking = null; });
  // The sanitiser already removes external links; this stops Foliate opening one regardless.
  view.addEventListener("external-link", (event) => event.preventDefault());
  view.addEventListener("load", ({ detail: { doc, index } }) => attach(doc, index));

  apply();
  const start = async () => {
    await view.init({ lastLocation: typeof lastLocation === "string" && locatorPattern.test(lastLocation) ? lastLocation : undefined });
    // A saved CFI that no longer resolves leaves nothing on screen; fall back to the saved fraction, then the start.
    if (!view.renderer.getContents().length && lastFraction > 0) await view.goToFraction(lastFraction).catch(() => {});
    if (!view.renderer.getContents().length) await view.goTo(0);
  };
  // Some embedded browsers never load a blob: chapter into Foliate's frame, or leave it at about:blank.
  let timer;
  const started = await Promise.race([start().then(() => true, () => false), new Promise((resolve) => { timer = setTimeout(resolve, startTimeout, false); })]);
  clearTimeout(timer);
  if (!started || !view.renderer.getContents().some(({ doc }) => doc?.URL.startsWith("blob:"))) {
    await destroy().catch(() => {});
    stage.replaceChildren();
    throw new ReaderError("This browser did not display the book’s pages, so the reader stopped rather than show a blank screen. " +
      "Open this page in Safari, Chrome or Firefox, or download the book to read in another app.");
  }

  const change = (name) => (value) => {
    settings[name] = name === "size" ? Number(value) : value;
    saveSettings();
    apply();
  };
  const display = () => (fixed ? [
    node("p", { class: "quiet" }, "This book has a fixed page design, so text size and typeface stay as the publisher set them."),
    select("Fit", [["page", "Whole page"], ["width", "Page width"]], settings.fit, change("fit")),
  ] : [
    select("Text size", [70, 80, 90, 100, 110, 125, 140, 160, 180, 200].map((value) => [value, value + "%"]), settings.size, change("size")),
    select("Typeface", [["publisher", "As the publisher set it"], ["serif", "Serif"], ["sans", "Sans-serif"]], settings.family, change("family")),
    select("Line spacing", [["publisher", "As the publisher set it"], ["1.35", "Compact"], ["1.6", "Comfortable"], ["1.9", "Open"]], settings.leading, change("leading")),
    select("Alignment", [["publisher", "As the publisher set it"], ["justify", "Justified"], ["start", "Not justified"]], settings.align, change("align")),
    select("Layout", [["paginated", "Pages"], ["scrolled", "Continuous scrolling"]], settings.flow, change("flow")),
    select("On wide screens", [["two", "Two pages side by side"], ["one", "One page"]], settings.columns, change("columns")),
  ]);

  return {
    footer: [
      backButton,
      button("‹ Previous", moves.PageUp, { "aria-label": "Previous page" }),
      node("div", { class: "where" }, slider, ticks, caption),
      button("Next ›", moves.PageDown, { "aria-label": "Next page" }),
    ],
    contents: () => contents.map(({ item, depth }) => ({
      label: item.label, depth, current: place?.tocItem?.id === item.id, go: turn(() => view.goTo(item.href)),
    })),
    passages: {
      mark(locators, current = null) {
        const next = new Set(locators.filter((locator) => locatorPattern.test(locator)).slice(0, markLimit));
        const changed = new Set(focused === current ? [] : [focused, current]);
        focused = current;
        for (const locator of [...marks]) {
          if (next.has(locator)) continue;
          marks.delete(locator);
          view.deleteAnnotation({ value: locator }).catch(() => {});
        }
        for (const locator of next) {
          if (marks.has(locator) && !changed.has(locator)) continue;
          marks.add(locator);
          draw(locator);
        }
      },
      // Resolves "passage", "chapter" (words not found) or null.
      async show(locator) {
        let target;
        try {
          target = locatorPattern.test(locator) ? view.resolveCFI(locator) : null;
        } catch { /* not a locator from this copy */ }
        if (!target || !book.sections[target.index]) return null;
        looking = "jumping";
        try {
          if (await view.goTo(locator)) return "passage";
          // The chapter loaded but the words were not placed; settle on its first page.
          return await view.goTo(target.index) ? "chapter" : null;
        } finally {
          if (looking === "jumping") looking = "settled";
        }
      },
      chapter(locator) {
        try {
          return view.getProgressOf(view.resolveCFI(locator).index).tocItem?.label ?? "";
        } catch {
          return "";
        }
      },
      deselect: () => view.deselect(),
    },
    display,
    restyle: apply,
    key,
    destroy,
  };
}
