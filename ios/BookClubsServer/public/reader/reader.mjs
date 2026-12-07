// Reader page controller: session, hosted copy, private place, checkpoints, opt-in sharing and the way back.

import { ArchiveError, limits, ReaderError } from "./archive.mjs";
import { createConversations } from "./conversations.mjs";
import { announce, button, node, percent, perform, select } from "./dom.mjs";
import { linkedMoment } from "./passages.mjs";
import { createSaver } from "./saver.mjs";

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/u;
const stage = document.querySelector("#stage");
const panel = document.querySelector("#panel");
const foot = document.querySelector("#foot");
const banner = document.querySelector("#banner");
const tools = document.querySelector("#tools");
const heading = document.querySelector("#title");
const subtitle = document.querySelector("#subtitle");
const back = document.querySelector("#back");
const selectionBar = document.querySelector("#selection");
const selectionNote = document.querySelector("#selection-note");
// Same width as the beside rule in reader.css.
const beside = matchMedia("(min-width: 60rem)");

const params = new URLSearchParams(location.hash.slice(1));
const clubID = params.get("club") ?? "";
const readID = params.get("read") ?? "";
const readPath = `clubs/${clubID}/reads/${readID}`;
const appLink = (extra = {}) => "/#" + new URLSearchParams({ club: clubID, read: readID, ...extra });
const linked = linkedMoment(params);

const defaults = { theme: matchMedia("(prefers-color-scheme: dark)").matches ? "night" : "paper", size: 100, family: "publisher",
  leading: "publisher", align: "publisher", flow: "paginated", columns: "two", fit: "page", zoom: "fit", rate: 1, audioBar: "book" };
const settingsKey = "enve.book-club.reader";
const settings = { ...defaults };
try {
  const stored = JSON.parse(localStorage.getItem(settingsKey) ?? "{}");
  for (const key of Object.keys(defaults)) if (typeof stored[key] === typeof defaults[key]) settings[key] = stored[key];
} catch { /* display preferences are optional */ }
const saveSettings = () => {
  try { localStorage.setItem(settingsKey, JSON.stringify(settings)); } catch { /* private browsing */ }
};

let me;
let features = new Set();
let club;
let reading;
let copy;
let kind;
let view;
let place;
let sharing;
let openPanelName;
let dismissedCheckpoint;
let fatal = false;
let clockOffset = 0;
let lastObserved = 0;
let talk;
let picked = null;
let linkedDetail = null;

async function api(path, method = "GET", data, keepalive = false) {
  const response = await fetch("/v1/" + path, {
    method, keepalive,
    headers: { ...(method !== "GET" && me?.csrfToken ? { "X-CSRF-Token": me.csrfToken } : {}), ...(data !== undefined ? { "Content-Type": "application/json" } : {}) },
    ...(data !== undefined ? { body: JSON.stringify(data) } : {}),
  });
  // Observation times are stamped on the server's clock, so a device with a wrong clock orders its saves like any other.
  const serverTime = Date.parse(response.headers.get("Date") ?? "");
  if (Number.isFinite(serverTime)) clockOffset = serverTime - Date.now();
  const result = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(result.error ?? "This request could not be completed.");
    error.status = response.status;
    error.code = result.code;
    throw error;
  }
  return result;
}

const fileURL = (index) => `/v1/${readPath}/copy/${encodeURIComponent(copy.id)}/files/${index}`;
const kindOf = (file) => (file.contentType === "application/epub+zip" ? "epub" : file.contentType === "application/pdf" ? "pdf" :
  file.contentType.startsWith("audio/") ? "audio" : null);
const isMember = () => club.members.some(({ id }) => id === me.id);
const canTakePart = () => isMember() && !reading.read.closedAt;
const completed = () => new Set(reading.completions.filter(({ accountID }) => accountID === me.id).map(({ checkpointID }) => checkpointID));

