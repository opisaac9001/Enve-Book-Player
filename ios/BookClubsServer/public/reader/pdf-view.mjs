// PDF surface on PDF.js: canvas plus text layer only. No annotation layer, so no links, forms or document actions.

import { ReaderError } from "./archive.mjs";
import { button, field, node, percent, select } from "./dom.mjs";

const asset = (path) => new URL("../vendor/pdfjs/" + path, import.meta.url).href;
const maxCanvasPixels = 16_777_216;

export async function openPDFView({ bytes, stage, settings, saveSettings, startPage, onPlace, onMetadata }) {
  const pdfjs = await import("../vendor/pdfjs/pdf.mjs");
  pdfjs.GlobalWorkerOptions.workerSrc = asset("pdf.worker.mjs");
  if (!document.querySelector("link[data-pdf-text-layer]")) {
    document.head.append(node("link", { rel: "stylesheet", href: asset("text_layer_builder.css"), "data-pdf-text-layer": true }));
  }
  const task = pdfjs.getDocument({
    data: bytes, isEvalSupported: false, enableXfa: false, disableAutoFetch: true, disableStream: true,
    cMapUrl: asset("cmaps/"), cMapPacked: true, standardFontDataUrl: asset("standard_fonts/"), verbosity: 0,
  });
  let pdf;
  try {
    pdf = await task.promise;
  } catch (error) {
    await task.destroy().catch(() => {});
    throw new ReaderError(error?.name === "PasswordException" ? "This PDF is password-protected and cannot be opened in the browser." :
      "The browser reader could not open this PDF. Download it to read in another app.");
  }
  const metadata = await pdf.getMetadata().catch(() => null);
  onMetadata({ author: typeof metadata?.info?.Author === "string" ? metadata.info.Author.trim() : "" });

  const total = pdf.numPages;
  const scroller = node("div", { class: "pdf", tabindex: "0", "aria-label": "PDF page" });
  const canvas = node("canvas", { role: "img" });
  const textLayer = node("div", { class: "textLayer" });
  const sheet = node("div", { class: "pdf-page" }, canvas, textLayer);
  scroller.append(sheet);
  stage.replaceChildren(scroller);

  const pageInput = node("input", { type: "number", min: 1, max: total, step: 1, value: 1, inputmode: "numeric" });
  const caption = node("span", {}, "");
  let number = Math.min(total, Math.max(1, Number.isInteger(startPage) ? startPage : 1));
  let rendering = null;
  let queued = false;
  let destroyed = false;

  // One render at a time; a page turn during a render is picked up when it finishes.
  async function render() {
    if (rendering) {
      queued = true;
      return rendering;
    }
    rendering = (async () => {
      do {
        queued = false;
        const current = number;
        const page = await pdf.getPage(current);
        if (destroyed) return;
        const base = page.getViewport({ scale: 1 });
        const available = Math.max(200, scroller.clientWidth - 26);
        const scale = (settings.zoom === "fit" ? available / base.width : Number(settings.zoom) / 100 * 96 / 72);
        const viewport = page.getViewport({ scale });
        const density = Math.min(globalThis.devicePixelRatio || 1, Math.sqrt(maxCanvasPixels / (viewport.width * viewport.height)));
        canvas.width = Math.floor(viewport.width * density);
        canvas.height = Math.floor(viewport.height * density);
        sheet.style.width = Math.floor(viewport.width) + "px";
        sheet.style.height = Math.floor(viewport.height) + "px";
        sheet.style.setProperty("--scale-factor", String(scale));
        canvas.setAttribute("aria-label", `Page ${current} of ${total}`);
        await page.render({ canvasContext: canvas.getContext("2d"), viewport, transform: density === 1 ? null : [density, 0, 0, density, 0, 0] }).promise;
        textLayer.replaceChildren();
        await new pdfjs.TextLayer({ textContentSource: page.streamTextContent(), container: textLayer, viewport }).render();
        page.cleanup();
      } while (queued && !destroyed);
    })().finally(() => { rendering = null; });
    return rendering;
  }

  async function show(next, report = true) {
    number = Math.min(total, Math.max(1, Math.round(next) || 1));
    pageInput.value = String(number);
    caption.textContent = `Page ${number} of ${total} · ${percent(number / total)}`;
    scroller.scrollTop = 0;
    await render();
    if (report) onPlace({ kind: "pdf", fraction: number / total, page: number, label: "Page " + number });
  }

  pageInput.addEventListener("change", () => show(Number(pageInput.value)).catch(() => {}));
  const resize = new ResizeObserver(() => { if (settings.zoom === "fit") render().catch(() => {}); });
  resize.observe(scroller);

  const outline = [];
  const collect = async (items, depth) => {
    for (const item of items ?? []) {
      if (outline.length >= 500) return;
      try {
        const destination = typeof item.dest === "string" ? await pdf.getDestination(item.dest) : item.dest;
        if (Array.isArray(destination) && typeof item.title === "string" && item.title.trim()) {
          outline.push({ label: item.title.trim().slice(0, 200), depth: Math.min(depth, 6), page: await pdf.getPageIndex(destination[0]) + 1 });
        }
      } catch { /* an unresolvable destination is not navigable */ }
      if (depth < 6) await collect(item.items, depth + 1);
    }
  };
  await collect(await pdf.getOutline().catch(() => null), 0);

  await show(number, false);
  onPlace({ kind: "pdf", fraction: number / total, page: number, label: "Page " + number });

  const key = (event) => {
    if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) return false;
    if (event.key === "ArrowLeft" || event.key === "PageUp") show(number - 1).catch(() => {});
    else if (event.key === "ArrowRight" || event.key === "PageDown") show(number + 1).catch(() => {});
    else return false;
    event.preventDefault();
    return true;
  };

  return {
    footer: [
      button("‹ Previous", () => show(number - 1), { "aria-label": "Previous page" }),
      field("Page", pageInput),
      node("div", { class: "where" }, caption),
      button("Next ›", () => show(number + 1), { "aria-label": "Next page" }),
    ],
    contents: () => outline.map(({ label, depth, page }, index) => ({
      label, depth, go: () => show(page),
      current: page <= number && (outline[index + 1]?.page ?? Infinity) > number,
    })),
    display: () => [
      select("Zoom", [["fit", "Fit the width"], ["75", "75%"], ["100", "100%"], ["125", "125%"], ["150", "150%"], ["200", "200%"]], settings.zoom, (value) => {
        settings.zoom = value;
        saveSettings();
        return render();
      }),
      node("p", { class: "quiet" }, "Links, form fields and scripts inside PDFs are not active in the browser reader."),
    ],
    restyle() {},
    key,
    async destroy() {
      destroyed = true;
      resize.disconnect();
      pdfjs.TextLayer.cleanup();
      await task.destroy().catch(() => {});
    },
  };
}