function fileSize(bytes) {
  const [divisor, unit] = bytes >= 1_048_576 ? [1_048_576, "MB"] : bytes >= 1024 ? [1024, "KB"] : [1, "bytes"];
  return new Intl.NumberFormat(undefined, { maximumFractionDigits: divisor > 1 && bytes / divisor < 10 ? 1 : 0 }).format(bytes / divisor) + " " + unit;
}

function downloads() {
  if (!copy) return null;
  return node("ul", { class: "files" }, copy.files.map((file) => node("li", {},
    node("a", { href: fileURL(file.index), download: file.name }, `Download ${file.name} (${fileSize(file.bytes)})`))));
}

function explain(title, detail, { link = [appLink(), "Back to the club"] } = {}) {
  view = null;
  foot.hidden = true;
  stage.setAttribute("aria-busy", "false");
  stage.replaceChildren(node("div", { class: "notice" }, node("h2", {}, title), node("p", {}, detail),
    copy && node("p", { class: "quiet" }, "You can still download the club copy:"), downloads(),
    node("p", {}, node("a", { class: "link-button", href: link[0] }, link[1]))));
}

function showBanner(message, actions = [], error = false) {
  banner.classList.toggle("error", error);
  banner.replaceChildren(node("p", {}, message), ...actions);
  banner.hidden = false;
}

async function write(fields, keepalive) {
  const fraction = fields.fraction == null ? null : Math.round(fields.fraction * 1e6) / 1e6;
  if (features.has("reader-positions")) {
    await api(readPath + "/position", "PUT", { copyID: copy.id, fileIndex: fields.fileIndex, kind: fields.kind, fraction, observedAt: fields.observedAt,
      ...(fields.kind === "epub" ? { locator: fields.locator } : fields.kind === "pdf" ? { page: fields.page } : { audioSeconds: fields.audioSeconds }) }, keepalive);
  }
  if (fraction == null || !sharing?.epoch || !canTakePart()) return;
  try {
    await api(readPath + "/progress", "PUT", { epoch: sharing.epoch, fraction, observedAt: fields.observedAt, active: false }, keepalive);
  } catch (error) {
    // 409 means sharing itself ended; anything else is treated by the saver like a failed save.
    if (error.status !== 409) throw error;
    sharing = null;
    announce("The club is no longer receiving your progress: sharing was turned off or the reading was closed.", true);
    if (openPanelName === "club") renderPanel();
  }
}

// A refusal ends saving for this page load; the reader keeps working and says the place is not being kept.
const saver = createSaver({
  write,
  remove: () => api(readPath + "/position", "DELETE"),
  troubled: () => announce("Your place could not be saved just now. The reader will keep trying.", true),
  refused(error) {
    fatal = true;
    if (error.status === 401 || error.code === "csrf_required") {
      showBanner("You were signed out, so your place is no longer being saved.", [node("a", { class: "link-button", href: "/" }, "Sign in")], true);
    } else if (error.code === "copy_changed") {
      showBanner("The host replaced or removed this club copy. Reload to open the current one.", [button("Reload", () => location.reload())], true);
    } else {
      showBanner("This club copy is no longer available to you, so your place is not being saved.", [node("a", { class: "link-button", href: "/" }, "Back to your clubs")], true);
    }
  },
});

function onPlace(next, immediate = false) {
  // Strictly increasing within the page, so two places observed in the same millisecond still have an order.
  lastObserved = Math.max(Date.now() + clockOffset, lastObserved + 1);
  place = { fileIndex: next.fileIndex ?? place?.fileIndex ?? 0, ...next, observedAt: lastObserved };
  if (next.kind !== "epub" || next.locator) saver.queue(place, immediate);
  reached();
}

// Offers the next checkpoint once its position is passed; checking in stays the reader's choice.
function reached() {
  if (fatal || !place || !canTakePart()) return;
  const done = completed();
  const next = reading.checkpoints.find(({ id }) => !done.has(id));
  if (!next || next.trackPosition == null || place.fraction == null || place.fraction < next.trackPosition || dismissedCheckpoint === next.id) {
    if (!banner.classList.contains("error")) banner.hidden = true;
    return;
  }
  showBanner(`You have reached “${next.label}”.`, [
    button("Check in", () => checkIn(next), { class: "primary" }),
    discussLink(next.id, "Discuss " + next.label),
    button("Not now", () => { dismissedCheckpoint = next.id; banner.hidden = true; }),
  ]);
}

async function checkIn(step) {
  await api(`${readPath}/checkpoints/${step.id}/complete`, "PUT", {});
  reading = await api(readPath);
  sharing = reading.sharing;
  announce(`Checked in at ${step.label}.`);
  reached();
  if (openPanelName === "club") renderPanel();
  // A check-in can unlock conversations waiting for this checkpoint.
  talk?.refresh().catch(() => {});
}

// An audiobook keeps playing: its club links open another tab.
function clubLink(extra, text) {
  return node("a", { class: "link-button", href: appLink(extra), ...(kind === "audio" ? { target: "_blank", rel: "noopener" } : {}) }, text);
}

const discussLink = (thread, text) => clubLink({ section: "Discussion", thread }, text);

function contentsPanel() {
  const entries = view?.contents() ?? [];
  if (!entries.length) return [node("p", { class: "quiet" }, kind === "pdf" ? "This PDF has no outline." : "This book has no table of contents.")];
  return [node("ol", { class: "contents" }, entries.map((entry) => node("li", {},
    button(entry.label, async () => { closePanel(); await entry.go(); },
      { "aria-current": entry.current ? "true" : undefined, "data-depth": entry.depth }))))];
}

function displayPanel() {
  return [select("Colours", [["paper", "Paper"], ["sepia", "Sepia"], ["night", "Night"]], settings.theme, (value) => {
    settings.theme = value;
    saveSettings();
    document.documentElement.dataset.theme = value;
    view?.restyle();
  }), ...(view?.display() ?? [])];
}

function clubPanel() {
  const done = completed();
  const takingPart = canTakePart();
  const next = reading.checkpoints.find(({ id }) => !done.has(id));
  const share = node("input", { type: "checkbox", checked: Boolean(sharing?.epoch) });
  share.addEventListener("change", () => perform(share, async () => {
    try {
      sharing = share.checked ? await api(readPath + "/sharing", "PUT", { enabled: true, presence: false }) :
        (await api(readPath + "/sharing", "PUT", { enabled: false, presence: false }), null);
    } catch (error) {
      share.checked = Boolean(sharing?.epoch);
      throw error;
    }
    if (sharing?.epoch && place?.observedAt) saver.queue(place, true);
    announce(sharing?.epoch ? "The club can now see how far you are." : "Sharing stopped and your shared progress was cleared.");
  }));
  return [
    node("section", {}, node("h3", {}, "Your place"),
      node("p", { class: "quiet" }, features.has("reader-positions") ?
        "Where you stop is saved for you alone. The website and its API never show it to hosts, administrators or other members. Whoever operates this server can still read its database and backups." :
        "This instance does not save reading places, so the book opens from the start each time."),
      place && node("p", {}, [place.label, place.fraction != null && percent(place.fraction) + " through"].filter(Boolean).join(" · ")),
      features.has("reader-positions") && button("Forget my saved place", async () => {
        await saver.forget();
        announce("Your saved place was removed. It will be saved again as you continue.");
      })),
    takingPart && node("section", {}, node("h3", {}, "Sharing with the club"),
      node("label", { class: "check" }, share, node("span", {}, "Share how far I am with this club")),
      node("p", { class: "quiet" }, "Off by default. When on, members see only a percentage, never the page or passage. Turning it off clears what was shared." +
        (kind === "audio" ? " For audiobooks the percentage is listening time through the whole book, and is only sent once every part’s length is known." : ""))),
    node("section", {}, node("h3", {}, "Checkpoints"),
      reading.checkpoints.length ? node("ol", { class: "steps" }, reading.checkpoints.map((step) => node("li", { class: step.id === next?.id ? "next" : undefined },
        node("div", { class: "row" }, node("strong", {}, step.label), done.has(step.id) && node("span", { class: "badge" }, "Checked in"),
          step.id === next?.id && node("span", { class: "badge" }, "Next")),
        step.dueAt && node("span", { class: "quiet" }, "Due " + new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" }).format(step.dueAt)),
        node("div", { class: "row" },
          takingPart && !done.has(step.id) && button("Check in", () => checkIn(step), { "aria-label": "Check in at " + step.label }),
          discussLink(step.id, "Discuss"))))) : node("p", { class: "quiet" }, "This reading has no checkpoints."),
      node("div", { class: "row" }, discussLink("general", "General discussion"))),
    node("section", {}, node("h3", {}, "Files"), node("p", { class: "quiet" }, "Downloads are for your own reading as a member of this club."), downloads()),
  ];
}

// [title, contents, button name when it differs]
const panels = { contents: ["Contents", contentsPanel], display: ["Display", displayPanel], club: ["Club", clubPanel],
  discuss: ["Passage conversations", () => [talk.element], "Discuss"] };

function renderPanel() {
  const [title, build] = panels[openPanelName];
  const close = button("Close", closePanel);
  const name = node("h2", { id: "panel-title", tabindex: "-1" }, title);
  panel.replaceChildren(node("header", {}, name, close), ...build().filter(Boolean));
  for (const control of panel.querySelectorAll("[data-depth]")) control.style.setProperty("--depth", control.dataset.depth);
  panel.hidden = false;
  return name;
}

function openPanel(name) {
  if (openPanelName === name) return closePanel();
  if (openPanelName === "discuss") talk.closed();
  openPanelName = name;
  for (const control of tools.children) control.setAttribute("aria-expanded", String(control.dataset.panel === name));
  document.body.classList.toggle("beside", name === "discuss");
  renderPanel().focus();
  if (name === "discuss") talk.opened();
  return undefined;
}

function closePanel() {
  const opener = tools.querySelector(`[data-panel="${openPanelName}"]`);
  if (openPanelName === "discuss") talk.closed();
  openPanelName = undefined;
  panel.hidden = true;
  panel.replaceChildren();
  document.body.classList.remove("beside");
  for (const control of tools.children) control.setAttribute("aria-expanded", "false");
  opener?.focus();
}

function onSelection(next) {
  picked = next;
  const offered = Boolean(next && talk?.canStart());
  const note = !offered ? "" : next.locator ? "Passage selected. “Discuss selected passage” follows the page." :
    "This selection can’t be linked to a conversation. Select text inside one chapter.";
  selectionBar.hidden = !offered;
  selectionBar.classList.toggle("high", Boolean(next?.low));
  selectionBar.firstElementChild.hidden = !next?.locator;
  selectionBar.lastElementChild.hidden = Boolean(next?.locator);
  if (selectionNote.textContent !== note) selectionNote.textContent = note;
}

function leave() {
  if (openPanelName) closePanel();
  else if (picked) view?.passages?.deselect();
  else return false;
  return true;
}

async function download(file) {
  if (file.bytes > limits.archiveBytes) throw new ArchiveError("This book is larger than the 64 MB the browser reader opens. Download it to read in another app.");
  const progress = node("progress", { max: file.bytes, value: 0, "aria-label": "Download progress" });
  const count = node("p", { class: "quiet", "aria-live": "off" }, "");
  stage.replaceChildren(node("div", { class: "notice" }, node("h2", {}, "Fetching the club copy…"), progress, count));
  const response = await fetch(fileURL(file.index));
  if (!response.ok) {
    const error = new Error(response.status === 401 ? "Sign in again to open this book." : "This club copy is unavailable.");
    error.status = response.status;
    throw error;
  }
  const body = response.body.getReader();
  const chunks = [];
  let received = 0;
  for (;;) {
    const { value, done } = await body.read();
    if (done) break;
    received += value.length;
    // The manifest's size is a claim; the cap applies to what arrives.
    if (received > limits.archiveBytes) {
      await body.cancel();
      throw new ArchiveError("This book is larger than the 64 MB the browser reader opens. Download it to read in another app.");
    }
    chunks.push(value);
    progress.value = Math.min(file.bytes, received);
    count.textContent = `${fileSize(received)} of ${fileSize(file.bytes)}`;
  }
  return new Blob(chunks);
}

async function open(saved) {
  // `file` is a manifest index; boot() has checked that every file's index is its position.
  const wanted = params.get("file");
  const requested = wanted == null ? undefined : /^\d{1,3}$/u.test(wanted) ? copy.files[Number(wanted)] : null;
  if (wanted != null && !requested) {
    return explain("That part isn’t in this club copy", "The link names a file this copy does not have. The copy may have been replaced since the link was made.",
      { link: ["/reader/#" + new URLSearchParams({ club: clubID, read: readID }), "Open the book"] });
  }
  // A linked conversation opens the part its passage is in, unless the link names one.
  const anchored = linkedDetail?.passage?.current && linkedDetail.passage.copyID === copy.id ? copy.files[linkedDetail.passage.fileIndex] : undefined;
  const file = requested ?? anchored ?? (saved ? copy.files[saved.fileIndex] : undefined) ?? copy.files[0];
  kind = kindOf(file);
  const social = features.has("passage-moments");
  const resume = saved && saved.fileIndex === file.index && saved.kind === kind ? saved : null;
  place = { fileIndex: file.index, kind, fraction: resume?.fraction ?? (kind === "audio" ? null : 0), label: "" };
  const onMetadata = ({ author }) => {
    if (author && !reading.read.author) subtitle.textContent = [author, club.name].join(" · ");
  };
  const common = { stage, settings, saveSettings, onPlace, onMetadata };
  if (kind === "epub") {
    const { openEPUBView } = await import("./epub-view.mjs");
    view = await openEPUBView({ ...common, blob: await download(file), lastLocation: resume?.locator, lastFraction: resume?.fraction, onEscape: leave,
      ...(social ? { onSelection, onPassage: (locator) => talk?.openPassage(locator) } : {}) });
  } else if (kind === "pdf") {
    const { openPDFView } = await import("./pdf-view.mjs");
    view = await openPDFView({ ...common, bytes: await (await download(file)).arrayBuffer(), startPage: resume?.page });
  } else if (kind === "audio") {
    const { openAudioView } = await import("./audio.mjs");
    const files = copy.files.filter((entry) => kindOf(entry) === "audio").map((entry) => ({ ...entry, url: fileURL(entry.index) }));
    view = openAudioView({ ...common, files, timing: files.length === copy.files.length ? copy.timing : null, title: reading.read.title,
      start: resume ? { index: resume.fileIndex, seconds: resume.audioSeconds } : requested ? { index: requested.index, seconds: 0 } : null });
  } else {
    return explain("This file can’t be opened in the browser", "The browser reader opens EPUB and PDF books and plays MP3 and M4A/M4B audiobooks.");
  }
  stage.setAttribute("aria-busy", "false");
  if (view.footer) foot.replaceChildren(...view.footer);
  foot.hidden = !view.footer;
  if (social) {
    talk = createConversations({ api, readPath, me, copy, fileIndex: file.index, kind, book: view.passages ?? null,
      reading: () => reading, completed, canTakePart, member: isMember(), isOpen: () => openPanelName === "discuss",
      openPanel: () => { if (openPanelName !== "discuss") openPanel("discuss"); }, closePanel, beside: () => beside.matches,
      links: { discuss: discussLink, moments: (text) => clubLink({ section: "Moments" }, text),
        passage: (index, moment) => "/reader/#" + new URLSearchParams({ club: clubID, read: readID, file: index, moment }) } });
  }
  tools.replaceChildren(...[kind !== "audio" && "contents", "display", "club", talk && "discuss"].filter(Boolean).map((name) =>
    button(panels[name][2] ?? panels[name][0], () => openPanel(name), { "data-panel": name, "aria-expanded": "false" })));
  heading.focus();
  if (talk && linked) {
    // Drop the moment so a reload resumes at the reader's own place.
    params.delete("moment");
    history.replaceState(null, "", "#" + params);
    await talk.link(linkedDetail).catch(() => announce("The linked conversation could not be opened just now.", true));
  }
  return undefined;
}

async function boot() {
  document.documentElement.dataset.theme = settings.theme;
  if (!uuid.test(clubID) || !uuid.test(readID)) {
    return explain("This link doesn’t point to a book", "Open a club’s reading and choose “Read in browser” or “Listen in browser”.", { link: ["/", "Go to your clubs"] });
  }
  back.href = appLink();
  try {
    me = await api("me");
  } catch (error) {
    if (error.status !== 401) throw error;
    return explain("Sign in to read", "Your book club session has ended. Sign in, then open the book again from the club.", { link: ["/", "Sign in"] });
  }
  let saved = null;
  try {
    const [discovery, clubDetail, readDetail] = await Promise.all([api("discovery"), api("clubs/" + clubID), api(readPath)]);
    features = new Set(discovery.features);
    club = clubDetail;
    reading = readDetail;
    sharing = reading.sharing;
    copy = reading.hostedCopy ?? null;
    if (copy && features.has("reader-positions")) ({ position: saved } = await api(readPath + "/position"));
    // No `reveal`: a hidden spoiler comes back without its words or place.
    if (copy && linked && features.has("passage-moments")) {
      linkedDetail = await api(`${readPath}/moments/${linked}`).catch((error) => {
        if (error.status === 404) return null;
        throw error;
      });
    }
  } catch (error) {
    if (error.status === 404) return explain("This reading is unavailable", "It may have been removed, or you may no longer be a member of the club.", { link: ["/", "Go to your clubs"] });
    throw error;
  }
  back.textContent = "← " + club.name;
  heading.textContent = reading.read.title;
  subtitle.textContent = [reading.read.author, club.name].filter(Boolean).join(" · ");
  document.title = reading.read.title + " · Reader";
  if (!copy?.files?.length) {
    return explain("No club copy to open", "The host has not shared a copy of this book, or has removed it. Members bring their own copies.");
  }
  if (copy.files.some((file, position) => file.index !== position)) {
    copy = null;
    return explain("This club copy can’t be opened in the browser", "Its file list is not in a form this reader understands. Ask the host to share the copy again.");
  }
  try {
    return await open(saved);
  } catch (error) {
    await view?.destroy?.();
    if (error.status === 401) return explain("Sign in to read", "Your book club session has ended. Sign in, then open the book again from the club.", { link: ["/", "Sign in"] });
    return explain("This book can’t be opened in the browser", error instanceof ReaderError || error.status ? error.message :
      "Something went wrong while opening the book. Download it to read in another app.");
  }
}

document.addEventListener("keydown", (event) => {
  if (event.key === "Escape") {
    if (leave()) event.preventDefault();
  } else if (view && (!openPanelName || (openPanelName === "discuss" && beside.matches && !panel.contains(event.target)))) {
    // Beside the page, keys pressed outside the conversations panel still turn pages.
    // Fields keep their own keys; Space or Enter on a button or link activates it instead of turning the page.
    const tag = event.target.tagName;
    if (["INPUT", "SELECT", "TEXTAREA"].includes(tag)) return;
    if ((tag === "BUTTON" || tag === "A") && (event.key === " " || event.key === "Enter")) return;
    view.key(event);
  }
});
// Keep the book's selection while the control is pressed.
selectionBar.addEventListener("mousedown", (event) => event.preventDefault());
selectionBar.firstElementChild.addEventListener("click", () => { if (picked) talk?.compose(picked); });
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "hidden") saver.flush(true);
  talk?.visibility();
});
window.addEventListener("pagehide", () => saver.flush(true));
window.addEventListener("hashchange", () => location.reload());

boot().catch(() => explain("The reader could not start", "Check your connection and reload the page.", { link: ["/", "Go to your clubs"] }));
