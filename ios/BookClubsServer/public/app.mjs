import { createJournal } from "/journal.mjs";
import { createOnboarding } from "/onboarding.mjs";
import { browserZone, createPlanning, fromZonedInput, zonedDateTime } from "/planning.mjs";
import { createSetup } from "/setup.mjs";
import { createTogether } from "/together.mjs";

const app = document.querySelector("#app");
const accountBar = document.querySelector("#account");
const status = document.querySelector("#status");
const sourceLink = document.querySelector("#source");
const skipLink = document.querySelector("#skip");
const announcer = document.querySelector("#announcer");
let discovery;
let me = null;
let screen = "signin";
let recoveryKey;
let clubs = [];
let clubID;
let observed;
let readID;
let section = "Reading";
let thread = "general";
let revealThread = false;
let discussionPath;
let feedDiscussion;
let revealedPosts = new Set();
let revealNotes = false;
let noteToEdit;
let notePage;
let feedPage;
let reply;
let editingPost;
let reportingPost;
let sourceID;
let catalogQuery = "";
let catalogFormat = "";
let catalogCursor;
let startDraft;
let lastInvitation;
let toastTimer;
let version = 0;
let fieldCount = 0;
let myProfile = null;
let unread = 0;
let unreadTimer;
let feedFilter = "all";
let feedCursor;
let composerBook;
let composerAudience = "followers";
let composerKind = "update";
let expandedPost;
let focusPost;
let revealedSocial = new Set();
let commentReply;
let commentCursor;
let editingSocial;
let reportingSocial;
let peopleQuery = "";
let profileID;
let profileTab = "posts";
let profilePage;
let profileShelfStatus = "";
let bookQuery = "";
let bookPage;
let bookID;
let bookPostsPage;
let bookEdit = false;
let linkingEdition = false;
let notificationsPage;
let notificationsUnreadOnly = false;
let notificationsView = "inbox";
let digestDays = 7;
let settingsTab = "profile";
let momentsPage;
let momentsKind = "";
let momentsUpTo;
let momentsReveal = false;
let momentReply;
let editingMoment;
let reportingMoment;
let revealedMoments = new Set();
let momentReplyPages = new Map();
let eventID;
let showPastEvents = false;
let editingEvent = false;
let presence = null;
let screenTimers = [];
let scrapbookReadID;
let editingHome = false;
let readBookLink = false;
let editionOpen = false;
let welcomeClub;
let adminTab;
let pendingFocus;
let carriedFocus;
let keyboardUser = false;
let roomSeen;
let announced;

const has = (feature) => discovery.features.includes(feature);
const palettes = ["ember", "moss", "ocean", "plum", "slate", "honey", "rose", "ink"];
const bannerPalettes = ["ember", "moss", "ocean", "plum", "slate", "sand", "rose", "midnight"];
const paletteNames = { ember: "Ember", moss: "Moss", ocean: "Ocean", plum: "Plum", slate: "Slate", honey: "Honey", rose: "Rose", ink: "Ink", sand: "Sand", midnight: "Midnight" };
const glyphs = { book: "📖", feather: "🪶", lantern: "🏮", moon: "🌙", star: "⭐", leaf: "🍃", compass: "🧭", teacup: "🍵", owl: "🦉", fox: "🦊", wave: "🌊", bookmark: "🔖", candle: "🕯️" };
const avatarIcons = ["initials", "book", "feather", "lantern", "moon", "star", "leaf", "compass", "teacup", "owl", "fox", "wave"];
const bannerIcons = ["book", "bookmark", "candle", "compass", "feather", "lantern", "leaf", "moon", "star", "teacup"];
const iconNames = { initials: "Initials", book: "Book", feather: "Feather", lantern: "Lantern", moon: "Moon", star: "Star", leaf: "Leaf", compass: "Compass", teacup: "Teacup", owl: "Owl", fox: "Fox", wave: "Wave", bookmark: "Bookmark", candle: "Candle" };
const reactionEmoji = ["❤️", "😂", "😮", "👏", "📚"];
const kindNames = { update: "Update", question: "Question", review: "Review", recommendation: "Recommendation", comment: "Comment" };
const shelfNames = { want: "Want to read", current: "Reading now", finished: "Finished", stopped: "Stopped" };
const momentKindNames = { thought: "Thought", quote: "Quote", reaction: "Reaction", prediction: "Prediction", reply: "Reply" };

function initials(name) {
  return name.trim().split(/\s+/u).slice(0, 2).map((word) => [...word][0] ?? "").join("");
}

function avatar(person, size) {
  const { icon = "initials", palette = "ember" } = person.avatar ?? {};
  return node("span", { class: ["avatar", "tone-" + (paletteNames[palette] ? palette : "ember"), size].filter(Boolean).join(" "), "aria-hidden": "true" },
    glyphs[icon] ? node("span", { class: "glyph" }, glyphs[icon]) : initials(person.name));
}

function memberAvatar(id, name) {
  const tone = palettes[[...id].reduce((total, character) => total + character.charCodeAt(0), 0) % palettes.length];
  return node("span", { class: "avatar small tone-" + tone, "aria-hidden": "true" }, initials(name));
}

function personRow(person, ...trailing) {
  return node("div", { class: "person" }, avatar(person), node("div", {}, node("strong", {}, person.name),
    person.username && quiet("@" + person.username)), trailing);
}

function cover(book, options = {}) {
  const sum = [...book.title].reduce((total, character) => total + character.codePointAt(0), 0);
  const tone = "tone-" + palettes[sum % palettes.length];
  const content = [node("span", { class: "cover-title" }, book.title), book.author && node("span", { class: "cover-author" }, book.author)];
  const classes = ["cover", tone, options.large && "large"].filter(Boolean).join(" ");
  if (!options.open) return node("span", { class: classes, "aria-hidden": "true" }, content);
  return button(content, options.open, { class: classes, "aria-label": "Open " + book.title });
}

function bookRow(book, ...trailing) {
  return node("div", { class: "book" }, cover(book, { open: () => openBook(book.pageID ?? book.id) }),
    node("div", {}, node("strong", {}, book.title), quiet([book.author, book.isbn && "ISBN " + book.isbn].filter(Boolean).join(" · ")), trailing));
}

const audienceNames = { private: "Only me", followers: "Followers", club: "Club", instance: "Everyone here" };
function audienceBadge(audience, clubName) {
  return node("span", { class: "audience" + (audience === "private" ? " private" : "") },
    audience === "club" ? clubName ?? "Club" : audienceNames[audience] ?? audience);
}

function when(value) {
  const diff = Date.now() - value;
  const relative = new Intl.RelativeTimeFormat(undefined, { numeric: "auto" });
  if (diff < 60_000) return "just now";
  if (diff < 3_600_000) return relative.format(-Math.round(diff / 60_000), "minute");
  if (diff < 86_400_000) return relative.format(-Math.round(diff / 3_600_000), "hour");
  if (diff < 7 * 86_400_000) return relative.format(-Math.round(diff / 86_400_000), "day");
  return day(value);
}

function dateTime(value) {
  return new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" }).format(value);
}

function localInputValue(value) {
  const date = new Date(value);
  const pad = (number) => String(number).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function dateInputValue(value) {
  return value == null ? "" : localInputValue(value).slice(0, 10);
}

function duration(minutes) {
  const hours = Math.floor(minutes / 60);
  const rest = minutes % 60;
  return [hours && hours + (hours === 1 ? " hour" : " hours"), rest && rest + " min"].filter(Boolean).join(" ");
}

function emptyState(glyph, headline, detail) {
  return node("div", { class: "empty" }, node("span", { class: "glyph", "aria-hidden": "true" }, glyph), node("strong", {}, headline), detail && node("p", {}, detail));
}

function stars(rating) {
  return node("span", { class: "rating", "aria-label": rating + " out of 5" }, "★".repeat(rating) + "☆".repeat(5 - rating));
}

function count(number, singular, plural = singular + "s") {
  return number + " " + (number === 1 ? singular : plural);
}

function track(timer) {
  screenTimers.push(timer);
  return timer;
}

function clearScreenTimers() {
  for (const timer of screenTimers) clearInterval(timer);
  screenTimers = [];
}

async function stopPresence(leave = true) {
  const current = presence;
  presence = null;
  if (!current) return;
  clearInterval(current.timer);
  if (leave && me) {
    try { await api(current.path, "DELETE"); } catch { /* the server expires presence on its own */ }
  }
}

// Presence also holds while the member follows the room's own link into the discussion or moments.
function presenceCovers() {
  if (clubID !== presence.clubID) return false;
  if (section === "Sessions") return eventID === presence.eventID;
  return presence.away && ["Discussion", "Moments"].includes(section);
}

function node(tag, attributes = {}, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(attributes)) {
    if (value !== false && value != null) element.setAttribute(name, value === true && !name.startsWith("aria-") ? "" : String(value));
  }
  for (const child of children.flat(Infinity)) {
    if (child != null && child !== false) element.append(child);
  }
  return element;
}

const fieldTags = ["INPUT", "TEXTAREA", "SELECT"];
const focusLabel = (element) => element.getAttribute("aria-label") ?? (fieldTags.includes(element.tagName) ? element.labels?.[0]?.textContent ?? "" : element.textContent);
const focusPeers = (root, memo) => [...root.querySelectorAll(memo.tag)].filter((element) => element.getAttribute("name") === memo.name &&
  focusLabel(element) === memo.label && (memo.choice == null || element.value === memo.choice));

// Every render rebuilds the DOM, so focus is carried across by describing the control.
function describeFocus(element, root) {
  if (!element || element === root || !root.contains(element)) return null;
  const memo = { root, tag: element.tagName, name: element.getAttribute("name"), label: focusLabel(element), key: element.dataset.focus,
    choice: ["radio", "checkbox"].includes(element.type) ? element.value : null };
  memo.ordinal = focusPeers(root, memo).indexOf(element);
  if (["INPUT", "TEXTAREA"].includes(memo.tag)) {
    try { memo.selection = [element.selectionStart, element.selectionEnd, element.value]; } catch { /* some input types have no caret */ }
  }
  return memo;
}

function restoreFocus(memo, keys = []) {
  const focusable = (element) => element && !element.disabled;
  const { root } = memo;
  const keyed = [...keys, memo.key].filter(Boolean).map((key) => [...root.querySelectorAll("[data-focus]")].find((element) => element.dataset.focus === key)).find(focusable);
  const peers = keyed || !memo.tag ? [] : focusPeers(root, memo).filter(focusable);
  const target = keyed ?? peers[Math.min(memo.ordinal, peers.length - 1)];
  if (!target) return false;
  target.focus({ preventScroll: !keyboardUser });
  if (memo.selection && target === peers[memo.ordinal] && target.value === memo.selection[2] && memo.selection[0] != null) {
    try { target.setSelectionRange(memo.selection[0], memo.selection[1]); } catch { /* not a text field */ }
  }
  return true;
}

// The first key that exists and is enabled takes focus after the next render.
function refocus(...keys) {
  pendingFocus = { ...pendingFocus, keys };
}

function focusContent(options) {
  const target = app.querySelector(".work h1, .work h2, .auth h1, .auth h2") ?? app;
  if (!target.hasAttribute("tabindex")) target.setAttribute("tabindex", "-1");
  target.focus(options);
}

const signatures = new WeakMap();

// An unchanged region is left alone, so polling never moves focus or a screen reader's place.
function repaint(region, signature, build) {
  if (signatures.get(region) === signature) return;
  const source = pendingFocus?.source && region.contains(pendingFocus.source) ? pendingFocus.source : document.activeElement;
  const memo = describeFocus(source, region);
  signatures.set(region, signature);
  region.replaceChildren(...[build()].flat(Infinity).filter((child) => child != null && child !== false));
  if (memo) restoreFocus(memo, pendingFocus?.keys);
}

const title = (text) => node("h2", {}, text);
const quiet = (text) => node("p", { class: "quiet" }, text);
const panel = (...children) => node("section", { class: "panel" }, ...children);
const line = (...children) => node("div", { class: "line" }, ...children);
const list = (items) => node("ul", { class: "rows" }, items.map((item) => node("li", {}, item)));
const badge = (text) => node("span", { class: "badge" }, text);
const label = (text, control) => {
  const id = "field-label-" + ++fieldCount;
  if (!control.hasAttribute("aria-label")) control.setAttribute("aria-labelledby", id);
  return node("label", {}, node("span", { id }, text), control);
};
const input = (text, name, options = {}) => label(text, node("input", { name, ...options }));
const area = (text, name, value = "", options = {}) => label(text, node("textarea", { name, ...options }, value));
const choices = (text, name, options, selected, attributes = {}) => label(text, node("select", { name, ...attributes },
  options.map(([value, labelText]) => node("option", { value, selected: String(value) === String(selected) }, labelText))));
const passwordField = (text, name, autocomplete) => input(text, name, { type: "password", autocomplete, required: true,
  ...(autocomplete === "new-password" ? { minlength: 15, maxlength: 512 } : {}) });
const usernameField = (text, value = "") => input(text, "username", { value, autocomplete: "username", autocapitalize: "none", spellcheck: "false",
  required: true, minlength: 3, maxlength: 32, pattern: "[A-Za-z0-9][A-Za-z0-9._-]{2,31}" });

function toast(message, error = false) {
  clearTimeout(toastTimer);
  status.hidden = false;
  status.textContent = message;
  status.classList.toggle("error", error);
  if (!error) toastTimer = setTimeout(() => { status.hidden = true; }, 4200);
}

async function perform(control, action) {
  // A disabled control gives up focus, so it is noted first.
  const request = control && document.activeElement === control ? { source: control } : undefined;
  if (request) pendingFocus = request;
  if (control) control.disabled = true;
  status.hidden = true;
  try {
    await action();
  } catch (error) {
    if (error.status === 401 && me) {
      signedOut();
      await render();
    }
    toast(error.message, true);
  } finally {
    if (control) control.disabled = false;
    if (request && pendingFocus?.source === control) {
      pendingFocus = undefined;
      if (control.isConnected && document.activeElement === document.body) control.focus({ preventScroll: true });
    }
  }
}

function button(text, action, attributes = {}) {
  const control = node("button", { type: "button", ...attributes }, text);
  control.addEventListener("click", () => perform(control, action));
  return control;
}

function form(text, action, ...contents) {
  const submit = node("button", { type: "submit", class: "primary" }, text);
  const element = node("form", {}, contents, submit);
  let pending = false;
  element.addEventListener("submit", (event) => {
    event.preventDefault();
    event.stopPropagation();
    if (pending) return;
    pending = true;
    const data = new FormData(element);
    perform(submit, () => action(data)).finally(() => { pending = false; });
  });
  return element;
}

const drafts = new Map();

// Every render rebuilds the DOM, so forms that hold typed text keep a draft keyed by what they edit.
function draftForm(key, text, action, ...contents) {
  const element = form(text, async (data) => {
    // The action usually re-renders before returning, so the draft is dropped first and only restored if the submit fails.
    const saved = drafts.get(key);
    drafts.delete(key);
    try {
      await action(data);
    } catch (error) {
      if (saved) drafts.set(key, saved);
      throw error;
    }
  }, ...contents);
  const saved = drafts.get(key);
  for (const field of element.elements) {
    if (!field.name || !saved || !(field.name in saved)) continue;
    if (field.type === "checkbox") field.checked = saved[field.name];
    else if (field.type !== "radio") field.value = saved[field.name];
  }
  const remember = () => {
    const values = {};
    for (const field of element.elements) {
      if (!field.name || field.type === "radio") continue;
      values[field.name] = field.type === "checkbox" ? field.checked : field.value;
    }
    drafts.set(key, values);
  };
  element.addEventListener("input", remember);
  element.addEventListener("change", remember);
  return element;
}

const isDirty = (key) => {
  const saved = drafts.get(key);
  return Boolean(saved && Object.values(saved).some((value) => value === true || (typeof value === "string" && value.trim() !== "")));
};

async function api(path, method = "GET", data) {
  const response = await fetch("/v1/" + path, {
    method,
    headers: { ...(method !== "GET" && me?.csrfToken ? { "X-CSRF-Token": me.csrfToken } : {}),
      ...(data !== undefined ? { "Content-Type": "application/json" } : {}) },
    ...(data !== undefined ? { body: JSON.stringify(data) } : {}),
  });
  const result = await response.json();
  if (!response.ok) {
    const error = new Error(result.error ?? "This request could not be completed.");
    error.status = response.status;
    error.code = result.code;
    throw error;
  }
  return result;
}

function signedOut() {
  stopPresence(false);
  clearScreenTimers();
  clearInterval(unreadTimer);
  me = null;
  myProfile = null;
  unread = 0;
  clubs = [];
  clubID = undefined;
  observed = undefined;
  readID = undefined;
  section = "Reading";
  resetRead();
  resetSocial();
  composerBook = undefined;
  composerKind = "update";
  composerAudience = "followers";
  revealedSocial = new Set();
  drafts.clear();
  feedFilter = "all";
  feedCursor = undefined;
  feedPage = undefined;
  peopleQuery = "";
  profileTab = "posts";
  profilePage = undefined;
  profileShelfStatus = "";
  bookQuery = "";
  bookPage = undefined;
  bookPostsPage = undefined;
  bookEdit = false;
  linkingEdition = false;
  notificationsPage = undefined;
  notificationsUnreadOnly = false;
  notificationsView = "inbox";
  digestDays = 7;
  settingsTab = "profile";
  showPastEvents = false;
  editingEvent = false;
  editingHome = false;
  startDraft = undefined;
  sourceID = undefined;
  catalogQuery = "";
  catalogFormat = "";
  catalogCursor = undefined;
  profileID = undefined;
  bookID = undefined;
  scrapbookReadID = undefined;
  eventID = undefined;
  recoveryKey = undefined;
  lastInvitation = undefined;
  welcomeClub = undefined;
  adminTab = undefined;
  planning.reset();
  journal.reset();
  together.reset();
  setup.resetFirstClub();
  roomSeen = undefined;
  screen = "signin";
}

function resetSocial() {
  expandedPost = undefined;
  focusPost = undefined;
  commentReply = undefined;
  commentCursor = undefined;
  editingSocial = undefined;
  reportingSocial = undefined;
}

async function refreshUnread() {
  if (!me || !has("notifications") || document.visibilityState === "hidden") return;
  try {
    ({ unreadCount: unread } = await api("notifications/unread"));
  } catch (error) {
    if (error.status === 401) { signedOut(); await render(); }
    return;
  }
  const dot = accountBar.querySelector("[data-unread]");
  if (dot) paintUnread(dot);
}

function paintUnread(dot) {
  dot.replaceChildren(...(unread ? [node("span", { class: "dot", "aria-hidden": "true" }, unread > 99 ? "99+" : String(unread))] : []));
  dot.closest("button")?.setAttribute("aria-label", unread ? "Notifications, " + count(unread, "unread") : "Notifications");
}

async function loadProfile() {
  myProfile = has("social-profiles") ? await api("me/profile") : null;
}

async function signedIn() {
  me = await api("me");
  await loadProfile();
  if (has("notifications")) {
    await refreshUnread();
    clearInterval(unreadTimer);
    unreadTimer = setInterval(refreshUnread, 60_000);
  }
  if (welcomeClub) {
    clubID = welcomeClub;
    section = defaultClubSection();
  } else if (has("social-feed")) section = "Home";
  await reloadClubs();
  if (applyLocation()) await render();
}

const hashParam = (name) => new URLSearchParams(location.hash.slice(1)).get(name) ?? "";

function accountScreen() {
  const invited = onboarding.invitation();
  const header = onboarding.landingHeader(false);
  if (!discovery.features.includes("password-accounts") || !discovery.features.includes("browser-sessions")) {
    return node("div", { class: "auth stack" }, header,
      panel(title("Sign in with an app"), quiet("This instance does not offer browser sign-in. Use a compatible app with the instance address.")));
  }
  const canSignUp = discovery.registration !== "closed";
  const needsInvitation = discovery.registration === "invite";
  let body;
  if (screen === "signup" && canSignUp) {
    const joinsClub = Boolean(invited.club) && has("welcome-invitations");
    // Only an invitation-free sign-up may drop the club: an invite-only sign-up can be tied to it, which the server alone knows.
    const clubOptional = joinsClub && !needsInvitation;
    const signup = form(joinsClub ? "Create profile and join" : "Create profile", async (data) => {
      const clubCode = joinsClub ? onboarding.clubCodeFrom(data.get("club")) : null;
      let result;
      try {
        result = await api("browser/accounts", "POST", {
          name: data.get("name"), username: data.get("username"), password: data.get("password"),
          ...(needsInvitation ? { invitation: data.get("invitation") } : {}),
          ...(clubCode ? { clubCode } : {}),
        });
      } catch (error) {
        if (error.code === "club_invitation_invalid") {
          error.message += clubOptional ? " Paste a current club code below, or clear it to create your profile without joining." : " Paste a current club code below.";
        }
        throw error;
      }
      recoveryKey = result.recoveryKey;
      welcomeClub = result.joinedClubID;
      // A server that did not join the club here still gets the club code, on the join step after sign-in.
      const pending = joinsClub ? clubCode : invited.club;
      history.replaceState(null, "", welcomeClub || !pending ? "/" : "/#" + new URLSearchParams({ join: pending }));
      await signedIn();
    }, needsInvitation && input("Sign-up invitation code", "invitation", { required: true, value: invited.signup, autocomplete: "off", autocapitalize: "characters" }),
    joinsClub && input(clubOptional ? "Club invite code (clear it to skip joining)" : "Club invite code", "club",
      { required: !clubOptional, value: invited.club, autocomplete: "off", autocapitalize: "characters", maxlength: 300 }),
    input("Your display name", "name", { autocomplete: "nickname", maxlength: 36, required: true }),
    usernameField("Username"),
    passwordField("Password", "password", "new-password"));
    if (clubOptional) {
      const submit = signup.querySelector("button[type=\"submit\"]");
      signup.querySelector("input[name=\"club\"]").addEventListener("input", (event) => { submit.textContent = event.target.value.trim() ? "Create profile and join" : "Create profile"; });
    }
    body = panel(title("Create your profile"),
      onboarding.signupGuidance(discovery.registration, joinsClub),
      signup,
      quiet("Use at least 15 characters. A memorable phrase works well."),
      button("I already have a profile", () => { screen = "signin"; return render(); }));
  } else if (screen === "recover") {
    body = panel(title("Restore with a recovery key"),
      quiet("Restoring signs out every other device and issues a new recovery key. You can then set a new password."),
      form("Restore profile", async (data) => {
        const result = await api("browser/sessions", "POST", { recoveryKey: data.get("key") });
        recoveryKey = result.recoveryKey;
        await signedIn();
      }, input("Recovery key", "key", { type: "password", required: true, autocomplete: "off" })),
      button("Back to sign in", () => { screen = "signin"; return render(); }));
  } else {
    body = panel(title("Sign in"),
      form("Sign in", async (data) => {
        await api("browser/sessions", "POST", { username: data.get("username"), password: data.get("password") });
        await signedIn();
      }, usernameField("Username"), passwordField("Password", "password", "current-password")),
      line(canSignUp && button("Create a profile", () => { screen = "signup"; return render(); }),
        button("Use a recovery key", () => { screen = "recover"; return render(); })),
      invited.club && quiet(canSignUp ? "Sign in to join the club with your profile, or create a profile if you are new here." : "Sign in and you will be asked to join the club."),
      !canSignUp && quiet("This instance is not accepting new profiles right now."));
  }
  return node("div", { class: "auth stack" }, header, body);
}

function keyPanel() {
  if (!recoveryKey) return null;
  return panel(title("Save your recovery key"),
    quiet("Keep it private. It restores your profile if you forget your password, and it is only shown once."),
    node("div", { class: "key" }, recoveryKey),
    button("Done", () => { recoveryKey = undefined; return render(); }));
}

function resetPanel() {
  if (!me?.recovered) return null;
  return panel(title("Set a new password"),
    quiet("You signed in with a recovery key, so you can choose a new password now without the old one."),
    form("Save new password", async (data) => {
      await api("me/password", "PUT", { password: data.get("password"), ...(me.username ? {} : { username: data.get("username") }) });
      me = await api("me");
      toast("Password saved.");
      await render();
    }, !me.username && usernameField("Username", ""), passwordField("New password", "password", "new-password")));
}

function resetDiscussion() {
  discussionPath = undefined;
  revealThread = false;
  revealedPosts = new Set();
  reply = undefined;
  editingPost = undefined;
  reportingPost = undefined;
}

function resetMoments() {
  momentReplyPages = new Map();
  momentsPage = undefined;
  momentsKind = "";
  momentsUpTo = undefined;
  momentsReveal = false;
  momentReply = undefined;
  editingMoment = undefined;
  reportingMoment = undefined;
  revealedMoments = new Set();
}

function resetRead() {
  feedDiscussion = undefined;
  thread = "general";
  resetDiscussion();
  revealNotes = false;
  noteToEdit = undefined;
  notePage = undefined;
  resetMoments();
  editionOpen = false;
  readBookLink = false;
}

function selectSection(next) {
  if (section === "Discussion" && next !== "Discussion") {
    feedDiscussion = undefined;
    resetDiscussion();
  }
  if (next !== "Admin") lastInvitation = undefined;
  section = next;
}

function openThread(id) {
  if (thread !== id) {
    feedDiscussion = undefined;
    resetDiscussion();
  }
  thread = id;
  section = "Discussion";
  return render();
}

const defaultClubSection = () => has("club-home") ? "Club home" : "Reading";

function selectClub(id) {
  clubID = id;
  if (id !== observed?.id) observed = undefined;
  readID = undefined;
  section = defaultClubSection();
  startDraft = undefined;
  sourceID = undefined;
  catalogQuery = "";
  catalogFormat = "";
  catalogCursor = undefined;
  eventID = undefined;
  showPastEvents = false;
  editingEvent = false;
  editingHome = false;
  scrapbookReadID = undefined;
  together.reset();
  resetRead();
}

async function reloadClubs() {
  clubs = await api("clubs");
  if (observed && clubs.some(({ id }) => id === observed.id)) observed = undefined;
  if (!clubID || (!clubs.some(({ id }) => id === clubID) && observed?.id !== clubID)) {
    const previous = section;
    selectClub(clubs[0]?.id);
    if (standaloneSections.includes(previous)) section = previous;
  }
  await render();
}

const roleName = (role) => role === "admin" ? "Administrator" : role === "host" ? "Host" : "Member";
const canOwnClubs = () => me.role === "admin" || me.role === "host";
const canShareCopies = () => me.canHost || me.role === "admin";

async function joinedClub(id) {
  history.replaceState(null, "", "/");
  welcomeClub = id;
  selectClub(id);
  await reloadClubs();
}

function welcomeView() {
  const club = welcomeClub && clubs.find(({ id }) => id === welcomeClub);
  if (!club || clubID !== club.id || standaloneSections.includes(section)) return null;
  const open = (next) => () => {
    welcomeClub = undefined;
    readID = club.currentReadID ?? undefined;
    resetRead();
    return next();
  };
  return onboarding.welcomePanel(club, {
    openPlan: open(() => { section = "Reading"; return render(); }),
    openDiscussion: open(() => openThread("general")),
    dismiss: () => { welcomeClub = undefined; return render(); },
  });
}

function joinPanel() {
  return panel(title("Join a club"),
    form("Join club", async (data) => {
      const name = data.get("name").trim();
      const result = await api("clubs/join", "POST", { code: data.get("code"), ...(name === me.name ? {} : { name }) });
      await joinedClub(result.id);
    }, input("Invite code", "code", { required: true, value: hashParam("join"), autocomplete: "off", autocapitalize: "characters" }),
    input("Name to show in this club", "name", { required: true, value: me.name, maxlength: 36, autocomplete: "nickname" })));
}

function clubsPanel() {
  const start = canOwnClubs() ? setup.firstClub({
    created: async () => { clubs = await api("clubs"); },
    open: (id) => { selectClub(id); return render(); },
    invitationDetails: (response, revoke) => onboarding.clubInvitationDetails(response,
      { registration: discovery.registration, admin: me.role === "admin" && has("welcome-invitations"), revoke }),
  }) : panel(title("Start a club"), quiet("Only hosts start clubs. An administrator of this instance can make your profile a host."));
  return node("div", { class: "stack" }, node("header", {}, node("span", { class: "eyebrow" }, "Read together"), node("h1", {}, "Clubs")),
    node("div", { class: "pair" }, joinPanel(), start));
}

const standaloneSections = ["Home", "Books", "Book", "People", "Profile", "Notifications", "Manage clubs", "My notes", "Journal", "Club Feed", "Settings", "Admin"];

function go(next, prepare) {
  selectSection(next);
  prepare?.();
  return render();
}

function openProfile(id) {
  profileID = id;
  profileTab = "posts";
  profilePage = undefined;
  profileShelfStatus = "";
  resetSocial();
  return go("Profile");
}

function openBook(id) {
  bookID = id;
  bookPostsPage = undefined;
  bookEdit = false;
  linkingEdition = false;
  resetSocial();
  return go("Book");
}

function sidebar() {
  const current = (name) => ({ "aria-current": section === name ? "page" : undefined });
  const clubButton = (club, observing) => button(club.name, () => {
    selectClub(club.id);
    return render();
  }, { "aria-current": club.id === clubID && !standaloneSections.includes(section) ? "page" : undefined,
    "aria-label": observing ? club.name + ", viewing as administrator" : undefined });
  return node("aside", { class: "sidebar" },
    node("nav", { "aria-label": "Community" },
      has("social-feed") && button("Home", () => go("Home", () => { feedCursor = undefined; resetSocial(); }), current("Home")),
      has("books") && button("Books", () => go("Books", () => { bookPage = undefined; }), { "aria-current": ["Books", "Book"].includes(section) ? "page" : undefined }),
      has("social-profiles") && button("People", () => go("People"), { "aria-current": ["People", "Profile"].includes(section) ? "page" : undefined }),
      has("club-feed") && button("Club Feed", () => go("Club Feed", () => { feedPage = undefined; }), current("Club Feed"))),
    title("Your clubs"),
    node("nav", { "aria-label": "Your clubs" }, clubs.map((club) => clubButton(club)),
    observed && clubButton(observed, true),
    button(canOwnClubs() ? "Start or join a club" : "Join a club", () => go("Manage clubs"), current("Manage clubs")),
    button("My notes", () => go("My notes", () => { notePage = undefined; }), current("My notes")),
    has("journal") && button("Journal", () => go("Journal"), current("Journal"))));
}

function day(value) {
  return value == null ? "" : new Intl.DateTimeFormat(undefined, { dateStyle: "medium" }).format(value);
}

function feedHeadline({ memberName, kind, label }) {
  const member = memberName ?? "A member";
  switch (kind) {
    case "readStarted": return `${member} started ${label}`;
    case "checkpoint": return `${member} reached ${label}`;
    case "pollClosed": return label ? `${member} closed the vote for ${label}` : `${member} closed the vote`;
    case "planChanged": return `${member} updated the reading plan`;
    case "post": return `${member} posted about ${label}`;
    default: return label || "Club activity";
  }
}

async function openFeedEvent(event) {
  selectClub(event.clubID);
  if (event.discussion) {
    feedDiscussion = event.discussion;
    readID = feedDiscussion.readID;
    thread = feedDiscussion.threadID;
    section = "Discussion";
  }
  await render();
  window.scrollTo(0, 0);
}

async function clubFeed() {
  const params = new URLSearchParams();
  if (feedPage) params.set("before", feedPage);
  const { events, before } = await api("me/feed" + (params.size ? "?" + params : ""));
  return panel(title("Club Feed"), events.length ? list(events.map((event) => node("article", { class: "between" },
    node("div", {}, node("strong", {}, feedHeadline(event)), quiet(event.clubName + " · " + day(event.createdAt))),
    button(event.discussion ? "Open discussion" : "Open " + event.clubName, () => openFeedEvent(event))))) :
    quiet("Activity from your clubs will appear here."),
  line(feedPage && button("Newest activity", () => { feedPage = undefined; return render(); }),
    before && button("Older activity", () => { feedPage = before; return render(); })));
}

function bookPicker(selected, onPick, options = {}) {
  const results = node("div", { class: "stack" });
  const picked = node("div", {});
  const summary = node("summary", {});
  const paint = () => {
    summary.textContent = selected ? "Change the attached book" : options.summary ?? "Attach a book";
    picked.replaceChildren(...(selected ? [node("div", { class: "attached" }, cover(selected),
      node("div", {}, node("strong", {}, selected.title), selected.author && quiet(selected.author)),
      button("Remove book", () => choose(undefined), { "aria-label": "Remove " + selected.title }))] : []));
  };
  const choose = async (book) => {
    selected = book;
    paint();
    await onPick(book);
  };
  paint();
  const search = form("Find", async (data) => {
    const q = data.get("q").trim();
    const { books } = await api("books?" + new URLSearchParams({ q }));
    results.replaceChildren(books.length ? node("ul", { class: "rows compact" }, books.slice(0, 8).map((book) => node("li", {},
      node("div", { class: "between" }, node("div", {}, node("strong", {}, book.title), quiet(book.author ?? "")),
        button("Attach", () => choose(book), { "aria-label": "Attach " + book.title }))))) :
      quiet("No books match. Add it below with its title and author."));
  }, input("Search books by title or author", "q", { type: "search", maxlength: 120, required: true }));
  const create = node("details", {}, node("summary", {}, "Add a book that isn’t listed"),
    form("Add and attach", async (data) => {
      const book = await api("books", "POST", { title: data.get("title"), author: data.get("author") || null, isbn: data.get("isbn") || null });
      await choose(book);
    }, input("Title", "title", { maxlength: 160, required: true }), input("Author", "author", { maxlength: 120 }),
    input("ISBN (optional)", "isbn", { maxlength: 20, inputmode: "numeric" })));
  return node("details", { class: "picker", open: options.open || undefined }, summary, picked, search, results, create);
}

function composer() {
  const clubOptions = clubs.map(({ id, name }) => [id, name]);
  const kindField = choices("What is this?", "kind", [["update", "Update"], ["question", "Question"], ["recommendation", "Recommendation"], ["review", "Review"]], composerKind);
  const audienceField = choices("Who can see it", "audience", [["followers", "People who follow me"], ["instance", "Everyone on this instance"],
    ...(clubOptions.length ? [["club", "One of my clubs"]] : []), ["private", "Only me"]], composerAudience);
  const clubField = clubOptions.length > 0 && choices("Club", "clubID", clubOptions, clubID ?? clubOptions[0][0]);
  const ratingField = choices("Rating", "rating", [[5, "★★★★★"], [4, "★★★★"], [3, "★★★"], [2, "★★"], [1, "★"]], 5);
  const sync = () => {
    composerKind = kindField.querySelector("select").value;
    composerAudience = audienceField.querySelector("select").value;
    if (clubField) clubField.hidden = composerAudience !== "club";
    ratingField.hidden = composerKind !== "review";
  };
  kindField.addEventListener("change", sync);
  audienceField.addEventListener("change", sync);
  const needsBook = () => ["review", "recommendation"].includes(composerKind);
  const attached = node("p", { class: "quiet", "aria-live": "polite" });
  const describeBook = () => { attached.textContent = composerBook ? "Attached: " + composerBook.title : needsBook() ? "Reviews and recommendations need a book attached below." : ""; };
  kindField.addEventListener("change", describeBook);
  const share = draftForm("composer", "Share", async (data) => {
    if (needsBook() && !composerBook) throw new Error("Attach the book you are reviewing or recommending.");
    await api("social/posts", "POST", {
      kind: composerKind, body: data.get("body"), audience: composerAudience,
      ...(composerAudience === "club" ? { clubID: data.get("clubID") } : {}),
      ...(composerBook ? { bookID: composerBook.id } : {}),
      ...(composerKind === "review" ? { rating: Number(data.get("rating")) } : {}),
      isSpoiler: Boolean(data.get("spoiler")),
    });
    composerBook = undefined;
    composerKind = "update";
    feedCursor = undefined;
    toast("Shared.");
    await render();
  }, area("Your words", "body", "", { required: true, maxlength: 3000, placeholder: "What are you reading, wondering or recommending?" }),
  node("div", { class: "controls" }, kindField, audienceField, clubField, ratingField),
  attached,
  input("Hide behind a spoiler warning", "spoiler", { type: "checkbox" }),
  quiet("Mention someone with @username. Only people who can already see the post are notified."));
  sync();
  describeBook();
  return node("section", { class: "composer" }, node("h2", {}, "Share with your readers"), share,
    bookPicker(composerBook, (book) => { composerBook = book; describeBook(); }));
}

function reactionRow(reactions, onToggle, enabled) {
  return node("div", { class: "line" }, reactionEmoji.map((emoji) => {
    const entry = reactions.find((reaction) => reaction.emoji === emoji);
    const mine = Boolean(entry?.mine);
    return button(emoji + (entry?.count ? " " + entry.count : ""), () => onToggle(emoji, !mine),
      { "aria-pressed": String(mine), "aria-label": "React " + emoji, disabled: !enabled });
  }));
}

function postMeta(post) {
  return quiet([when(post.createdAt), post.editedAt && "edited", post.kind !== "comment" && kindNames[post.kind]].filter(Boolean).join(" · "));
}

function socialEditForm(post) {
  const canNarrow = post.kind !== "comment";
  const narrower = post.audience === "instance" ? [["instance", "Everyone on this instance"], ["followers", "People who follow me"], ["private", "Only me"]] :
    post.audience === "followers" ? [["followers", "People who follow me"], ["private", "Only me"]] :
    post.audience === "club" ? [["club", post.clubName ?? "Club"], ["private", "Only me"]] : [["private", "Only me"]];
  return form("Save changes", async (data) => {
    await api("social/posts/" + post.id, "PATCH", {
      body: data.get("body"), isSpoiler: Boolean(data.get("spoiler")),
      ...(canNarrow && data.get("audience") ? { audience: data.get("audience") } : {}),
      ...(post.kind === "review" ? { rating: Number(data.get("rating")) } : {}),
    });
    editingSocial = undefined;
    await render();
  }, area("Your words", "body", post.body, { required: true, maxlength: 3000 }),
  post.kind === "review" && choices("Rating", "rating", [[5, "★★★★★"], [4, "★★★★"], [3, "★★★"], [2, "★★"], [1, "★"]], post.rating ?? 5),
  canNarrow && narrower.length > 1 && choices("Who can see it (can only narrow)", "audience", narrower, post.audience),
  input("Hide behind a spoiler warning", "spoiler", { type: "checkbox", checked: post.isSpoiler }),
  button("Cancel", () => { editingSocial = undefined; return render(); }));
}

function socialReportForm(post) {
  return form("Send report", async (data) => {
    await api("social/posts/" + post.id + "/report", "POST", { reason: data.get("reason") });
    reportingSocial = undefined;
    toast("Report sent for review.");
    await render();
  }, area("Why are you reporting this?", "reason", "", { required: true, maxlength: 400 }),
  button("Cancel report", () => { reportingSocial = undefined; return render(); }));
}

function socialBody(post, reveals) {
  if (post.concealed) {
    return node("div", { class: "spoiler" }, node("span", {}, "Spoiler hidden until you choose to see it."),
      line(button("Reveal spoiler", () => { reveals.add(post.rootID ?? post.id); return render(); })));
  }
  return [post.isSpoiler && node("div", { class: "line" }, node("span", { class: "audience" }, "Contains spoilers"),
    reveals.has(post.rootID ?? post.id) && button("Hide again", () => { reveals.delete(post.rootID ?? post.id); return render(); })),
  post.rating && stars(post.rating),
  node("p", { class: "body pre" }, post.body)];
}

function socialCard(post, options = {}) {
  const own = post.author.id === me.id;
  const reveals = revealedSocial;
  const thread = options.thread;
  const actions = node("div", { class: "actions" },
    post.kind !== "comment" && button(expandedPost === post.id ? "Hide comments" : count(post.replyCount, "comment"), () => {
      expandedPost = expandedPost === post.id ? undefined : post.id;
      commentReply = undefined;
      commentCursor = undefined;
      return render();
    }, { "aria-expanded": String(expandedPost === post.id) }),
    thread && !post.concealed && button("Reply", () => { commentReply = post; return render(); }),
    post.canEdit && !post.concealed && button("Edit", () => { editingSocial = post.id; reportingSocial = undefined; return render(); }),
    post.canDelete && button(own ? "Delete" : "Remove", async () => {
      if (!confirm(own ? "Delete this " + (post.kind === "comment" ? "comment" : "post") + "?" : "Remove this " + (post.kind === "comment" ? "comment" : "post") + " by " + post.author.name + "?")) return;
      await api("social/posts/" + post.id, "DELETE");
      if (expandedPost === post.id) expandedPost = undefined;
      await render();
    }, { class: "danger" }),
    !own && reportingSocial !== post.id && button("Report", () => { reportingSocial = post.id; editingSocial = undefined; return render(); }));
  return node("article", { class: "card" + (post.kind === "comment" ? " comment" : "") },
    node("header", {}, node("div", { class: "person" }, avatar(post.author, post.kind === "comment" ? "small" : undefined),
      node("div", {}, button(post.author.name, () => openProfile(post.author.id), { class: "link" }), postMeta(post))),
      node("div", { class: "line" }, post.kind !== "comment" && audienceBadge(post.audience, post.clubName))),
    post.book && post.kind !== "comment" && node("div", { class: "attached" }, cover(post.book, { open: () => openBook(post.book.pageID) }),
      node("div", {}, node("strong", {}, post.book.title), post.book.author && quiet(post.book.author))),
    editingSocial === post.id ? socialEditForm(post) : socialBody(post, reveals),
    !post.concealed && reactionRow(post.reactions, async (emoji, enabled) => {
      await api("social/posts/" + post.id + "/reaction", "PUT", { emoji, enabled });
      await render();
    }, true),
    actions,
    reportingSocial === post.id && socialReportForm(post),
    options.comments);
}

async function commentThread(root) {
  const params = new URLSearchParams();
  if (revealedSocial.has(root.id)) params.set("reveal", "true");
  if (commentCursor?.root === root.id) params.set("after", commentCursor.after);
  let detail;
  try {
    detail = await api("social/posts/" + root.id + (params.size ? "?" + params : ""));
  } catch (error) {
    if (error.status !== 404) throw error;
    expandedPost = undefined;
    return quiet("This post is no longer available.");
  }
  const { comments } = detail;
  const ids = new Set(comments.map(({ id }) => id));
  const paging = line(commentCursor?.root === root.id && button("Earliest comments", () => { commentCursor = undefined; return render(); }),
    detail.after && button("Later comments", () => { commentCursor = { root: root.id, after: detail.after }; return render(); }));
  const byParent = new Map();
  for (const comment of comments) {
    const key = comment.parentID && comment.parentID !== root.id && ids.has(comment.parentID) ? comment.parentID : root.id;
    if (!byParent.has(key)) byParent.set(key, []);
    byParent.get(key).push(comment);
  }
  const branch = (parent) => (byParent.get(parent) ?? []).map((comment) => socialCard(comment, { thread: true,
    comments: byParent.has(comment.id) && node("div", { class: "replies" }, branch(comment.id)) }));
  const replyTarget = commentReply?.rootID === root.id ? commentReply : root;
  const composerForm = draftForm("comment:" + root.id, "Comment", async (data) => {
    await api("social/posts/" + root.id + "/comments", "POST", {
      body: data.get("body"), ...(replyTarget.id !== root.id ? { parentID: replyTarget.id } : {}),
      isSpoiler: Boolean(root.isSpoiler || data.get("spoiler")),
    });
    commentReply = undefined;
    await render();
  }, replyTarget.id !== root.id && line(node("span", {}, "Replying to " + replyTarget.author.name), button("Cancel", () => { commentReply = undefined; return render(); })),
  area("Your comment", "body", "", { required: true, maxlength: 3000 }),
  root.isSpoiler ? quiet("Comments on a spoiler post are hidden as spoilers too.") : input("Hide behind a spoiler warning", "spoiler", { type: "checkbox" }));
  return node("div", { class: "replies" }, comments.length ? branch(root.id) : quiet("No comments yet."), paging, composerForm);
}

async function withReveals(posts) {
  return (await Promise.all(posts.map(async (post) => {
    if (!post.concealed || !revealedSocial.has(post.id)) return post;
    try {
      return (await api("social/posts/" + post.id + "?reveal=true")).post;
    } catch (error) {
      revealedSocial.delete(post.id);
      if (error.status === 404 || error.status === 403) return null;
      throw error;
    }
  }))).filter(Boolean);
}

async function postList(posts, empty) {
  const visible = await withReveals(posts);
  if (!visible.length) return empty;
  return node("ul", { class: "feed" }, await Promise.all(visible.map(async (post) => node("li", {},
    socialCard(post, { comments: expandedPost === post.id && await commentThread(post) })))));
}

async function focusedPostPanel() {
  if (!focusPost) return null;
  let detail;
  try {
    detail = await api("social/posts/" + focusPost + (revealedSocial.has(focusPost) ? "?reveal=true" : ""));
  } catch (error) {
    if (error.status !== 404) throw error;
    focusPost = undefined;
    return panel(quiet("This post is no longer available."));
  }
  const root = detail.post;
  focusPost = root.id;
  return panel(node("div", { class: "between" }, title("From your notifications"), button("Dismiss", () => { focusPost = undefined; expandedPost = undefined; return render(); })),
    socialCard(root, { comments: await commentThread(root) }));
}

async function socialHome() {
  const params = new URLSearchParams({ filter: feedFilter });
  if (feedCursor) params.set("before", feedCursor);
  const focused = await focusedPostPanel();
  const page = await api("social/feed?" + params);
  const posts = page.posts.filter(({ id }) => id !== focusPost);
  const { before } = page;
  const filters = node("div", { class: "filters", role: "group", "aria-label": "Feed filter" },
    [["all", "Everything"], ["following", "People I follow"], ["clubs", "My clubs"]].map(([value, text]) =>
      button(text, () => { feedFilter = value; feedCursor = undefined; return render(); }, { "aria-pressed": String(feedFilter === value) })));
  const empty = feedFilter === "following" ? emptyState("✦", "Nothing from the people you follow yet", "Find readers under People, or widen the filter.") :
    feedFilter === "clubs" ? emptyState("📚", "No club posts yet", "Posts shared to a club show up here for its members.") :
    emptyState("🪶", "A quiet start", "Share what you’re reading above, or follow a few people to fill this up.");
  return node("div", { class: "stack" },
    node("header", {}, node("span", { class: "eyebrow" }, "Home"), node("h1", {}, "Reading together")),
    focused,
    composer(),
    node("div", { class: "toolbar" }, filters, feedCursor && button("Newest", () => { feedCursor = undefined; return render(); })),
    await postList(posts, empty),
    before && line(button("Older posts", () => { feedCursor = before; return render(); })));
}

const statusOptions = [["want", "Want to read"], ["current", "Reading now"], ["finished", "Finished"], ["stopped", "Stopped"]];
const shelfAudienceOptions = [["private", "Only me"], ["followers", "People who follow me"], ["instance", "Everyone on this instance"]];

async function booksScreen() {
  const params = new URLSearchParams();
  if (bookQuery) params.set("q", bookQuery);
  if (bookPage) params.set("before", bookPage);
  const [{ books, before }, shelf] = await Promise.all([api("books" + (params.size ? "?" + params : "")),
    has("shelves") ? api("me/shelf?status=current") : { shelf: [] }]);
  return node("div", { class: "stack" },
    node("header", {}, node("span", { class: "eyebrow" }, "Books"), node("h1", {}, "Books on this instance")),
    shelf.shelf.length > 0 && panel(title("You’re reading"), node("div", { class: "shelf" }, shelf.shelf.map((entry) => cover(entry.book, { open: () => openBook(entry.book.pageID) })))),
    panel(form("Search", (data) => { bookQuery = data.get("q").trim(); bookPage = undefined; return render(); },
      input("Search titles and authors", "q", { type: "search", value: bookQuery, maxlength: 120 })),
    books.length ? list(books.map((book) => bookRow(book, line(button("Open", () => openBook(book.pageID), { "aria-label": "Open " + book.title }))))) :
      emptyState("📖", bookQuery ? "No books match “" + bookQuery + "”" : "No books yet", "Add one below. Books here are described by their title, author and ISBN only."),
    line(bookPage && button("Newest books", () => { bookPage = undefined; return render(); }), before && button("More books", () => { bookPage = before; return render(); }))),
    panel(title("Add a book"), quiet("Matching ISBNs reuse an existing book. Different ISBNs stay separate so editions can be linked."),
      form("Add book", async (data) => {
        const book = await api("books", "POST", { title: data.get("title"), author: data.get("author") || null, isbn: data.get("isbn") || null });
        await openBook(book.pageID);
      }, input("Title", "title", { maxlength: 160, required: true }), input("Author", "author", { maxlength: 120 }),
      input("ISBN (optional)", "isbn", { maxlength: 20, inputmode: "numeric" }))));
}

function shelfForm(book, entry) {
  return form(entry ? "Save shelf" : "Add to my shelf", async (data) => {
    const dateValue = (name) => data.get(name) ? new Date(data.get(name) + "T12:00:00").getTime() : null;
    await api("me/shelf/" + book.id, "PUT", { status: data.get("status"), audience: data.get("audience"), startedAt: dateValue("started"), finishedAt: dateValue("finished") });
    toast("Shelf updated.");
    await render();
  }, choices("Status", "status", statusOptions, entry?.status ?? "want"),
  choices("Who can see this shelf entry", "audience", shelfAudienceOptions, entry?.audience ?? "private"),
  node("div", { class: "pair" }, input("Started", "started", { type: "date", value: dateInputValue(entry?.startedAt) }),
    input("Finished", "finished", { type: "date", value: dateInputValue(entry?.finishedAt) })),
  entry && button("Remove from shelf", async () => {
    if (!confirm("Remove “" + book.title + "” from your shelf?")) return;
    await api("me/shelf/" + book.id, "DELETE");
    await render();
  }, { class: "danger" }));
}

function reviewForm(book) {
  return draftForm("review:" + book.id, "Publish review", async (data) => {
    await api("social/posts", "POST", { kind: "review", body: data.get("body"), audience: data.get("audience"), bookID: book.id,
      rating: Number(data.get("rating")), isSpoiler: Boolean(data.get("spoiler")) });
    toast("Review shared.");
    await render();
  }, choices("Rating", "rating", [[5, "★★★★★"], [4, "★★★★"], [3, "★★★"], [2, "★★"], [1, "★"]], 5),
  area("Your review", "body", "", { required: true, maxlength: 3000 }),
  choices("Who can read it", "audience", [["followers", "People who follow me"], ["instance", "Everyone on this instance"], ["private", "Only me"]], "followers"),
  input("Contains spoilers", "spoiler", { type: "checkbox" }));
}

async function bookScreen() {
  let page;
  try {
    const params = new URLSearchParams();
    if (bookPostsPage) params.set("before", bookPostsPage);
    page = await api("books/" + bookID + (params.size ? "?" + params : ""));
  } catch (error) {
    if (error.status !== 404) throw error;
    return panel(title("This book is no longer available."), button("Back to books", () => go("Books")));
  }
  const { book, editions, shelf, reviewSummary, posts, before, clubReads, readers } = page;
  const canEditBook = page.canEdit;
  const canLinkEditions = page.canLink;
  const shelfBook = shelf?.book ?? book;
  const myReview = posts.find((post) => post.kind === "review" && post.author.id === me.id);
  const header = node("header", { class: "book" }, cover(book, { large: true }), node("div", {},
    node("span", { class: "eyebrow" }, "Book"), node("h1", {}, book.title),
    quiet([book.author, book.isbn && "ISBN " + book.isbn].filter(Boolean).join(" · ")),
    node("div", { class: "meta" }, reviewSummary.count > 0 ? [stars(Math.round(reviewSummary.average)), quiet(count(reviewSummary.count, "review") + " you can see")] : quiet("No reviews you can see yet"),
      shelf && badge(shelfNames[shelf.status])),
    editions.length > 0 && quiet("Other editions: " + editions.map(({ title, author }) => [title, author].filter(Boolean).join(" by ")).join("; ")),
    (canEditBook || canLinkEditions) && line(canEditBook && button(bookEdit ? "Cancel editing" : "Edit details", () => { bookEdit = !bookEdit; return render(); }),
      canLinkEditions && button(linkingEdition ? "Cancel linking" : "Link an edition", () => { linkingEdition = !linkingEdition; return render(); }))));
  const edit = bookEdit && canEditBook && panel(title("Edit book details"), form("Save details", async (data) => {
    await api("books/" + book.id, "PATCH", { title: data.get("title"), author: data.get("author") || null, isbn: data.get("isbn") || null });
    bookEdit = false;
    await render();
  }, input("Title", "title", { value: book.title, maxlength: 160, required: true }), input("Author", "author", { value: book.author ?? "", maxlength: 120 }),
  input("ISBN", "isbn", { value: book.isbn ?? "", maxlength: 20, inputmode: "numeric" })));
  const link = linkingEdition && canLinkEditions && panel(title("Link an edition to this page"),
    quiet("Linking shows the edition’s shelves and reviews here. Club checkpoints stay with their own read."),
    bookPicker(undefined, async (edition) => {
      if (!edition) return;
      await api("books/" + book.id + "/editions", "PUT", { editionID: edition.id });
      linkingEdition = false;
      toast("Edition linked.");
      await render();
    }, { open: true, summary: "Choose the edition" }),
    editions.length > 0 && list(editions.map((edition) => node("div", { class: "between" }, node("div", {}, node("strong", {}, edition.title), quiet(edition.author ?? "")),
      button("Unlink", async () => {
        await api("books/" + book.id + "/editions/" + edition.id, "DELETE");
        await render();
      }, { class: "danger", "aria-label": "Unlink " + edition.title })))));
  const shelfPanel = has("shelves") && panel(title("Your shelf"),
    shelf ? quiet(shelfNames[shelf.status] + " · " + audienceNames[shelf.audience] + [shelf.startedAt && " · started " + day(shelf.startedAt), shelf.finishedAt && " · finished " + day(shelf.finishedAt)].filter(Boolean).join("")) :
      quiet("Shelf entries are private unless you choose otherwise."),
    shelf && shelfBook.id !== book.id && quiet("Shelved as the edition “" + shelfBook.title + "”."),
    node("details", { open: !shelf || undefined }, node("summary", {}, shelf ? "Change status, dates or who can see it" : "Add this book to your shelf"), shelfForm(shelfBook, shelf)));
  const reviewPanel = panel(title("Your review"), myReview ? socialCard(myReview, { comments: expandedPost === myReview.id && await commentThread(myReview) }) :
    node("details", { open: isDirty("review:" + book.id) || undefined }, node("summary", {}, "Write a review"), reviewForm(book)));
  const clubsPanel = clubReads.length > 0 && panel(title("Read in your clubs"), list(clubReads.map((read) => node("div", { class: "between" },
    node("div", {}, node("strong", {}, read.clubName), quiet([read.title, read.closedAt ? "finished " + day(read.closedAt) : "reading now"].join(" · "))),
    button("Open club", () => { selectClub(read.clubID); readID = read.readID; section = "Reading"; return render(); }, { "aria-label": "Open " + read.clubName })))));
  const readersPanel = readers.length > 0 && panel(title("Readers you can see"), list(readers.map(({ person, status, finishedAt }) =>
    node("div", { class: "between" }, personRow(person), quiet(shelfNames[status] + (finishedAt ? " · " + day(finishedAt) : ""))))));
  const others = posts.filter((post) => post.id !== myReview?.id);
  const postsPanel = panel(title("Posts about this book"), await postList(others, emptyState("🪶", "No posts about this book yet", "Reviews and recommendations from people you can see appear here.")),
    line(bookPostsPage && button("Newest", () => { bookPostsPage = undefined; return render(); }), before && button("Older posts", () => { bookPostsPage = before; return render(); })));
  const journalLinks = has("journal") && line(button("Write about it in my journal", () => { journal.startEntry({ book }); return go("Journal"); }),
    button("My journal entries for this book", () => { journal.showBook(book); return go("Journal"); }));
  return node("div", { class: "stack" }, header, journalLinks, edit, link, node("div", { class: "pair" }, shelfPanel, reviewPanel), clubsPanel, readersPanel, postsPanel);
}

function followButton(person, relationship) {
  const path = "profiles/" + person.id + "/follow";
  if (relationship.following === "accepted") return button("Unfollow", async () => { await api(path, "DELETE"); await render(); }, { "aria-label": "Unfollow " + person.name });
  if (relationship.following === "pending") return button("Cancel request", async () => { await api(path, "DELETE"); await render(); }, { "aria-label": "Cancel your follow request to " + person.name });
  return button("Follow", async () => {
    const { state } = await api(path, "POST");
    toast(state === "pending" ? "Request sent. " + person.name + " approves followers." : "You now follow " + person.name + ".");
    await render();
  }, { class: "primary", "aria-label": "Follow " + person.name });
}

async function peopleScreen() {
  const follows = has("follows") ? await api("me/follows") : null;
  const results = node("div", {});
  const search = panel(title("Find readers"), quiet("Only people who chose to be discoverable appear in search. Anyone can still be reached from their posts."),
    form("Search", async (data) => {
      peopleQuery = data.get("q").trim();
      const { people } = await api("people?" + new URLSearchParams({ q: peopleQuery }));
      results.replaceChildren(people.length ? list(people.map((person) => node("div", { class: "between" },
        node("div", { class: "person" }, avatar(person), node("div", {}, button(person.name, () => openProfile(person.id), { class: "link" }),
          quiet([person.username && "@" + person.username, person.bio].filter(Boolean).join(" · ")),
          person.genres.length > 0 && node("div", { class: "chips" }, person.genres.map((genre) => node("span", { class: "chip" }, genre))))),
        button("View profile", () => openProfile(person.id), { "aria-label": "View " + person.name })))) :
        emptyState("🔍", "No one matches “" + peopleQuery + "”", "Try part of a name or username."));
    }, input("Name or username", "q", { type: "search", value: peopleQuery, minlength: 2, maxlength: 60, required: true })), results);
  if (!follows) return node("div", { class: "stack" }, node("header", {}, node("span", { class: "eyebrow" }, "People"), node("h1", {}, "Readers")), search);
  const personList = (people, actions, empty) => people.length ? list(people.map((person) => node("div", { class: "between" },
    node("div", { class: "person" }, avatar(person), node("div", {}, button(person.name, () => openProfile(person.id), { class: "link" }), person.username && quiet("@" + person.username))),
    line(actions(person))))) : quiet(empty);
  const requests = follows.requests.length > 0 && panel(title("Waiting for your approval"),
    personList(follows.requests, (person) => [
      button("Accept", async () => { await api("me/followers/" + person.id, "PUT", { accepted: true }); await render(); }, { class: "primary", "aria-label": "Accept " + person.name }),
      button("Decline", async () => { await api("me/followers/" + person.id, "DELETE"); await render(); }, { "aria-label": "Decline " + person.name }),
    ], ""));
  const network = node("div", { class: "pair" },
    panel(title("Following"), personList(follows.following, (person) => button("Unfollow", async () => { await api("profiles/" + person.id + "/follow", "DELETE"); await render(); }, { "aria-label": "Unfollow " + person.name }),
      "You aren’t following anyone yet."),
    follows.outgoing.length > 0 && [node("h3", {}, "Requests you sent"), personList(follows.outgoing, (person) =>
      button("Cancel", async () => { await api("profiles/" + person.id + "/follow", "DELETE"); await render(); }, { "aria-label": "Cancel request to " + person.name }), "")]),
    panel(title("Followers"), quiet("Removing a follower stops them seeing your followers-only posts and shelves. They are not told."),
      personList(follows.followers, (person) => button("Remove", async () => {
        if (!confirm("Remove " + person.name + " from your followers?")) return;
        await api("me/followers/" + person.id, "DELETE");
        await render();
      }, { class: "danger", "aria-label": "Remove follower " + person.name }), "Nobody follows you yet. Followers only see what you choose to share with them.")));
  return node("div", { class: "stack" },
    node("header", {}, node("span", { class: "eyebrow" }, "People"), node("h1", {}, "Readers"),
      quiet("Blocking and discoverability live under Settings → Privacy.")),
    requests, search, network);
}

async function profileScreen() {
  let profile;
  try {
    profile = await api("profiles/" + profileID);
  } catch (error) {
    if (error.status !== 404) throw error;
    return panel(title("This profile is unavailable."), button("Back to people", () => go("People")));
  }
  const self = profile.isSelf;
  const params = new URLSearchParams();
  if (profilePage) params.set("before", profilePage);
  if (profileTab === "shelf" && profileShelfStatus) params.set("status", profileShelfStatus);
  const content = profileTab === "shelf" ? await api("profiles/" + profileID + "/shelf" + (params.size ? "?" + params : "")) :
    await api("profiles/" + profileID + "/posts" + (params.size ? "?" + params : ""));
  const header = node("header", { class: "person" }, avatar(profile, "large"), node("div", {},
    node("span", { class: "eyebrow" }, self ? "Your profile" : "Profile"), node("h1", {}, profile.name),
    quiet([profile.username && "@" + profile.username, count(profile.counts.followers, "follower"), profile.counts.following + " following", count(profile.counts.posts, "post")].filter(Boolean).join(" · ")),
    profile.bio && node("p", { class: "pre" }, profile.bio),
    profile.genres.length > 0 && node("div", { class: "chips" }, profile.genres.map((genre) => node("span", { class: "chip" }, genre))),
    line(self ? button("Edit profile", () => go("Settings", () => { settingsTab = "profile"; })) : [
      has("follows") && followButton(profile, profile.relationship),
      profile.relationship.followedBy === "accepted" && badge("Follows you"),
      profile.relationship.followedBy === "pending" && button("Approve follow request", async () => { await api("me/followers/" + profile.id, "PUT", { accepted: true }); await render(); }),
      button("Block", async () => {
        if (!confirm("Block " + profile.name + "? You will no longer see each other’s posts, and any follows between you end.")) return;
        await api("blocks/" + profile.id, "PUT");
        toast(profile.name + " is blocked. Manage blocks under Settings → Privacy.");
        await go("People");
      }, { class: "danger" })])));
  const tabs = node("div", { class: "filters", role: "group", "aria-label": "Profile sections" },
    button("Posts", () => { profileTab = "posts"; profilePage = undefined; return render(); }, { "aria-pressed": String(profileTab === "posts") }),
    has("shelves") && button("Shelves", () => { profileTab = "shelf"; profilePage = undefined; return render(); }, { "aria-pressed": String(profileTab === "shelf") }));
  let body;
  if (profileTab === "shelf") {
    const statusFilter = node("div", { class: "filters", role: "group", "aria-label": "Shelf" }, [["", "All"], ...statusOptions].map(([value, text]) =>
      button(text, () => { profileShelfStatus = value; profilePage = undefined; return render(); }, { "aria-pressed": String(profileShelfStatus === value) })));
    body = panel(statusFilter, content.shelf.length ? [node("div", { class: "shelf" }, content.shelf.map((entry) => cover(entry.book, { open: () => openBook(entry.book.pageID) }))),
      list(content.shelf.map((entry) => node("div", { class: "between" }, node("div", {}, node("strong", {}, entry.book.title), quiet(entry.book.author ?? "")),
        quiet([shelfNames[entry.status], self && audienceNames[entry.audience], entry.finishedAt && "finished " + day(entry.finishedAt)].filter(Boolean).join(" · ")))))] :
      emptyState("📚", self ? "Your shelf is empty" : "Nothing shared on this shelf", self ? "Add books from any book page. Entries are private by default." : "Shelves are private unless their owner shares them."));
  } else {
    body = await postList(content.posts, emptyState("🪶", self ? "You haven’t posted yet" : "No posts you can see", null));
  }
  return node("div", { class: "stack" }, header, tabs, body,
    line(profilePage && button("Newest", () => { profilePage = undefined; return render(); }), content.before && button("Older", () => { profilePage = content.before; return render(); })));
}

async function openNotification(entry) {
  if (!entry.readAt) await api("notifications/" + entry.id + "/read", "PUT");
  unread = Math.max(0, unread - (entry.readAt ? 0 : 1));
  if (entry.kind.startsWith("follow")) {
    if (entry.actor) return openProfile(entry.actor.id);
    return go("People");
  }
  if (entry.postID || entry.rootID) {
    resetSocial();
    focusPost = entry.rootID ?? entry.postID;
    feedCursor = undefined;
    return go("Home");
  }
  if (entry.clubID) {
    selectClub(entry.clubID);
    if (entry.target?.kind === "meeting_poll") {
      planning.focusMeetingPoll(entry.target.id);
      section = "Sessions";
    } else if (entry.target?.kind === "checkpoint") {
      readID = entry.target.readID;
      section = "Reading";
    } else if (entry.target?.kind === "event") {
      eventID = entry.target.id;
      section = "Sessions";
    } else if (entry.kind === "club_poll") section = "Next book";
    else if (entry.kind.startsWith("club_event")) section = "Sessions";
    else if (entry.kind === "club_moment") section = "Moments";
    return render();
  }
  return render();
}

function notificationRow(entry) {
  const unreadRow = !entry.readAt;
  return node("article", { class: "between" + (unreadRow ? " unread" : "") },
    node("div", { class: "person" }, entry.actor ? avatar(entry.actor) : node("span", { class: "avatar tone-slate", "aria-hidden": "true" }, node("span", { class: "glyph" }, "🔔")),
      node("div", {}, node("strong", {}, entry.title), quiet([entry.actor?.name, entry.clubName, when(entry.createdAt)].filter(Boolean).join(" · ")))),
    line(entry.kind === "follow_request" && entry.actor && [
      button("Accept", async () => { await api("me/followers/" + entry.actor.id, "PUT", { accepted: true }); await refreshUnread(); await render(); }, { class: "primary", "aria-label": "Accept " + entry.actor.name }),
      button("Decline", async () => { await api("me/followers/" + entry.actor.id, "DELETE"); await refreshUnread(); await render(); }, { "aria-label": "Decline " + entry.actor.name })],
    button("Open", () => openNotification(entry), { "aria-label": "Open: " + entry.title }),
    unreadRow && button("Mark read", async () => { await api("notifications/" + entry.id + "/read", "PUT"); await render(); }, { "aria-label": "Mark read: " + entry.title })));
}

async function notificationsScreen() {
  const params = new URLSearchParams();
  if (notificationsPage) params.set("before", notificationsPage);
  if (notificationsUnreadOnly) params.set("unread", "true");
  const data = notificationsView === "digest" ? await api("notifications/digest?" + new URLSearchParams({ days: digestDays })) :
    await api("notifications" + (params.size ? "?" + params : ""));
  unread = data.unreadCount;
  const toolbar = node("div", { class: "toolbar" },
    node("div", { class: "filters", role: "group", "aria-label": "View" },
      button("Inbox", () => { notificationsView = "inbox"; notificationsPage = undefined; return render(); }, { "aria-pressed": String(notificationsView === "inbox") }),
      button("Catch-up", () => { notificationsView = "digest"; return render(); }, { "aria-pressed": String(notificationsView === "digest") }),
      notificationsView === "inbox" && button("Unread only", () => { notificationsUnreadOnly = !notificationsUnreadOnly; notificationsPage = undefined; return render(); }, { "aria-pressed": String(notificationsUnreadOnly) })),
    line(unread > 0 && button("Mark all read", async () => { await api("notifications/read-all", "POST", {}); unread = 0; await render(); }),
      button("Preferences", () => go("Settings", () => { settingsTab = "notifications"; }))));
  let body;
  if (notificationsView === "digest") {
    const days = choices("Period", "days", [[1, "Today"], [3, "Last 3 days"], [7, "Last week"], [14, "Last two weeks"], [30, "Last month"]], digestDays, { class: "inline" });
    days.querySelector("select").addEventListener("change", (event) => { digestDays = Number(event.target.value); perform(event.target, render); });
    body = panel(node("div", { class: "between" }, title("Since " + day(data.since)), days),
      data.groups.length ? data.groups.map((group) => node("section", {}, node("h3", {}, group.title),
        quiet(count(group.count, "notification") + (group.unreadCount ? " · " + group.unreadCount + " unread" : "")),
        list(group.latest.map(notificationRow)))) : emptyState("☕", "All caught up", "Nothing happened in this period that involves you."));
  } else {
    body = panel(data.notifications.length ? list(data.notifications.map(notificationRow)) :
      emptyState("🔔", notificationsUnreadOnly ? "No unread notifications" : "No notifications yet", "Replies, mentions, follows, club events and any reminders you turn on show up here."),
    line(notificationsPage && button("Newest", () => { notificationsPage = undefined; return render(); }),
      data.before && button("Older", () => { notificationsPage = data.before; return render(); })));
  }
  return node("div", { class: "stack" },
    node("header", {}, node("span", { class: "eyebrow" }, "Notifications"), node("h1", {}, unread ? count(unread, "unread notification") : "Notifications"),
      quiet("Everything stays inside this instance. There is no email or push delivery.")),
    toolbar, body);
}

const clubPath = (id) => "clubs/" + id;
const readPath = (club, id) => clubPath(club.id) + "/reads/" + id;
const isManager = (club) => me.role === "admin" || (me.role === "host" && club.ownerID === me.id);
const isMember = (club) => club.members.some(({ id }) => id === me.id);

function observerNote() {
  return quiet("You are viewing this club as an administrator. Join it from the Members tab to take part.");
}

function formatName(format) {
  return format === "audiobook" ? "audiobook" : "ebook";
}

function fileSize(bytes) {
  const [unit, divisor] = bytes >= 1e9 ? ["gigabyte", 1e9] : bytes >= 1e6 ? ["megabyte", 1e6] :
    bytes >= 1e3 ? ["kilobyte", 1e3] : ["byte", 1];
  return new Intl.NumberFormat(undefined, { style: "unit", unit, maximumFractionDigits: 1 }).format(bytes / divisor);
}

function hostCopy(club, id, source, book, format) {
  return api(readPath(club, id) + "/copy", "POST", { sourceID: source, publicationID: book.id, format });
}

function startRead(club) {
  const draft = startDraft ?? {};
  const current = club.reads.find(({ closedAt }) => closedAt == null);
  const chosen = Boolean(draft.pollID || draft.queueEntryID);
  const key = "start-read:" + club.id + ":" + (draft.queueEntryID ?? draft.pollID ?? draft.id ?? "manual");
  const cancel = () => { startDraft = undefined; drafts.delete(key); section = chosen ? "Next book" : "Reading"; return render(); };
  return panel(title(chosen ? "Start “" + draft.title + "”" : "Start a reading"),
    !chosen && quiet("Enter the book yourself, or pick one from a library you have been granted in the Library tab."),
    current && node("p", { class: "notice" }, "Starting this book finishes “" + current.title + "” for the whole club and moves it to History."),
    draftForm(key, "Start reading", async (data) => {
      const checkpoints = data.get("checkpoints").split("\n").map((text) => text.trim()).filter(Boolean).map((label) => ({ label }));
      let result;
      if (draft.queueEntryID) {
        if (current && !confirm("Finish “" + current.title + "” for the whole club and start “" + draft.title + "” now?")) {
          drafts.set(key, Object.fromEntries(data));
          return;
        }
        try {
          const started = await api(clubPath(club.id) + "/queue/" + draft.queueEntryID + "/start", "POST",
            { currentReadID: current?.id ?? null, checkpoints, series: draft.series ?? null });
          result = { id: started.readID };
        } catch (error) {
          if (error.status === 409 || error.status === 404) {
            drafts.set(key, Object.fromEntries(data));
            await render();
          }
          throw error;
        }
      } else {
        result = await api(clubPath(club.id) + "/reads", "POST", {
          title: data.get("title"), author: data.get("author") || null, series: draft.series ?? null,
          checkpoints, pollID: draft.pollID ?? null,
        });
      }
      let copyError;
      const format = data.get("hostFormat");
      if (format) {
        try {
          await hostCopy(club, result.id, draft.sourceID, draft, format);
        } catch (error) {
          copyError = error;
        }
      }
      startDraft = undefined;
      readID = result.id;
      section = "Reading";
      resetRead();
      await reloadClubs();
      if (copyError) toast("Reading started, but the club copy couldn’t be imported. " + copyError.message, true);
    }, input("Book title", "title", { value: draft.title, maxlength: 160, required: true, readonly: chosen }),
    input("Author", "author", { value: draft.author, maxlength: 120, readonly: chosen }),
    area("Checkpoints, one per line", "checkpoints", "", { maxlength: 2400 }),
    canShareCopies() && draft.shareableFormats?.length > 0 && choices("Club copy", "hostFormat",
      [["", "Members bring their own copies"], ...draft.shareableFormats.map((format) => [format, "Share the " + formatName(format)])], "")),
    draft.queueEntryID && quiet("Nothing starts on its own. The book begins when you press Start reading."),
    button("Cancel", cancel));
}

// The reader page decides what it can open from the same manifest; this only chooses the wording of the link.
function readerLinks(club, read, copy) {
  const kind = (file) => {
    const type = (file.contentType ?? "").toLowerCase();
    return type === "application/epub+zip" || type === "application/pdf" ? "Read" : type.startsWith("audio/") ? "Listen" : null;
  };
  const href = (position) => "/reader/#" + new URLSearchParams({ club: club.id, read: read.id, ...(position == null ? {} : { file: position }) });
  const playable = copy.files.map((file, position) => ({ file, position, kind: kind(file) })).filter((entry) => entry.kind);
  if (!playable.length) return quiet("This format can’t be opened in the browser. Download it to use in a reading app.");
  if (copy.files.length === 1 || playable.every((entry) => entry.kind === "Listen")) {
    return line(node("a", { class: "copy-download primary", href: href() }, playable[0].kind + " in the browser"),
      has("reader-positions") && quiet("Your place is saved for you alone."));
  }
  return line(playable.map(({ file, position, kind: verb }) => node("a", { class: "copy-download primary", href: href(position) }, verb + " " + file.name + " in the browser")));
}

// Length and chapters are shown only when the library supplied exact timing with the copy.
function copyFacts(copy) {
  if (copy.format !== "audiobook") return "Ebook";
  const timing = copy.timing;
  return ["Audiobook", timing && duration(Math.max(1, Math.round(timing.duration / 60))), timing?.chapters.length > 0 && count(timing.chapters.length, "chapter"),
    copy.files.length > 1 && count(copy.files.length, "file")].filter(Boolean).join(" · ");
}

function downloadLink(base, copy, file) {
  const filePath = base + "/" + encodeURIComponent(copy.id) + "/files/" + encodeURIComponent(file.index);
  return node("a", { class: "copy-download", href: "/v1/" + filePath, download: file.name },
    "Download " + (copy.files.length === 1 ? formatName(copy.format) : file.name));
}

async function hostedCopyPanel(club, reading, hosting) {
  const { read, hostedCopy } = reading;
  if (!hosting && !hostedCopy) return null;
  const base = readPath(club, read.id) + "/copy";
  const manager = hosting && isManager(club);
  const initial = hosting ? await api(base) : { copy: hostedCopy };
  if (!initial.copy && !initial.importing && !manager) return null;
  const view = panel();

  function schedule(state) {
    setTimeout(() => { if (view.isConnected) refresh(state); }, 2000);
  }

  async function refresh(previous, force = false) {
    try {
      const updated = await api(base);
      if (!view.isConnected) return;
      if (force || updated.importing !== previous.importing || updated.copy?.id !== previous.copy?.id ||
          updated.error !== previous.error) paint(updated);
      else if (updated.importing) schedule(updated);
    } catch (error) {
      if (view.isConnected) paint(previous, error.message);
    }
  }

  function paint(state, refreshError) {
    const { copy, importing, error } = state;
    view.replaceChildren(...[title("Club copy"),
      copy ? node("div", {},
        node("strong", {}, copy.title), quiet(copyFacts(copy)),
        readerLinks(club, read, copy),
        has("reader-positions") && node("details", {}, node("summary", {}, "How your place is kept"),
          quiet("The browser reader remembers where you are in this club copy, for you alone. If the host replaces the copy, your place starts again, because a place only fits the exact edition it was saved in."),
          quiet("Sharing progress with the club is a separate choice on this page. Reading here does not update a personal library account such as Audiobookshelf or Grimmory; the Enve app keeps those in sync from your own device.")),
        list(copy.files.map((file) => node("div", { class: "between" },
          node("div", {}, file.name, quiet(fileSize(file.bytes))), downloadLink(base, copy, file)))))
        : quiet(importing ? "The club copy will be available when the import is complete." : "Members can bring their own copies."),
      importing && node("p", { role: "status" }, copy ? "Importing a replacement copy…" : "Importing the club copy…"),
      error && manager && node("p", { role: "status" }, error),
      refreshError && [quiet(refreshError), button("Check status", () => refresh(state, true))],
      manager && !canShareCopies() && !copy && quiet("Sharing copies needs the separate “Shares copies” permission from an administrator."),
      line(
        manager && canShareCopies() && !read.closedAt && !importing && button(copy ? "Replace from a library" : "Choose from a library", () => {
          section = "Library";
          return render();
        }),
        manager && copy && !importing && button("Remove club copy", async () => {
          if (!confirm("Remove the hosted copy for this reading? Members’ saved downloads will remain on their devices.")) return;
          await api(base, "DELETE");
          await render();
        }, { class: "danger" }))].flat(Infinity).filter((child) => child != null && child !== false));
    if (importing && !refreshError) schedule(state);
  }

  paint(initial);
  return view;
}

async function readingMapPanel(club, reading) {
  const base = readPath(club, reading.read.id);
  let data;
  try {
    data = await api(base + "/map");
  } catch (error) {
    if (error.status === 401) throw error;
    return { note: error.status !== 404 && quiet("The reading map couldn’t be loaded just now, so the plain reading plan is shown instead.") };
  }
  return { view: together.readingMap(data, { member: isMember(club), manager: isManager(club),
    discuss: (step) => openThread(step.id),
    checkIn: async (step) => {
      await api(base + "/checkpoints/" + step.id + "/complete", "PUT", {});
      refocus("discuss:" + step.id);
      await render();
      toast("Checked in at " + step.label + ".");
    },
    openSession: (id) => openSession(club.id, id) }) };
}

function readingPanels(club, reading, copyPanel, map = {}) {
  const manager = isManager(club);
  const member = isMember(club);
  if (!reading) return panel(title("No book selected"), manager ?
    button("Start a reading", () => { section = "Start reading"; return render(); }, { class: "primary" }) :
    quiet("The host has not chosen a book yet."));
  const { read, progress, completions, checkpoints, sharing } = reading;
  const base = readPath(club, read.id);
  const completed = new Set(completions.filter(({ accountID }) => accountID === me.id).map(({ checkpointID }) => checkpointID));
  const share = member && !read.closedAt && [form("Share progress", async (data) => {
    const settings = sharing?.epoch ? sharing : await api(base + "/sharing", "PUT", { enabled: true, presence: false });
    await api(base + "/progress", "PUT", { epoch: settings.epoch, fraction: Number(data.get("percent")) / 100, observedAt: Date.now(), active: false });
    await render();
  }, input("My progress (%)", "percent", { type: "number", min: 0, max: 100, required: true,
    value: Math.round((progress.find(({ accountID }) => accountID === me.id)?.fraction ?? 0) * 100) })),
  sharing?.epoch && button("Stop sharing progress", async () => {
    await api(base + "/sharing", "PUT", { enabled: false, presence: false });
    await render();
  })];
  const planTools = !read.closedAt && manager && [form("Add checkpoint", async (data) => {
    const date = data.get("due");
    await api(base + "/checkpoints", "POST", { label: data.get("label"), dueAt: date ? new Date(date + "T23:59:00").getTime() : null });
    await render();
  }, input("Checkpoint", "label", { maxlength: 100, required: true, "data-focus": "add-checkpoint" }), input("Due date", "due", { type: "date" })),
  has("plan-templates") && line(button("Set dates or reuse a plan", () => { section = "Plans"; return render(); }))];
  const positionPanel = map.view ?
    (share ? panel(title("Share your progress"), quiet("Optional. A percentage you share appears on the map for the club. Check-ins are separate."), share) : !member && panel(observerNote())) :
    panel(title("Reading together"), list(club.members.map((entry) => {
      const position = progress.find(({ accountID }) => accountID === entry.id);
      const checked = checkpoints.filter(({ id }) => completions.some((record) => record.accountID === entry.id && record.checkpointID === id)).at(-1);
      const percentage = position && Math.round(position.fraction * 100);
      return node("div", {}, node("strong", {}, entry.name),
        position && node("div", {}, node("progress", { value: percentage, max: 100, "aria-label": entry.name + " reading progress" }), " " + percentage + "%"),
        quiet(position?.activeUntil > Date.now() ? "Reading now" : checked?.label ?? (position ? "Sharing progress" : "No shared progress")));
    })), share, !member && observerNote());
  const readingPlan = map.view ? planTools && panel(title("Plan the checkpoints"), planTools) :
    panel(title("Reading plan"), checkpoints.length ? list(checkpoints.map((step) => node("div", {},
      node("strong", {}, step.label), step.dueAt && quiet("Due " + dateTime(step.dueAt)), line(
        button("Discuss " + step.label, () => openThread(step.id)),
        member && !read.closedAt && !completed.has(step.id) && button("Check in at " + step.label, async () => {
          await api(base + "/checkpoints/" + step.id + "/complete", "PUT", {});
          await render();
        }), completed.has(step.id) && node("span", { class: "quiet" }, "Completed"))))) : quiet("There are no checkpoints for this reading."),
    planTools);
  const tools = [readingPlan, positionPanel].filter(Boolean);
  return node("div", { class: "stack" },
    panel(node("div", { class: "between" },
      node("div", {}, node("span", { class: "eyebrow" }, read.closedAt ? "Past reading" : "Now reading"), title(read.title), read.author && quiet(read.author)),
      line(member && has("journal") && button("Write in my journal", () => {
        journal.startEntry({ read: { id: read.id, title: read.title, clubID: club.id, clubName: club.name } });
        return go("Journal");
      }), manager && button("Start another reading", () => { section = "Start reading"; return render(); })))),
    copyPanel, map.note, map.view,
    tools.length === 2 ? node("div", { class: "pair" }, tools) : tools);
}

function discussionPrompt(path, prompt, canEdit) {
  if (!prompt && !canEdit) return null;
  return node("section", { class: "discussion-prompt" },
    node("h3", {}, "Pinned prompt"),
    prompt && node("p", { class: "pre" }, prompt.body),
    canEdit && node("details", {},
      node("summary", {}, prompt ? "Edit prompt" : "Add prompt"),
      form("Save prompt", async (data) => {
        await api(path + "/prompt", "PUT", { body: data.get("body") });
        await render();
      }, area("Discussion prompt", "body", prompt?.body, { required: true, maxlength: 1000 }))),
    canEdit && prompt && button("Remove prompt", async () => {
      if (!confirm("Remove the pinned discussion prompt?")) return;
      await api(path + "/prompt", "DELETE");
      await render();
    }, { class: "danger" }));
}

function editPostForm(base, post) {
  return form("Save changes", async (data) => {
    await api(base + "/posts/" + post.id, "PATCH", {
      body: data.get("body"), passage: data.get("passage") || null, passageChapter: data.get("chapter") || null,
      isSpoiler: Boolean(data.get("spoiler")),
    });
    editingPost = undefined;
    await render();
  }, area("Message", "body", post.body, { maxlength: 3000 }),
  area("Passage", "passage", post.passage ?? "", { maxlength: 600 }),
  input("Passage chapter", "chapter", { value: post.passageChapter ?? "", maxlength: 120 }),
  input("Mark as spoiler", "spoiler", { type: "checkbox", checked: post.isSpoiler }),
  button("Cancel edit", () => { editingPost = undefined; return render(); }));
}

function reportPostForm(base, post) {
  return form("Send report", async (data) => {
    await api(base + "/posts/" + post.id + "/report", "POST", { reason: data.get("reason") });
    reportingPost = undefined;
    toast("Report sent to the club host.");
    await render();
  }, area("Why are you reporting this post?", "reason", "", { required: true, maxlength: 400 }),
  button("Cancel report", () => { reportingPost = undefined; return render(); }));
}

function discussionPost(club, base, post, archived, reveals) {
  const own = post.authorID === me.id;
  const member = isMember(club);
  const manager = isManager(club);
  const article = node("article", {},
    node("strong", {}, post.authorName), quiet(day(post.createdAt) + (post.editedAt ? " · Edited " + day(post.editedAt) : "")),
    post.concealed ?
      line(node("span", { class: "quiet" }, "Spoiler hidden."),
        button("Reveal spoiler", () => { reveals.add(post.id); return render(); })) :
      own && editingPost === post.id ? editPostForm(base, post) :
      [
        post.isSpoiler && line(node("span", { class: "quiet" }, "Contains spoilers"),
          reveals.has(post.id) && button("Hide spoiler", () => {
            reveals.delete(post.id);
            const { id, authorName, createdAt, editedAt } = post;
            article.replaceWith(discussionPost(club, base, { id, authorName, createdAt, editedAt, concealed: true }, archived, reveals));
            return render();
          })),
        post.body && node("p", { class: "pre" }, post.body),
        post.passage && node("blockquote", { class: "pre" }, post.passage, post.passageChapter && quiet(post.passageChapter)),
        line(["\u2764\ufe0f", "\ud83d\ude02", "\ud83d\ude2e", "\ud83d\udc4f", "\ud83d\udcda"].map((emoji) => {
          const reactions = post.reactions.filter((reaction) => reaction.emoji === emoji);
          const enabled = reactions.some(({ accountID }) => accountID === me.id);
          return button(emoji + (reactions.length ? " " + reactions.length : ""), async () => {
            await api(base + "/posts/" + post.id + "/reaction", "PUT", { emoji, enabled: !enabled });
            await render();
          }, { "aria-pressed": String(enabled), "aria-label": "React " + emoji, disabled: !member });
        }), member && !archived && button("Reply to " + post.authorName, () => {
          reply = post.id;
          return render();
        }),
        own && member && !archived && button("Edit", () => { editingPost = post.id; reportingPost = undefined; return render(); },
          { "aria-label": "Edit your post from " + day(post.createdAt) }),
        own && member && button("Delete", async () => {
          if (!confirm("Delete your post? Replies to it stay in the discussion.")) return;
          await api(base + "/posts/" + post.id, "DELETE");
          await render();
        }, { class: "danger", "aria-label": "Delete your post from " + day(post.createdAt) }),
        !own && manager && button("Remove post", async () => {
          if (!confirm("Remove this post by " + post.authorName + "? This moderation action cannot be undone.")) return;
          await api(base + "/posts/" + post.id, "DELETE");
          await render();
        }, { class: "danger", "aria-label": "Remove the post by " + post.authorName }),
        !own && member && reportingPost !== post.id && button("Report", () => { reportingPost = post.id; editingPost = undefined; return render(); },
          { "aria-label": "Report the post by " + post.authorName })),
        !own && member && reportingPost === post.id && reportPostForm(base, post),
      ]);
  return article;
}

async function discussion(club, reading) {
  if (!reading) return panel(title(feedDiscussion ? "This reading is no longer available." : "Choose a reading to start a discussion"));
  const step = reading.checkpoints.find(({ id }) => id === thread);
  if (feedDiscussion && thread !== "general" && !step) return panel(title("This discussion is no longer available."));
  const base = readPath(club, reading.read.id);
  const path = base + "/threads/" + thread;
  if (discussionPath !== path) {
    resetDiscussion();
    discussionPath = path;
  }
  const member = isMember(club);
  const tabs = line(["general", ...reading.checkpoints.map(({ id }) => id)].map((id) =>
    button(id === "general" ? "General discussion" : reading.checkpoints.find((entry) => entry.id === id).label,
      () => openThread(id), { "aria-pressed": String(thread === id) })));
  if (step && !revealThread && !reading.completions.some(({ accountID, checkpointID }) =>
    accountID === me.id && checkpointID === step.id)) {
    return panel(title("Discussion"), tabs, quiet("Check in at this checkpoint or reveal the discussion when you’re ready for spoilers."),
      button("Reveal discussion", () => { revealThread = true; return render(); }, { class: "primary" }));
  }
  const reveals = revealedPosts;
  const focus = feedDiscussion?.postID;
  const { posts: page, archived, discussionTools, prompt, focusedPost } =
    await api(path + (focus ? "?" + new URLSearchParams({ focus }) : ""));
  const posts = focusedPost ? [focusedPost, ...page.filter(({ id }) => id !== focusedPost.id)] : page;
  const currentIDs = new Set(posts.map(({ id }) => id));
  for (const id of reveals) {
    if (!currentIDs.has(id)) reveals.delete(id);
  }
  const visiblePosts = (await Promise.all(posts.map(async (post) => {
    if (!post.concealed || !reveals.has(post.id)) return post;
    try {
      return await api(base + "/posts/" + post.id);
    } catch (error) {
      reveals.delete(post.id);
      if (error.status === 404 || error.status === 403) return null;
      throw error;
    }
  }))).filter(Boolean);
  const currentReply = visiblePosts.find((post) => post.id === reply && !post.concealed);
  if (reveals === revealedPosts) reply = currentReply?.id;
  if (!currentIDs.has(editingPost)) editingPost = undefined;
  if (!currentIDs.has(reportingPost)) reportingPost = undefined;
  const target = focus && visiblePosts.find(({ id }) => id === focus);
  const otherPosts = visiblePosts.filter(({ id }) => id !== focus);
  return node("section", { class: "panel", "data-discussion": true }, title(step?.label ?? "Discussion"), tabs,
    focus && (target ? node("section", { class: "discussion-prompt" },
      node("h3", {}, "From Club Feed"), discussionPost(club, base, target, archived, reveals)) :
      quiet("This post is no longer available.")),
    discussionTools && discussionPrompt(path, prompt, !archived && isManager(club)),
    otherPosts.length ? list(otherPosts.map((post) => discussionPost(club, base, post, archived, reveals))) :
      !target && quiet("No posts yet."),
    !member && observerNote(),
    member && !archived && form("Post", async (data) => {
      await api(path, "POST", {
        body: data.get("body"), passage: data.get("passage"), parentID: currentReply?.id,
        ...(discussionTools ? { isSpoiler: Boolean(currentReply?.isSpoiler || data.get("spoiler")) } : {}),
      });
      reply = undefined;
      await render();
    }, currentReply && line(node("span", {}, "Replying to " + currentReply.authorName), button("Cancel reply", () => { reply = undefined; return render(); })),
    area("Message", "body", "", { maxlength: 3000 }),
    discussionTools && (currentReply?.isSpoiler ? quiet("This reply will be hidden as a spoiler.") :
      input("Mark as spoiler", "spoiler", { type: "checkbox" })),
    node("details", {}, node("summary", {}, "Add a short passage"), area("Passage", "passage", "", { maxlength: 600 }))));
}

async function notes(club, reading) {
  const personal = !club;
  if (!personal && !reading) return panel(title("Choose a reading to take notes"));
  const base = personal ? "me/notes" : readPath(club, reading.read.id) + "/notes";
  const params = new URLSearchParams();
  if (!personal && revealNotes) params.set("revealSpoilers", "true");
  if (notePage) params.set("before", notePage);
  const data = await api(base + (params.size ? "?" + params : ""));
  const edit = noteToEdit;
  const canWrite = !personal && isMember(club);
  return node("div", { class: "stack" },
    canWrite && panel(title(edit ? "Edit note" : "New note"), form(edit ? "Save note" : "Add note", async (fields) => {
      await api(base + (edit ? "/" + edit.id : ""), edit ? "PATCH" : "POST", {
        body: fields.get("body"), visibility: fields.get("visibility"), checkpointID: fields.get("checkpoint") || null,
      });
      noteToEdit = undefined;
      notePage = undefined;
      await render();
    }, area("Note", "body", edit?.body, { required: true, maxlength: 3000 }),
    choices("Visibility", "visibility", [["private", "Only me"], ["club", "Share with this club"]], edit?.visibility ?? "private"),
    choices("Checkpoint", "checkpoint", [["", "General"], ...reading.checkpoints.map(({ id, label }) => [id, label])], edit?.checkpointID ?? ""),
    edit && button("Cancel edit", () => { noteToEdit = undefined; return render(); }))),
    !personal && !canWrite && panel(title("Notes"), observerNote()),
    panel(node("div", { class: "between" }, title(personal ? "My notes" : "Reading notes"),
      !personal && button(revealNotes ? "Hide spoilers" : "Reveal shared spoilers", () => {
        revealNotes = !revealNotes; notePage = undefined; return render();
      }, { "aria-pressed": revealNotes })),
    data.notes.length ? list(data.notes.map((note) => {
      const own = note.authorID === me.id;
      const checkpoint = reading?.checkpoints.find(({ id }) => id === note.checkpointID);
      return node("article", {}, node("strong", {}, personal ? note.bookTitle : note.authorName),
        quiet([note.visibility === "private" ? "Only me" : "Shared with the club", checkpoint?.label, day(note.updatedAt)].filter(Boolean).join(" · ")),
        node("p", { class: "pre" }, note.body), own && line(
          canWrite && button("Edit note", () => { noteToEdit = note; return render(); }),
          button("Delete note", async () => {
            if (!confirm("Delete this note?")) return;
            await api(base + "/" + note.id, "DELETE");
            await render();
          }, { class: "danger" })));
    })) : quiet(personal ? "Your notes will appear here." : "No notes are visible for this reading."),
    line(notePage && button("Newest notes", () => { notePage = undefined; return render(); }),
      data.before && button("Older notes", () => { notePage = data.before; return render(); }))));
}

async function catalog(club, hosting) {
  const base = clubPath(club.id) + "/catalog";
  const { sources } = await api(base);
  if (!sources.length) {
    return panel(title("Library"), quiet(me.role === "admin" ?
      "No libraries are configured on this instance. The operator adds them in the server configuration." :
      "No libraries have been granted to your profile. An administrator grants hosts access to each library."));
  }
  if (!sources.some(({ id }) => id === sourceID)) sourceID = sources[0].id;
  const params = new URLSearchParams();
  if (catalogQuery) params.set("q", catalogQuery);
  if (catalogCursor) params.set("cursor", catalogCursor);
  const source = sourceID;
  const page = await api(base + "/" + source + (params.size ? "?" + params : ""));
  const member = isMember(club);
  const currentRead = club.reads.find(({ closedAt }) => closedAt == null);
  // The library decides the pages; the format choice only narrows the page it returned.
  const matchesFormat = (book) => !catalogFormat || book.format === catalogFormat || book.shareableFormats?.includes(catalogFormat);
  const shown = page.publications.filter(matchesFormat);
  const formats = node("div", { class: "filters", role: "group", "aria-label": "Format" }, [["", "All formats"], ["ebook", "Ebooks"], ["audiobook", "Audiobooks"]].map(([value, text]) =>
    button(text, () => { catalogFormat = value; return render(); }, { "aria-pressed": String(catalogFormat === value) })));
  return panel(title("Library"),
    quiet(me.role === "admin" ? "Administrators can browse every configured library." : "You can browse the libraries an administrator granted to your profile."),
    line(sources.map((entry) => button(entry.name, () => {
      sourceID = entry.id; catalogCursor = undefined; catalogFormat = ""; return render();
    }, { "aria-pressed": entry.id === sourceID }))),
    form("Search", (data) => {
      catalogQuery = data.get("q").trim(); catalogCursor = undefined; return render();
    }, input("Search titles and authors", "q", { value: catalogQuery, maxlength: 120, type: "search" })),
    catalogQuery && line(node("span", { role: "status" }, "Results from this library for “" + catalogQuery + "”"),
      button("Clear search", () => { catalogQuery = ""; catalogCursor = undefined; return render(); })),
    page.navigation.length > 0 && line(page.navigation.map(({ title: text, cursor }) => button(text, () => { catalogCursor = cursor; return render(); }))),
    page.publications.length > 0 && formats,
    catalogFormat && page.publications.length > 0 && quiet("Showing " + shown.length + " of the " + page.publications.length + " titles on this page. Other pages may hold more."),
    shown.length ? list(shown.map((book) => {
      const formats = hosting && canShareCopies() ? book.shareableFormats ?? [] : [];
      const hostActions = currentRead && formats.map((format) => button(
        "Share " + formatName(format) + " for current reading", async () => {
          if (!confirm("Share the " + formatName(format) + " “" + book.title + "” with members reading “" + currentRead.title + "”?")) return;
          await hostCopy(club, currentRead.id, source, book, format);
          readID = currentRead.id;
          section = "Reading";
          resetRead();
          await render();
        }, { "aria-label": "Share " + book.title + " as an " + formatName(format) + " for the current reading" }));
      return node("div", { class: "between" },
        node("div", {}, node("strong", {}, book.title),
          quiet([book.author, book.series, book.format === "unknown" ? null : book.format].filter(Boolean).join(" · "))),
        line(member && button("Nominate " + book.title, async () => {
          await api(clubPath(club.id) + "/nominations", "POST", { name: book.title, author: book.author });
          toast("Nomination added.");
        }), button("Read " + book.title + " next", () => {
          startDraft = { ...book, sourceID: source, shareableFormats: formats };
          section = "Start reading";
          return render();
        }), hostActions));
    })) :
      !page.navigation.length && quiet(page.publications.length ? "Nothing on this page is in that format." : catalogQuery ? "This library returned no matches." : "No books on this page."),
    line(catalogCursor && button("Library home", () => { catalogCursor = undefined; return render(); }),
      page.nextCursor && button("Next page", () => { catalogCursor = page.nextCursor; return render(); })));
}

function invitePanel(club) {
  const base = clubPath(club.id) + "/invite";
  const details = node("div", { class: "stack" });
  return panel(title("Invite members"),
    quiet("A club invitation brings someone into this club. Each club has one active invitation; generating a new one replaces it and stops earlier links."),
    button("Generate invitation", async () => {
      const response = await api(base, "POST");
      details.replaceChildren(node("div", { class: "stack" }, onboarding.clubInvitationDetails(response, {
        registration: discovery.registration, admin: me.role === "admin" && has("welcome-invitations"),
        revoke: async () => {
          await api(base, "DELETE");
          details.replaceChildren();
          toast("Invitation revoked.");
        },
      })));
    }, { "data-focus": "invite" }), details);
}

function membersScreen(club) {
  const manager = isManager(club);
  const member = isMember(club);
  const owner = club.members.find(({ id }) => id === club.ownerID);
  const eligible = club.members.filter(({ id, role, disabled }) => id !== club.ownerID && !disabled && (role === "host" || role === "admin"));
  const roster = panel(title("Members"),
    quiet("Club host is a role within this club. Host and Administrator badges describe the account's level on this instance."),
    list(club.members.map((entry) => node("div", { class: "between" },
      node("div", {}, node("strong", {}, entry.name + (entry.id === me.id ? " (you)" : "")),
        node("div", {}, entry.id === club.ownerID && badge("Club host"), entry.role !== "member" && badge(roleName(entry.role) + " account"),
          entry.disabled && badge("Disabled"))),
      manager && entry.id !== club.ownerID && entry.id !== me.id && button("Remove", async () => {
        if (!confirm("Remove " + entry.name + " from " + club.name + "? Their shared progress for this club is cleared.")) return;
        await api(clubPath(club.id) + "/members/" + entry.id, "DELETE");
        await render();
      }, { class: "danger", "aria-label": "Remove " + entry.name + " from the club" })))),
    !owner && quiet("The current host is no longer an active member of this club."));
  const transfer = manager && panel(title("Pass hosting"),
    quiet("Hosting can pass to an active member whose account is a host or administrator. Members cannot be promoted from here."),
    eligible.length ? form("Make this member the host", async (data) => {
      const next = eligible.find(({ id }) => id === data.get("member"));
      if (!confirm("Make " + next.name + " the host of " + club.name + "?")) return;
      await api(clubPath(club.id) + "/host", "PUT", { memberID: next.id });
      await reloadClubs();
    }, choices("New host", "member", eligible.map(({ id, name }) => [id, name]), eligible[0].id)) :
      quiet(me.role === "admin" ?
        "No member of this club can take over hosting. Assign any host or administrator from the Admin screen's All clubs list." :
        "No other member of this club can take over hosting yet. Invite a host or administrator first."));
  const participation = me.role === "admin" && !member && panel(title("Administrator view"),
    quiet("You manage this club without being a member. To read along, post or vote, join with a club invitation like any other member."));
  const leave = member && club.ownerID !== me.id && panel(title("Leave this club"),
    quiet("Your notes stay private to you. Shared progress for this club is cleared."),
    button("Leave " + club.name, async () => {
      if (!confirm("Leave " + club.name + "?")) return;
      await api(clubPath(club.id) + "/leave", "POST", {});
      observed = undefined;
      clubID = undefined;
      await reloadClubs();
    }, { class: "danger" }));
  const remove = manager && panel(title("Delete club"),
    quiet("Deletes the club, its readings, discussions and shared copies for every member. Private notes remain with their authors."),
    button("Delete " + club.name, async () => {
      if (!confirm("Delete “" + club.name + "” for everyone? This cannot be undone.")) return;
      await api(clubPath(club.id), "DELETE");
      observed = undefined;
      clubID = undefined;
      await reloadClubs();
    }, { class: "danger" }));
  return node("div", { class: "stack" }, roster, manager && invitePanel(club), transfer, participation, leave, remove);
}

async function reportsScreen(club) {
  const reports = await api(clubPath(club.id) + "/reports");
  const resolve = (report, removePost) => button(removePost ? "Remove post" : "Keep post", async () => {
    if (removePost && !confirm("Remove the reported post by " + (report.authorName ?? "an unknown member") + "?")) return;
    await api(clubPath(club.id) + "/reports/" + report.id, "POST", { removePost });
    await render();
  }, { class: removePost ? "danger" : undefined, "aria-label": (removePost ? "Remove the post reported by " : "Keep the post reported by ") + report.reporterName });
  const discussionReports = panel(title("Discussion posts"),
    quiet("Members report posts they find inappropriate. Keeping a post resolves the report; removing it deletes the post for everyone."),
    reports.length ? list(reports.map((report) => {
      const gone = report.authorID == null;
      const content = gone ? quiet("The reported post has already been removed.") :
        report.isSpoiler ? node("details", {}, node("summary", {}, "Show the reported post (marked as a spoiler)"),
          report.body && node("p", { class: "pre" }, report.body),
          report.passage && node("blockquote", { class: "pre" }, report.passage)) :
          [report.body && node("p", { class: "pre" }, report.body), report.passage && node("blockquote", { class: "pre" }, report.passage)];
      return node("article", { class: "report" },
        node("strong", {}, "Reported by " + report.reporterName), quiet([day(report.createdAt), report.readTitle, !gone && "Post by " + report.authorName].filter(Boolean).join(" · ")),
        node("p", { class: "pre" }, "Reason: " + report.reason),
        content,
        line(resolve(report, false), !gone && resolve(report, true)));
    })) : quiet("No open reports."));
  return node("div", { class: "stack" }, discussionReports,
    has("reading-moments") && await momentReportsPanel(club),
    has("social-feed") && await socialReportsPanel((report) => report.post == null || report.post.clubID === club.id, "Community posts in this club"));
}

async function momentReportsPanel(club) {
  const reports = await api(clubPath(club.id) + "/moment-reports");
  const resolve = (report, removeMoment) => button(removeMoment ? "Remove moment" : "Keep moment", async () => {
    if (removeMoment && !confirm("Remove the reported moment by " + (report.moment?.authorName ?? "an unknown member") + "?")) return;
    await api(clubPath(club.id) + "/moment-reports/" + report.id, "POST", { removeMoment });
    await render();
  }, { class: removeMoment ? "danger" : undefined, "aria-label": (removeMoment ? "Remove the moment reported by " : "Keep the moment reported by ") + (report.reporterName ?? "a former member") });
  return panel(title("Reading moments"),
    quiet("Reviewing a report shows the moment’s text even when it is gated as a spoiler or prediction."),
    reports.length ? list(reports.map((report) => node("article", { class: "report" },
      node("strong", {}, "Reported by " + (report.reporterName ?? "a former member")),
      quiet([day(report.createdAt), report.moment?.readTitle, report.moment && momentKindNames[report.moment.kind] + " by " + report.moment.authorName, report.moment?.gate !== "none" && report.moment && "gated as " + report.moment.gate].filter(Boolean).join(" · ")),
      node("p", { class: "pre" }, "Reason: " + report.reason),
      report.moment ? node("details", {}, node("summary", {}, "Show the reported moment"), report.moment.quote && node("blockquote", { class: "pre" }, report.moment.quote), node("p", { class: "pre" }, report.moment.body)) :
        quiet("The reported moment has already been removed."),
      line(resolve(report, false), report.moment && resolve(report, true))))) : quiet("No open reports."));
}

async function socialReportsPanel(include, heading) {
  let reports;
  try {
    ({ reports } = await api("social/reports"));
  } catch (error) {
    if (error.status === 403) return null;
    throw error;
  }
  const shown = reports.filter(include);
  const resolve = (report, removePost) => button(removePost ? "Remove post" : "Keep post", async () => {
    if (removePost && !confirm("Remove the reported post by " + (report.post?.author.name ?? "an unknown member") + "?")) return;
    await api("social/reports/" + report.id, "POST", { removePost });
    await render();
  }, { class: removePost ? "danger" : undefined, "aria-label": (removePost ? "Remove the post reported by " : "Keep the post reported by ") + (report.reporter?.name ?? "a former member") });
  return panel(title(heading),
    shown.length ? list(shown.map((report) => node("article", { class: "report" },
      node("strong", {}, "Reported by " + (report.reporter?.name ?? "a former member")),
      quiet([day(report.createdAt), report.post && kindNames[report.post.kind] + " by " + report.post.author.name, report.post && (report.post.clubName ?? audienceNames[report.post.audience])].filter(Boolean).join(" · ")),
      node("p", { class: "pre" }, "Reason: " + report.reason),
      report.post ? (report.post.isSpoiler ? node("details", {}, node("summary", {}, "Show the reported post (marked as a spoiler)"), node("p", { class: "pre" }, report.post.body)) : node("p", { class: "pre" }, report.post.body)) :
        quiet("The reported post has already been removed."),
      line(resolve(report, false), report.post && resolve(report, true))))) : quiet("No open reports."));
}

function swatchChoices(name, keys, selected) {
  return node("div", { class: "swatches", role: "radiogroup", "aria-label": "Colour" }, keys.map((key) => node("label", { class: "tone-" + key },
    node("input", { type: "radio", name, value: key, checked: key === selected }), node("span", { class: "swatch", "aria-hidden": "true" }), paletteNames[key])));
}

function iconChoices(name, keys, selected, person) {
  return node("div", { class: "swatches", role: "radiogroup", "aria-label": "Icon" }, keys.map((key) => node("label", {},
    node("input", { type: "radio", name, value: key, checked: key === selected }),
    node("span", { class: "avatar small tone-" + (person?.avatar?.palette ?? "slate"), "aria-hidden": "true" }, glyphs[key] ? node("span", { class: "glyph" }, glyphs[key]) : initials(person?.name ?? me.name)),
    iconNames[key])));
}

function profileSettings() {
  const profile = myProfile;
  return node("div", { class: "stack" },
    panel(node("div", { class: "person" }, avatar(profile, "large"), node("div", {}, title("How you appear"),
      quiet("Your name, username, avatar, bio and genres are visible to anyone on this instance who can reach your profile. Your password and recovery key stay private."))),
    form("Save profile", async (data) => {
      const genres = data.get("genres").split(",").map((genre) => genre.trim()).filter(Boolean).slice(0, 8);
      myProfile = await api("me/profile", "PATCH", {
        name: data.get("name"), bio: data.get("bio").trim() || null, genres,
        avatar: { icon: data.get("icon"), palette: data.get("palette") },
        discoverable: Boolean(data.get("discoverable")), approveFollows: Boolean(data.get("approve")),
      });
      me = await api("me");
      toast("Profile saved.");
      await render();
    }, input("Display name", "name", { value: profile.name, maxlength: 36, required: true, autocomplete: "nickname" }),
    area("Bio", "bio", profile.bio ?? "", { maxlength: 300 }),
    input("Favourite genres, separated by commas (up to 8)", "genres", { value: profile.genres.join(", "), maxlength: 260 }),
    group("Avatar colour", swatchChoices("palette", palettes, profile.avatar.palette)),
    group("Avatar icon", iconChoices("icon", avatarIcons, profile.avatar.icon, profile)),
    input("Let people find me in search", "discoverable", { type: "checkbox", checked: profile.discoverable }),
    input("Approve new followers before they can see followers-only posts", "approve", { type: "checkbox", checked: profile.approveFollows })),
    profile.requests > 0 && quiet(count(profile.requests, "person is", "people are") + " waiting for your approval under People.")));
}

async function privacySettings() {
  const { blocked } = await api("me/blocks");
  return node("div", { class: "stack" },
    panel(title("Blocked people"), quiet("Blocking hides you from each other everywhere on this instance and ends any follows between you. Unblocking does not restore them."),
      blocked.length ? list(blocked.map((person) => node("div", { class: "between" }, personRow(person),
        button("Unblock", async () => { await api("blocks/" + person.id, "DELETE"); await render(); }, { "aria-label": "Unblock " + person.name })))) :
        quiet("You haven’t blocked anyone. Block someone from their profile.")),
    panel(title("What others can see"), list([
      node("div", {}, node("strong", {}, "Shelves"), quiet("Private by default. Each entry chooses its own audience from its book page.")),
      node("div", {}, node("strong", {}, "Posts"), quiet("Each post chooses its audience. You can narrow an audience later, never widen it.")),
      node("div", {}, node("strong", {}, "Clubs"), quiet("Club membership is never shown on your profile. Following you does not grant access to your clubs.")),
      node("div", {}, node("strong", {}, "Followers"), quiet("Only you see who follows you and whom you follow.")),
      has("journal") && node("div", {}, node("strong", {}, "Journal, goals and year in review"), quiet("Shown only to you on this website and its API. Hosts and administrators cannot open them.")),
      has("reader-positions") && node("div", {}, node("strong", {}, "Your place in a club copy"), quiet("Saved for you alone so the browser reader can resume. It becomes club progress only if you turn on sharing for that reading.")),
      node("div", {}, node("strong", {}, "The server itself"), quiet("Whoever operates this instance can read its database and backups, including private notes, journals and saved places. Privacy here means what the website and API show to other people.")),
    ].filter(Boolean))));
}

async function notificationSettings() {
  const settings = await api("me/notifications/settings");
  const toggle = (key, text) => {
    const field = input(text, key, { type: "checkbox", checked: settings[key] });
    field.querySelector("input").addEventListener("change", (event) => perform(event.target, async () => {
      try { await api("me/notifications/settings", "PATCH", { [key]: event.target.checked }); }
      catch (error) { await render(); throw error; }
    }));
    return field;
  };
  const muted = new Set(settings.mutedClubs.map(({ id }) => id));
  return node("div", { class: "stack" },
    panel(title("What to notify me about"), node("div", { class: "stack" },
      toggle("replies", "Replies and comments on my posts"), toggle("mentions", "Mentions of @" + (me.username ?? "me")),
      toggle("follows", "Follow requests and accepted follows"), toggle("clubs", "Club activity: new reads, polls, sessions and moments"))),
    has("reminders") && await planning.reminderPanel(),
    panel(title("Muted clubs"), quiet("Muting a club stops every notification tied to it, including replies and mentions on posts shared to that club."),
      clubs.length ? list(clubs.map((club) => node("div", { class: "between" }, node("strong", {}, club.name),
        button(muted.has(club.id) ? "Unmute" : "Mute", async () => {
          await api("me/notifications/mutes/" + club.id, muted.has(club.id) ? "DELETE" : "PUT");
          await render();
        }, { "aria-pressed": String(muted.has(club.id)), "aria-label": (muted.has(club.id) ? "Unmute " : "Mute ") + club.name })))) : quiet("You aren’t in any clubs.")));
}

async function settingsScreen() {
  const tabs = [has("social-profiles") && ["profile", "Profile"], has("social-profiles") && ["privacy", "Privacy"], has("notifications") && ["notifications", "Notifications"], ["account", "Account"]].filter(Boolean);
  if (!tabs.some(([key]) => key === settingsTab)) settingsTab = tabs[0][0];
  if (settingsTab === "profile") await loadProfile();
  const nav = node("nav", { class: "filters", "aria-label": "Settings sections" }, tabs.map(([key, text]) =>
    button(text, () => { settingsTab = key; return render(); }, { "aria-current": settingsTab === key ? "page" : undefined })));
  const body = settingsTab === "profile" ? profileSettings() : settingsTab === "privacy" ? await privacySettings() :
    settingsTab === "notifications" ? await notificationSettings() : accountSettings();
  return node("div", { class: "stack" },
    node("header", {}, node("span", { class: "eyebrow" }, "Settings"), node("h1", {}, me.name),
      quiet([me.username && "Username: " + me.username, roleName(me.role), canShareCopies() && "Shares copies"].filter(Boolean).join(" · "))),
    nav, body);
}

function accountSettings() {
  const current = () => me.hasPassword && passwordField("Current password", "current", "current-password");
  const proof = (data) => me.hasPassword ? { currentPassword: data.get("current") } : undefined;
  const passwordPanel = me.hasPassword ?
    panel(title("Change password"), form("Change password", async (data) => {
      await api("me/password", "PUT", { currentPassword: data.get("current"), password: data.get("password") });
      toast("Password changed. Other devices were signed out.");
    }, current(), passwordField("New password", "password", "new-password"))) :
    panel(title("Password sign-in"),
      quiet("This profile signs in with a recovery key only. To add a username and password, sign out and restore the profile with your recovery key, then set a password."));
  const recoveryPanel = panel(title("Recovery key"),
    quiet("A recovery key restores your profile if you forget the password. Creating a new one retires the old key and signs out other devices."),
    form("Create a new recovery key", async (data) => {
      const result = await api("me/recovery", "POST", proof(data));
      recoveryKey = result.recoveryKey;
      await render();
    }, current()));
  const devicesPanel = panel(title("Devices"), quiet("Sign out every other browser and app that uses this profile."),
    button("Sign out other devices", async () => {
      await api("me/sessions", "DELETE");
      toast("Other devices were signed out.");
    }));
  const deletePanel = panel(title("Delete profile"),
    quiet("Removes your profile, notes and votes. Clubs you host pass to their earliest member who is a host or administrator, otherwise to an administrator; a club nobody can take is deleted."),
    form("Delete my profile", async (data) => {
      if (!confirm("Delete your profile? This cannot be undone.")) return;
      await api("me", "DELETE", proof(data));
      signedOut();
      await render();
    }, current()));
  return node("div", { class: "stack" }, passwordPanel, recoveryPanel, devicesPanel, deletePanel);
}

async function openObservedClub(club) {
  if (!clubs.some(({ id }) => id === club.id)) observed = { id: club.id, name: club.name };
  selectClub(club.id);
  await render();
  window.scrollTo(0, 0);
}

function accountRow(account, catalogs) {
  const self = account.id === me.id;
  const change = async (patch) => {
    await api("admin/accounts/" + account.id, "PATCH", patch);
    if (self) me = await api("me");
    await render();
  };
  const roleSelect = choices("Role", "role", [["member", "Member"], ["host", "Host"], ["admin", "Administrator"]], account.role,
    { disabled: self, class: "inline", "aria-label": "Role for " + account.name });
  roleSelect.querySelector("select").addEventListener("change", (event) => {
    const role = event.target.value;
    const confirmation = role === "admin" ? "Make " + account.name + " an administrator of this instance?" :
      account.role === "admin" ? "Remove administrator access from " + account.name + "?" : null;
    perform(event.target, async () => {
      if (confirmation && !confirm(confirmation)) {
        await render();
        return;
      }
      try {
        await change({ role });
      } catch (error) {
        await render();
        throw error;
      }
    });
  });
  const granted = catalogs.filter(({ grantedTo }) => grantedTo.includes(account.id)).length;
  const libraries = account.role === "admin" ? "Browses every library" : account.role === "host" ?
    (catalogs.length ? granted + " of " + catalogs.length + (catalogs.length === 1 ? " library" : " libraries") : "No libraries configured") : "No library access";
  return node("div", { class: "between" },
    node("div", {}, node("strong", {}, account.name + (self ? " (you)" : "")),
      node("div", {}, badge(roleName(account.role)), account.canHost && badge("Shares copies"), account.disabledAt && badge("Disabled"),
        !account.hasPassword && badge("Recovery key only")),
      quiet([account.username ? "Username: " + account.username : "No username", account.ownedClubs > 0 && "Hosts " + account.ownedClubs + (account.ownedClubs === 1 ? " club" : " clubs"),
        "Library browsing: " + libraries].filter(Boolean).join(" · "))),
    line(roleSelect,
      button(account.canHost ? "Stop sharing copies" : "Allow sharing copies", () => change({ canHost: !account.canHost }),
        { "aria-label": (account.canHost ? "Stop sharing copies" : "Allow sharing copies") + " for " + account.name }),
      !self && button(account.disabledAt ? "Enable account" : "Disable account", async () => {
        if (!account.disabledAt && !confirm("Disable " + account.name + "? They will be signed out everywhere until re-enabled.")) return;
        await change({ disabled: !account.disabledAt });
      }, { "aria-label": (account.disabledAt ? "Enable" : "Disable") + " the account " + account.name })));
}

function grantsPanel(data) {
  const hosts = data.accounts.filter(({ role }) => role === "host");
  return panel(title("Library browsing grants"),
    quiet("Libraries are connected in the server configuration by the operator; addresses and credentials never appear here. Grant a host permission to browse a library's titles. Sharing a copy into a club also needs the separate “Shares copies” permission. Administrators browse every library, and members never see libraries."),
    data.catalogs.length ? list(data.catalogs.map((catalog) => node("div", {},
      node("strong", {}, catalog.name), quiet(catalog.type + " · " + catalog.grantedTo.length + (catalog.grantedTo.length === 1 ? " host granted" : " hosts granted")),
      hosts.length ? node("div", { class: "checks" }, hosts.map((host) => {
        const field = input(host.name, "grant-" + catalog.id, { type: "checkbox", checked: catalog.grantedTo.includes(host.id), value: host.id });
        field.querySelector("input").addEventListener("change", (event) => perform(event.target, async () => {
          try {
            await api("admin/catalogs/" + encodeURIComponent(catalog.id) + "/grants/" + host.id, event.target.checked ? "PUT" : "DELETE");
          } catch (error) {
            await render();
            throw error;
          }
          await render();
        }));
        return field;
      })) : quiet("Make an account a host before granting it library access.")))) :
      quiet("No libraries are configured on this instance."));
}

async function adminScreen() {
  const diagnostics = has("instance-diagnostics") ? await setup.load() : null;
  const tabs = [["overview", "Accounts and access"], diagnostics && ["setup", "Setup guide"], diagnostics && ["health", "Health and maintenance"]].filter(Boolean);
  adminTab ??= diagnostics && diagnostics.setup.completedAt == null ? "setup" : "overview";
  if (!tabs.some(([key]) => key === adminTab)) adminTab = "overview";
  const openTab = (key) => () => { adminTab = key; lastInvitation = undefined; return render(); };
  const header = node("header", {}, node("span", { class: "eyebrow" }, "Instance administration"),
    node("h1", {}, adminTab === "setup" ? "Set up this instance" : adminTab === "health" ? "Health and maintenance" : "Accounts, clubs and libraries"));
  const nav = tabs.length > 1 && node("nav", { class: "filters", "aria-label": "Administration sections" }, tabs.map(([key, text]) =>
    button(text, openTab(key), { "aria-current": adminTab === key ? "page" : undefined })));
  if (adminTab === "setup") {
    return node("div", { class: "stack" }, header, nav, setup.guide(diagnostics, { overview: openTab("overview"), startClub: () => go("Manage clubs", () => setup.beginFirstClub()) }));
  }
  if (adminTab === "health") return node("div", { class: "stack" }, header, nav, setup.health(diagnostics), setup.maintenance(diagnostics));
  const data = await api("admin");
  const registration = panel(title("Who can create a profile"),
    quiet("Invitation-only is the default. Open lets anyone who reaches this address create a profile. Closed stops new profiles entirely. New profiles are always members."),
    form("Save", async (fields) => {
      await api("admin/registration", "PUT", { policy: fields.get("policy") });
      discovery = await api("discovery");
      toast("Registration setting saved.");
      await render();
    }, choices("Registration", "policy", [["invite", "People with a sign-up invitation"], ["open", "Anyone with the address"], ["closed", "No one"]], data.registration)));
  const welcomes = has("welcome-invitations");
  const invitations = panel(title("Sign-up invitations"),
    quiet("A sign-up invitation lets someone create a profile on this instance. Club hosts invite members to their clubs separately and cannot create sign-up invitations."),
    form("Create invitation", async (fields) => {
      const clubCode = welcomes ? onboarding.clubCodeFrom(fields.get("club")) : null;
      const created = await api("admin/invitations", "POST", { expiresInDays: Number(fields.get("days")), maxUses: Number(fields.get("uses")), ...(clubCode ? { clubCode } : {}) });
      lastInvitation = { ...created, clubCode };
      await render();
    }, input("Days until it expires", "days", { type: "number", min: 1, max: 30, value: 7, required: true }),
    input("How many people can use it", "uses", { type: "number", min: 1, max: 100, value: 1, required: true }),
    welcomes && input("Welcome them into a club: paste its invitation link or code (optional)", "club", { autocomplete: "off", maxlength: 300 }),
    welcomes && quiet("With a club invitation, the new member signs up and joins that club in one step. Generate the club invitation from the club’s Members tab; it is not replaced here.")),
    lastInvitation && node("div", { class: "stack" }, onboarding.welcomeLinks(lastInvitation, lastInvitation.clubCode)),
    data.invitations.length ? list(data.invitations.map((entry) => node("div", { class: "between" },
      node("div", {}, node("strong", {}, "Invitation from " + day(entry.createdAt)),
        quiet(["Expires " + day(entry.expiresAt), entry.used + " of " + entry.maxUses + " used", entry.clubName && "joins " + entry.clubName].filter(Boolean).join(" · "))),
      button("Revoke", async () => {
        await api("admin/invitations/" + entry.id, "DELETE");
        if (lastInvitation?.id === entry.id) lastInvitation = undefined;
        await render();
      }, { class: "danger", "aria-label": "Revoke the invitation from " + day(entry.createdAt) })))) : quiet("No active invitations."));
  const accounts = panel(title("Accounts"),
    quiet("Members join clubs. Hosts also start and run their own clubs. Administrators manage every club and this instance. “Shares copies” is a separate permission to import library copies into a club. Disabling an account signs it out everywhere."),
    list(data.accounts.map((account) => accountRow(account, data.catalogs))));
  const hostCandidates = data.accounts.filter(({ role, disabledAt }) => role !== "member" && !disabledAt);
  const clubsPanelView = panel(title("All clubs"),
    quiet("Administrators can open and manage any club without joining it. Assigning a host works even when the current host is disabled or the new host is not yet a member; they join the club as part of the change."),
    data.clubs.length ? list(data.clubs.map((club) => {
      const candidates = hostCandidates.filter(({ id }) => id !== club.ownerID);
      return node("div", {}, node("div", { class: "between" },
        node("div", {}, node("strong", {}, club.name),
          node("div", {}, club.ownerDisabled && badge("Host disabled")),
          quiet("Hosted by " + club.ownerName + " · " + club.members + (club.members === 1 ? " member" : " members") + " · Created " + day(club.createdAt))),
        button("Open", () => openObservedClub(club), { "aria-label": "Open the club " + club.name })),
      candidates.length ? node("details", {}, node("summary", {}, "Assign a host"),
        form("Assign host", async (fields) => {
          const next = candidates.find(({ id }) => id === fields.get("account"));
          if (!confirm("Make " + next.name + " the host of " + club.name + "?")) return;
          await api("admin/clubs/" + club.id + "/host", "PUT", { accountID: next.id });
          toast(next.name + " now hosts " + club.name + ".");
          clubs = await api("clubs");
          if (observed && clubs.some(({ id }) => id === observed.id)) observed = undefined;
          await render();
        }, choices("New host for " + club.name, "account", candidates.map(({ id, name, role }) => [id, name + " · " + roleName(role)]), candidates[0].id))) :
        quiet("No other enabled host or administrator can take this club."));
    })) : quiet("No clubs have been created yet."));
  return node("div", { class: "stack" }, header, nav,
    diagnostics && setup.reminder(diagnostics, openTab("setup")),
    accounts, clubsPanelView, grantsPanel(data), registration, invitations,
    has("social-feed") && await socialReportsPanel(() => true, "Reported community posts"));
}

async function clubScreen() {
  let club;
  try {
    club = await api(clubPath(clubID));
  } catch (error) {
    if (error.status !== 404) throw error;
    observed = undefined;
    clubID = undefined;
    return panel(title("This club is no longer available."), button("Back to your clubs", () => reloadClubs()));
  }
  const manager = isManager(club);
  const member = isMember(club);
  const read = club.reads.find(({ id }) => id === readID) ??
    (feedDiscussion ? undefined : club.reads.find(({ closedAt }) => closedAt == null));
  const reading = read && ["Reading", "Discussion", "Notes", "Moments", "Plans"].includes(section) ? await api(readPath(club, read.id)) : null;
  const hosting = discovery.features.includes("hosted-copies");
  const nav = [has("club-home") && "Club home", "Reading", has("reading-moments") && "Moments", "Discussion", has("reading-sessions") && "Sessions",
    "Notes", manager && has("plan-templates") && "Plans", manager && "Library", "Next book", "History", "Members", manager && "Reports"].filter(Boolean);
  let content;
  switch (section) {
    case "Club home": content = has("club-home") ? await clubHome(club) : null; break;
    case "Reading": content = await readingScreen(club, reading, hosting); break;
    case "Moments": content = has("reading-moments") ? await moments(club, reading) : null; break;
    case "Discussion": content = await discussion(club, reading); break;
    case "Sessions": content = has("reading-sessions") ? await sessions(club) : null; break;
    case "Notes": content = await notes(club, reading); break;
    case "Plans": content = manager && has("plan-templates") ? await planning.planScreen(club, reading) : null; break;
    case "Library": content = manager ? await catalog(club, hosting) : null; break;
    case "Next book": content = await together.nextBook(club, { manager, member, observerNote,
      startWinner: (winner, poll) => { startDraft = { title: winner.name, author: winner.author, pollID: poll.id }; section = "Start reading"; return render(); },
      startEntry: (entry) => { startDraft = { title: entry.title, author: entry.author, queueEntryID: entry.id }; section = "Start reading"; return render(); } }); break;
    case "History": content = await clubHistory(club); break;
    case "Members": content = membersScreen(club); break;
    case "Reports": content = manager ? await reportsScreen(club) : null; break;
    case "Start reading": content = manager ? startRead(club) : null; break;
  }
  if (!content) {
    section = "Reading";
    content = await readingScreen(club, reading, hosting);
  }
  const standing = manager && club.ownerID === me.id ? "You host this club" : manager ? "Administrator view" : member ? "Member" : null;
  const plainHeader = node("header", {}, node("span", { class: "eyebrow" }, "Private book club"), node("h1", {}, club.name), standing && quiet(standing));
  const guide = manager && ["Club home", "Reading"].includes(section) ? await clubGuide(club, reading) : null;
  return node("div", { class: "stack" }, section === "Club home" ? null : plainHeader, clubNav(nav), roomBar(club), guide, content);
}

async function clubGuide(club, reading) {
  const current = club.reads.find(({ closedAt }) => closedAt == null);
  if (club.reads.length > 1 || (club.reads.length === 1 && !current) || setup.guideHidden(club.id)) return null;
  const plan = current && (reading?.read.id === current.id ? reading : await api(readPath(club, current.id)));
  return setup.clubGuide(club, { hasBook: Boolean(current), checkpoints: plan?.checkpoints.length ?? 0,
    readers: club.members.filter(({ disabled }) => !disabled).length,
    chooseBook: () => { section = "Start reading"; return render(); },
    planCheckpoints: () => { readID = current.id; section = "Reading"; resetRead(); refocus("add-checkpoint"); return render(); },
    invite: () => { selectSection("Members"); refocus("invite"); return render(); } });
}

async function readingScreen(club, reading, hosting) {
  const panels = readingPanels(club, reading, reading && await hostedCopyPanel(club, reading, hosting),
    reading && has("reading-map") ? await readingMapPanel(club, reading) : undefined);
  if (!reading) return panels;
  const extras = [has("books") && await readBookPanel(club, reading), has("edition-mapping") && isMember(club) && await editionPanel(club, reading),
    has("reading-moments") && isMember(club) && !reading.read.closedAt && whereIAmPanel(reading)].filter(Boolean);
  return node("div", { class: "stack" }, panels, extras);
}

const clubSectionLabels = { "Club home": "Home" };
const primaryClubSections = ["Club home", "Reading", "Moments", "Discussion", "Sessions"];

function clubNav(sections) {
  const open = (tab) => {
    selectSection(tab);
    if (tab === "Reading") { readID = undefined; resetRead(); }
    if (tab === "Sessions") eventID = undefined;
    if (tab === "History") scrapbookReadID = undefined;
    return render();
  };
  const tab = (name) => button(clubSectionLabels[name] ?? name, () => open(name), { "aria-current": section === name ? "page" : undefined });
  const primary = sections.filter((name) => primaryClubSections.includes(name));
  const more = sections.filter((name) => !primaryClubSections.includes(name));
  const inMore = more.includes(section);
  return node("nav", { class: "club-nav", "aria-label": "Club sections" }, primary.map(tab),
    node("details", { class: "more-menu" },
      node("summary", { class: inMore ? "current" : undefined }, inMore ? section : "More", node("span", { class: "sr-only" }, inMore ? ", current section. More sections" : " sections")),
      node("div", { class: "menu" }, more.map(tab))));
}

function communityForm(club, home) {
  return draftForm("club-home:" + club.id, "Save club home", async (data) => {
    await api(clubPath(club.id) + "/community", "PATCH", {
      description: data.get("description").trim() || null, welcome: data.get("welcome").trim() || null, rules: data.get("rules").trim() || null,
      banner: { palette: data.get("palette"), icon: data.get("icon") },
    });
    editingHome = false;
    toast("Club home saved.");
    await render();
  }, area("Description", "description", home.description ?? "", { maxlength: 1000, placeholder: "What this club reads and how it meets" }),
  area("Welcome note for members", "welcome", home.welcome ?? "", { maxlength: 1000 }),
  area("Rules", "rules", home.rules ?? "", { maxlength: 3000 }),
  group("Banner colour", swatchChoices("palette", bannerPalettes, home.banner.palette)),
  group("Banner icon", node("div", { class: "swatches", role: "radiogroup", "aria-label": "Icon" }, bannerIcons.map((key) => node("label", {},
    node("input", { type: "radio", name: "icon", value: key, checked: key === home.banner.icon }), node("span", { "aria-hidden": "true" }, glyphs[key]), iconNames[key])))),
  button("Cancel", () => { editingHome = false; drafts.delete("club-home:" + club.id); return render(); }));
}

function sessionRow(event, options = {}) {
  const status = event.status === "live" ? badge("Happening now") : event.status === "ended" ? badge("Ended") : null;
  return node("div", { class: "between" },
    node("div", {}, node("strong", {}, event.title), status,
      quiet([zonedDateTime(event.startsAt, browserZone()), duration(event.durationMinutes), event.rsvp.going > 0 && count(event.rsvp.going, "person going", "people going"),
        event.myRSVP && "You: " + rsvpNames[event.myRSVP]].filter(Boolean).join(" · "))),
    line(button(options.openLabel ?? "Open session", () => { eventID = event.id; section = "Sessions"; return render(); }, { "aria-label": "Open the session " + event.title })));
}

async function clubHome(club) {
  const home = await api(clubPath(club.id) + "/community");
  const manager = home.canManage;
  const current = club.reads.find(({ closedAt }) => closedAt == null);
  const members = club.members.filter(({ disabled }) => !disabled);
  const banner = node("section", { class: "banner tone-" + (bannerPalettes.includes(home.banner.palette) ? home.banner.palette : "ember") },
    node("div", { class: "banner-inner" }, node("span", { class: "glyph", "aria-hidden": "true" }, glyphs[home.banner.icon] ?? glyphs.book),
      node("div", {}, node("span", { class: "eyebrow" }, "Private book club"), node("h1", {}, club.name),
        home.description ? node("p", { class: "pre" }, home.description) : manager && quiet("Add a description so members know what this club is about."),
        node("div", { class: "between" }, node("div", { class: "avatars" }, members.slice(0, 6).map((entry) => node("span", { class: "avatar small tone-" + palettes[[...entry.id].reduce((total, character) => total + character.charCodeAt(0), 0) % palettes.length], "aria-hidden": "true" }, initials(entry.name))),
          node("span", { class: "more" }, count(members.length, "member"))),
        manager && button(editingHome ? "Close editor" : "Edit club home", () => { editingHome = !editingHome; return render(); })))));
  const editor = editingHome && manager && panel(title("Club home"), communityForm(club, home));
  const welcome = (home.welcome || home.rules) && panel(home.welcome && [title("Welcome"), node("p", { class: "pre" }, home.welcome)],
    home.rules && node("details", { open: !home.welcome || undefined }, node("summary", {}, "Club rules"), node("p", { class: "pre" }, home.rules)));
  const reading = panel(title(current ? "Now reading" : "Between books"), current ? node("div", { class: "book" }, cover(current, { large: true, open: () => { readID = current.id; section = "Reading"; resetRead(); return render(); } }),
    node("div", {}, node("strong", {}, current.title), quiet([current.author, current.series].filter(Boolean).join(" · ")),
      line(button("Reading plan", () => { readID = current.id; section = "Reading"; resetRead(); return render(); }),
        has("reading-moments") && button("Moments", () => { readID = current.id; section = "Moments"; resetRead(); return render(); }),
        button("Discussion", () => { readID = current.id; return openThread("general"); })))) :
    [quiet(manager ? "Start the next reading from the Reading tab or a closed vote." : "The host hasn’t chosen the next book yet."),
      button("Next book", () => go("Next book"))]);
  const upcoming = has("reading-sessions") && panel(node("div", { class: "between" }, title("Upcoming sessions"), button("All sessions", () => { eventID = undefined; section = "Sessions"; return render(); })),
    home.upcomingSessions.length ? list(home.upcomingSessions.map((event) => sessionRow(event))) : quiet(manager ? "Schedule a reading session from the Sessions tab." : "No sessions are scheduled."));
  const shelf = panel(title("Past reads"), home.previousReads.length ? node("div", { class: "shelf" }, home.previousReads.map((read) =>
    cover(read, { open: () => { if (has("club-scrapbook")) { scrapbookReadID = read.id; section = "History"; } else { readID = read.id; section = "Reading"; resetRead(); } return render(); } }))) :
    quiet("Finished books line up here."));
  return node("div", { class: "stack" }, banner, editor, welcome, node("div", { class: "pair" }, reading, upcoming), shelf);
}

async function readBookPanel(club, reading) {
  const { read } = reading;
  const { book } = await api(readPath(club, read.id) + "/book");
  const manager = isManager(club);
  if (!book && !manager) return null;
  return panel(title("Book page"), book ? node("div", { class: "book" }, cover(book, { open: () => openBook(book.pageID) }),
    node("div", {}, node("strong", {}, book.title), quiet(book.author ?? ""), quiet("Shelves, reviews and recommendations about this book gather on its page."),
      line(button("Open book page", () => openBook(book.pageID)),
        manager && button("Unlink", async () => {
          if (!confirm("Unlink this reading from the book page?")) return;
          await api(readPath(club, read.id) + "/book", "DELETE");
          await render();
        }, { class: "danger" })))) :
    [quiet("Linking this reading to a book page lets members shelve and review the same book."),
      line(button("Link to “" + read.title + "”", async () => {
        await api(readPath(club, read.id) + "/book", "PUT", { book: { title: read.title, author: read.author ?? null } });
        await render();
      }, { class: "primary" }), button(readBookLink ? "Cancel" : "Choose another book", () => { readBookLink = !readBookLink; return render(); })),
      readBookLink && bookPicker(undefined, async (chosen) => {
        if (!chosen) return;
        await api(readPath(club, read.id) + "/book", "PUT", { bookID: chosen.id });
        readBookLink = false;
        await render();
      }, { open: true, summary: "Find the book" })]);
}

function editionCaption(edition, checkpointID) {
  const entry = edition?.checkpoints.find((step) => step.checkpointID === checkpointID);
  if (!entry) return null;
  const parts = [entry.chapter, entry.page && "p. " + entry.page, entry.audioSeconds != null && audioStamp(entry.audioSeconds)].filter(Boolean);
  return parts.length ? edition.label + ": " + parts.join(" · ") : null;
}

function audioStamp(seconds) {
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  const rest = seconds % 60;
  return (hours ? hours + ":" + String(minutes).padStart(2, "0") : String(minutes)) + ":" + String(rest).padStart(2, "0");
}

function parseAudio(value) {
  if (!value.trim()) return null;
  const parts = value.trim().split(":").map(Number);
  if (parts.some((part) => !Number.isInteger(part) || part < 0)) throw new Error("Enter audio positions as minutes:seconds or hours:minutes:seconds.");
  return parts.reduce((total, part) => total * 60 + part, 0);
}

async function editionPanel(club, reading) {
  const base = readPath(club, reading.read.id) + "/edition";
  const edition = await api(base);
  const summary = edition ? "My edition: " + edition.label : "Describe my edition";
  return panel(node("details", { open: editionOpen || undefined }, node("summary", {}, summary),
    quiet("Only you see this. It labels each checkpoint with where it falls in your own copy, so “discuss where I am” uses your chapter, page or audio position. Nothing is converted or compared automatically."),
    form("Save my edition", async (data) => {
      const checkpoints = reading.checkpoints.map((step) => {
        const chapter = data.get("chapter-" + step.id).trim();
        const page = data.get("page-" + step.id).trim();
        return { checkpointID: step.id, chapter: chapter || null, page: page ? Number(page) : null, audioSeconds: parseAudio(data.get("audio-" + step.id)) };
      }).filter((entry) => entry.chapter || entry.page != null || entry.audioSeconds != null);
      await api(base, "PUT", { label: data.get("label"), checkpoints });
      editionOpen = true;
      toast("Edition saved.");
      await render();
    }, input("Edition name", "label", { value: edition?.label ?? "", maxlength: 80, required: true, placeholder: "Paperback, audiobook, library ebook…" }),
    reading.checkpoints.length ? reading.checkpoints.map((step) => {
      const entry = edition?.checkpoints.find((saved) => saved.checkpointID === step.id);
      return node("fieldset", { class: "checkpoint-fields" }, node("legend", {}, step.label),
        node("div", { class: "controls" }, input("Chapter", "chapter-" + step.id, { value: entry?.chapter ?? "", maxlength: 80 }),
          input("Page", "page-" + step.id, { type: "number", min: 1, max: 100000, value: entry?.page ?? "" }),
          input("Audio position", "audio-" + step.id, { value: entry?.audioSeconds != null ? audioStamp(entry.audioSeconds) : "", placeholder: "h:mm:ss", pattern: "[0-9]+(:[0-5]?[0-9]){0,2}" })));
    }) : quiet("This reading has no checkpoints to map yet."),
    edition && button("Remove my edition", async () => {
      if (!confirm("Remove your edition notes for this reading?")) return;
      await api(base, "DELETE");
      await render();
    }, { class: "danger" }))));
}

function whereIAmPanel(reading) {
  const mine = reading.completions.filter(({ accountID }) => accountID === me.id).map(({ checkpointID }) => checkpointID);
  const latest = reading.checkpoints.filter(({ id }) => mine.includes(id)).at(-1);
  return panel(title("Discuss where I am"), quiet(latest ? "You have checked in through “" + latest.label + "”. See the moments other members left up to there, without anything further ahead." :
    "Check in at a checkpoint on the reading plan, then see moments from members who are at the same point."),
  line(button(latest ? "Moments up to " + latest.label : "Moments without spoilers", () => {
    resetMoments();
    momentsUpTo = latest?.id;
    section = "Moments";
    return render();
  }, { class: "primary" })));
}

const group = (text, control) => node("fieldset", {}, node("legend", {}, text), control);

const momentEmojiRow = (base, moment, enabled) => reactionRow(reactionEmoji.map((emoji) => {
  const mine = moment.reactions.filter((reaction) => reaction.emoji === emoji);
  return { emoji, count: mine.length, mine: mine.some(({ accountID }) => accountID === me.id) };
}), async (emoji, on) => {
  await api(base + "/" + moment.id + "/reactions", "PUT", { emoji, enabled: on });
  await render();
}, enabled);

async function loadReplies(base, rootID, after) {
  const cache = momentReplyPages;
  const currentVersion = version;
  const params = new URLSearchParams();
  if (after) params.set("after", after);
  if (momentsReveal || revealedMoments.has(rootID)) params.set("reveal", "true");
  const page = await api(base + "/" + rootID + "/replies" + (params.size ? "?" + params : ""));
  if (cache !== momentReplyPages || currentVersion !== version) return;
  const current = after ? momentReplyPages.get(rootID)?.replies ?? [] : [];
  const pages = after ? (momentReplyPages.get(rootID)?.pages ?? 1) + 1 : 1;
  momentReplyPages.set(rootID, { replies: [...current, ...page.replies], after: page.after, pages });
}

async function refreshReplies(base, rootID) {
  const pages = momentReplyPages.get(rootID)?.pages;
  if (!pages) return;
  await loadReplies(base, rootID);
  for (let index = 1; index < pages && momentReplyPages.get(rootID)?.after; index++) {
    await loadReplies(base, rootID, momentReplyPages.get(rootID).after);
  }
}

function momentReplies(club, base, moment, state, listed) {
  const loaded = momentReplyPages.get(moment.id);
  const replies = loaded?.replies ?? listed ?? [];
  const more = loaded ? loaded.after : moment.replyCount > replies.length;
  if (!replies.length && !more) return null;
  return node("div", { class: "replies" }, replies.map((reply) => momentCard(club, base, reply, state)),
    more && line(button(loaded ? "More replies" : "Show all " + count(moment.replyCount, "reply", "replies"), async () => {
      await loadReplies(base, moment.id, loaded?.after);
      await render();
    })));
}

function featureToggle(state, moment) {
  const featured = state.featured?.has(moment.id);
  return button(featured ? "Unfeature" : "Feature in scrapbook", async () => {
    if (featured) await api(state.scrapbookPath + "/featured/" + moment.id, "DELETE");
    else await api(state.scrapbookPath + "/featured", "POST", { momentID: moment.id });
    await render();
  }, { "data-focus": "moment-feature:" + moment.id });
}

// Escape presses the form's Cancel button, which returns focus to the control that opened it.
function dismissible(element, draftKey) {
  element.dataset.dismiss = "";
  if (draftKey) element.dataset.draft = draftKey;
  return element;
}

function momentCard(club, base, moment, state, replies) {
  const { archived, member, manager } = state;
  const own = moment.isMine;
  const concealed = moment.concealed;
  const close = (key, clear) => () => { clear(); refocus(key + ":" + moment.id); return render(); };
  const gateNote = moment.gate === "prediction" ? quiet(concealed ? "Prediction · revealed after " + (moment.checkpointLabel ?? "the reveal checkpoint") + ", or when the read closes" :
    "Prediction for " + (moment.checkpointLabel ?? "a checkpoint") + (own ? " · locked once posted" : "")) :
    moment.gate === "spoiler" ? quiet("Spoiler for " + (moment.checkpointLabel ?? "a checkpoint")) : moment.checkpointLabel && quiet("At " + moment.checkpointLabel);
  const body = concealed ? node("div", { class: "spoiler" }, node("span", {}, moment.gate === "prediction" ? "This prediction stays hidden until you reach its checkpoint." : "Hidden until you check in at this checkpoint."),
    moment.gate === "spoiler" && line(button("Reveal anyway", () => { revealedMoments.add(moment.parentID ?? moment.id); return render(); }))) :
    editingMoment === moment.id ? dismissible(form("Save", async (data) => {
      await api(base + "/" + moment.id, "PATCH", { body: data.get("body"), quote: moment.kind === "quote" && !moment.passage ? data.get("quote") || null : undefined });
      editingMoment = undefined;
      refocus("moment-edit:" + moment.id);
      await render();
    }, moment.passage && [node("blockquote", { class: "pre passage" }, moment.quote),
      quiet("This quote is tied to its place in the book, so it stays as marked. To change it, delete this moment and mark the passage again.")],
    area("Moment", "body", moment.body, { required: true, maxlength: 1000, "data-focus": "moment-edit-field:" + moment.id }),
    moment.kind === "quote" && !moment.passage && area("Quote", "quote", moment.quote ?? "", { maxlength: 600 }),
    button("Cancel", close("moment-edit", () => { editingMoment = undefined; }), { "data-cancel": true }))) :
    [moment.quote && node("blockquote", { class: "pre" + (moment.passage ? " passage" : "") }, moment.quote), together.passageNote(club, moment), node("p", { class: "body pre" }, moment.body)];
  const actions = !concealed && node("div", { class: "actions" },
    member && !archived && moment.kind !== "reply" && button("Reply", () => { momentReply = moment; refocus("moment-reply-field:" + moment.id); return render(); }, { "data-focus": "moment-reply:" + moment.id }),
    own && member && moment.kind !== "prediction" && !archived && button("Edit", () => { editingMoment = moment.id; refocus("moment-edit-field:" + moment.id); return render(); }, { "data-focus": "moment-edit:" + moment.id }),
    own && member && button("Delete", async () => {
      if (!confirm("Delete this moment?" + (moment.kind !== "reply" ? " Replies to it are removed too." : ""))) return;
      await api(base + "/" + moment.id, "DELETE");
      if (moment.parentID) await refreshReplies(base, moment.parentID);
      await render();
    }, { class: "danger" }),
    !own && manager && button("Remove", async () => {
      if (!confirm("Remove this moment by " + moment.authorName + "? This moderation action cannot be undone.")) return;
      await api(base + "/" + moment.id, "DELETE");
      if (moment.parentID) await refreshReplies(base, moment.parentID);
      await render();
    }, { class: "danger" }),
    !own && member && reportingMoment !== moment.id && button("Report", () => { reportingMoment = moment.id; refocus("moment-report-field:" + moment.id); return render(); }, { "data-focus": "moment-report:" + moment.id }),
    state.canFeature && moment.kind !== "reply" && featureToggle(state, moment));
  const replyKey = "moment-reply:" + moment.id;
  return node("article", { class: "card" + (moment.kind === "reply" ? " comment" : "") },
    node("header", {}, node("div", {}, node("strong", {}, moment.authorName), quiet([when(moment.createdAt), moment.editedAt && "edited"].filter(Boolean).join(" · "))),
      node("span", { class: "kind" }, moment.passage ? "Passage" : momentKindNames[moment.kind])),
    gateNote, body,
    !concealed && momentEmojiRow(base, moment, member),
    actions,
    reportingMoment === moment.id && dismissible(form("Send report", async (data) => {
      await api(base + "/" + moment.id + "/report", "POST", { reason: data.get("reason") });
      reportingMoment = undefined;
      toast("Report sent to the club host.");
      await render();
    }, area("Why are you reporting this moment?", "reason", "", { required: true, maxlength: 400, "data-focus": "moment-report-field:" + moment.id }),
    button("Cancel report", close("moment-report", () => { reportingMoment = undefined; }), { "data-cancel": true }))),
    moment.kind !== "reply" && momentReplies(club, base, moment, state, replies),
    momentReply?.id === moment.id && node("div", { class: "replies" }, dismissible(draftForm(replyKey, "Reply", async (data) => {
      await api(base, "POST", { kind: "reply", body: data.get("body"), parentID: moment.id });
      momentReply = undefined;
      await refreshReplies(base, moment.id);
      refocus(replyKey);
      await render();
    }, area("Your reply", "body", "", { required: true, maxlength: 1000, "data-focus": "moment-reply-field:" + moment.id }),
    button("Cancel", close("moment-reply", () => { momentReply = undefined; drafts.delete(replyKey); }), { "data-cancel": true })), replyKey)));
}

function reviewCard(review) {
  return node("article", { class: "card" },
    node("header", {}, node("div", { class: "person" }, avatar(review.author), node("div", {}, button(review.author.name, () => openProfile(review.author.id), { class: "link" }),
      quiet([when(review.createdAt), "Review"].join(" · ")))), review.rating && stars(review.rating)),
    review.concealed ? node("div", { class: "spoiler" }, node("span", {}, "This review is marked as a spoiler. Use “Reveal spoilers” above to read it.")) :
      [review.isSpoiler && node("span", { class: "audience" }, "Contains spoilers"), node("p", { class: "body pre" }, review.body)]);
}

async function revealedMoment(base, moment) {
  if (!moment.concealed || moment.gate !== "spoiler" || !revealedMoments.has(moment.id)) return moment;
  try {
    const detail = await api(base + "/" + moment.id + "?reveal=true");
    return { ...detail, replies: undefined };
  } catch (error) {
    revealedMoments.delete(moment.id);
    if (error.status === 404) return null;
    throw error;
  }
}

async function moments(club, reading) {
  if (!reading) return panel(title("Choose a reading to see its moments"), quiet("Moments are short thoughts, quotes, reactions and predictions tied to a reading."));
  const base = readPath(club, reading.read.id) + "/moments";
  const member = isMember(club);
  const manager = isManager(club);
  const params = new URLSearchParams();
  if (momentsPage) params.set("before", momentsPage);
  const passages = has("passage-moments") && Boolean(reading.hostedCopy);
  if (momentsKind === "passages" && !passages) momentsKind = "";
  if (momentsKind === "passages") params.set("passages", "current");
  else if (momentsKind) params.set("kind", momentsKind);
  if (momentsUpTo) params.set("upTo", momentsUpTo);
  if (momentsReveal) params.set("reveal", "true");
  const data = await api(base + (params.size ? "?" + params : ""));
  const { archived, viewer } = data;
  const roots = (await Promise.all(data.moments.map((moment) => revealedMoment(base, moment)))).filter(Boolean);
  for (const moment of roots) {
    if (revealedMoments.has(moment.id) && !momentReplyPages.has(moment.id)) await loadReplies(base, moment.id);
    else await refreshReplies(base, moment.id);
  }
  const ids = new Set(roots.flatMap((moment) => [moment.id, ...(momentReplyPages.get(moment.id)?.replies ?? data.replies[moment.id] ?? []).map(({ id }) => id)]));
  if (!ids.has(editingMoment)) editingMoment = undefined;
  if (!ids.has(reportingMoment)) reportingMoment = undefined;
  if (momentReply && !ids.has(momentReply.id)) momentReply = undefined;
  const upToStep = momentsUpTo && reading.checkpoints.find(({ id }) => id === momentsUpTo);
  const completed = reading.checkpoints.filter(({ id }) => viewer.completedCheckpointIDs.includes(id));
  const latest = completed.at(-1);
  const caption = upToStep && editionCaption(viewer.edition, upToStep.id);
  const state = { archived, member, manager };
  const kinds = node("div", { class: "filters", role: "group", "aria-label": "Kind" },
    [["", "All"], ["thought", "Thoughts"], ["quote", "Quotes"], ["reaction", "Reactions"], ["prediction", "Predictions"], passages && ["passages", "Passages in the book"]].filter(Boolean).map(([value, text]) =>
      button(text, () => { momentsKind = value; momentsPage = undefined; return render(); }, { "aria-pressed": String(momentsKind === value) })));
  const where = node("div", { class: "line" },
    latest && button(upToStep ? "Showing up to " + upToStep.label : "Discuss where I am", () => { momentsUpTo = upToStep ? undefined : latest.id; momentsPage = undefined; return render(); },
      { "aria-pressed": String(Boolean(upToStep)) }),
    upToStep && caption && node("span", { class: "quiet" }, caption),
    button(momentsReveal ? "Hide spoilers again" : "Reveal spoilers", () => { momentsReveal = !momentsReveal; momentsPage = undefined; revealedMoments = new Set(); return render(); }, { "aria-pressed": String(momentsReveal) }));
  const composerPanel = member && !archived && panel(title("Leave a moment"), draftForm("moment:" + reading.read.id, "Post moment", async (data) => {
    const kind = data.get("kind");
    const checkpointID = data.get("checkpoint") || null;
    if ((kind === "prediction" || data.get("spoiler")) && !checkpointID) throw new Error(kind === "prediction" ? "Choose the checkpoint that reveals this prediction." : "Choose the checkpoint this spoiler belongs to.");
    await api(base, "POST", { kind, body: data.get("body"), quote: data.get("quote") || null, checkpointID, isSpoiler: Boolean(data.get("spoiler")) });
    momentsPage = undefined;
    await render();
  }, choices("Kind", "kind", [["thought", "Thought"], ["quote", "Quote"], ["reaction", "Reaction"], ["prediction", "Prediction"]], "thought"),
  area("Moment", "body", "", { required: true, maxlength: 1000 }),
  node("details", {}, node("summary", {}, "Add a short quote from the book"), area("Quote", "quote", "", { maxlength: 600 })),
  choices("Checkpoint", "checkpoint", [["", "Not tied to a checkpoint"], ...reading.checkpoints.map(({ id, label: text }) => [id, text])], latest?.id ?? ""),
  input("Spoiler for this checkpoint (hidden from members who haven’t checked in there)", "spoiler", { type: "checkbox" }),
  quiet("A prediction uses the checkpoint as its reveal point: other members see it only after checking in there or once the read closes, and it can’t be edited after posting.")));
  return node("div", { class: "stack" },
    panel(node("div", { class: "between" }, node("div", {}, node("span", { class: "eyebrow" }, archived ? "Past reading" : "Now reading"), title(reading.read.title), reading.read.author && quiet(reading.read.author)), kinds), where),
    composerPanel,
    !member && panel(observerNote()),
    roots.length ? node("ul", { class: "feed" }, roots.map((moment) => node("li", {}, momentCard(club, base, moment, state, data.replies[moment.id])))) :
      momentsKind === "passages" ? emptyState("🔖", "No passages are marked in this club copy yet", member && !archived ? "Select a sentence in the browser reader to start a conversation about it." : null) :
      emptyState("✦", upToStep ? "No moments up to " + upToStep.label + " yet" : "No moments yet", member && !archived ? "Leave the first thought, quote or prediction above." : null),
    line(momentsPage && button("Newest", () => { momentsPage = undefined; return render(); }), data.before && button("Older moments", () => { momentsPage = data.before; return render(); })));
}

const rsvpNames = { going: "Going", maybe: "Maybe", declined: "Can’t make it" };

function countdown(target, serverOffset) {
  const diff = target - (Date.now() + serverOffset);
  if (diff <= 0) return null;
  const totalSeconds = Math.floor(diff / 1000);
  const days = Math.floor(totalSeconds / 86_400);
  const hours = Math.floor((totalSeconds % 86_400) / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  if (days > 0) return days + "d " + hours + "h";
  if (hours > 0) return hours + "h " + String(minutes).padStart(2, "0") + "m";
  return minutes + ":" + String(seconds).padStart(2, "0");
}

const eventDraftKey = (club, event) => "event:" + club.id + ":" + (event?.id ?? "new");

function eventForm(club, event) {
  const base = clubPath(club.id) + "/events";
  return draftForm(eventDraftKey(club, event), event ? "Save session" : "Schedule session", async (data) => {
    const startsAt = fromZonedInput(data.get("starts"), data.get("zone"));
    if (!Number.isFinite(startsAt)) throw new Error("Choose a start date and time.");
    const body = { title: data.get("title"), description: data.get("description").trim() || null, startsAt, durationMinutes: Number(data.get("duration")) };
    if (event) await api(base + "/" + event.id, "PATCH", body);
    else ({ id: eventID } = await api(base, "POST", body));
    editingEvent = false;
    toast(event ? "Session updated." : "Session scheduled.");
    await render();
  }, input("Title", "title", { value: event?.title ?? "", maxlength: 120, required: true }),
  area("Description", "description", event?.description ?? "", { maxlength: 2000 }),
  node("div", { class: "controls" }, input("Starts", "starts", { type: "datetime-local", required: true, value: event ? localInputValue(event.startsAt) : "" }),
    planning.zoneField("Time zone of that start time", browserZone()),
    input("Length in minutes", "duration", { type: "number", min: 15, max: 600, step: 5, value: event?.durationMinutes ?? 60, required: true })),
  quiet("Every member sees the session in their own time zone."),
  event && button("Cancel", () => { editingEvent = false; drafts.delete(eventDraftKey(club, event)); return render(); }));
}

function rsvpButtons(path, current, enabled, after = render) {
  return node("div", { class: "filters", role: "group", "aria-label": "RSVP" }, Object.entries(rsvpNames).map(([status, text]) =>
    button(text, async () => {
      if (current === status) await api(path + "/rsvp", "DELETE");
      else await api(path + "/rsvp", "PUT", { status });
      await after();
    }, { "aria-pressed": String(current === status), disabled: !enabled })));
}

const earlyJoin = 600_000;
const openRoom = { phase: "open", phaseEndsAt: null, nextPhase: null, version: 0 };

// Mirrors the server, which derives the phase from stored times on every read.
function roomAt(room, endsAt, now) {
  if (now >= endsAt) return { ...room, phase: "ended", phaseEndsAt: null, nextPhase: null };
  if (room.phaseEndsAt != null && now >= room.phaseEndsAt && room.nextPhase) {
    return { ...room, phase: room.nextPhase, phaseStartedAt: room.phaseEndsAt, phaseEndsAt: null, nextPhase: null };
  }
  return room;
}

function roomClock(event, room, offset) {
  const untilEnd = countdown(event.endsAt, offset);
  if (!untilEnd) return "This session has ended.";
  const left = room.phase !== "open" && room.phaseEndsAt != null && countdown(room.phaseEndsAt, offset);
  if (left) return together.phaseNames[room.phase] + " · " + left + " left";
  const untilStart = countdown(event.startsAt, offset);
  if (untilStart) return "Starts in " + untilStart;
  return room.phase === "discussion" ? "Discussion · session ends in " + untilEnd : "Happening now · " + untilEnd + " left";
}

function roomBar(club) {
  if (!presence?.away || presence.clubID !== club.id || !["Discussion", "Moments"].includes(section)) return null;
  const clock = node("span", { role: "timer", "aria-live": "off" });
  const paint = () => { clock.textContent = roomClock(presence, roomAt(presence.room ?? openRoom, presence.endsAt, Date.now() + presence.offset), presence.offset); };
  paint();
  track(setInterval(() => { if (clock.isConnected && presence) paint(); }, 1000));
  return node("section", { class: "room-bar", "aria-label": "Reading room" },
    node("p", {}, node("strong", {}, "You’re still in the room for “" + presence.title + "”. "), clock),
    line(button("Back to the room", () => openSession(club.id, presence.eventID)),
      button("Leave the room", async () => { await stopPresence(); await render(); })));
}

async function sessions(club) {
  if (eventID) return sessionDetail(club);
  roomSeen = undefined;
  const base = clubPath(club.id) + "/events";
  const data = await api(base + (showPastEvents ? "?past=true" : ""));
  const manager = isManager(club);
  const member = isMember(club);
  const upcoming = data.events.filter((event) => event.status !== "ended");
  const past = data.events.filter((event) => event.status === "ended");
  const eventList = (events) => list(events.map((event) => node("div", {}, sessionRow(event),
    member && event.status !== "ended" && rsvpButtons(base + "/" + event.id, event.myRSVP, true))));
  const [openPolls, askForm, earlierPolls] = has("meeting-polls") ? await planning.meetingPolls(club, manager, member) : [];
  return node("div", { class: "stack" },
    panel(node("div", { class: "toolbar" }, title("Reading sessions"), line(
      button(showPastEvents ? "Hide past sessions" : "Past sessions", () => { showPastEvents = !showPastEvents; return render(); }, { "aria-pressed": String(showPastEvents) }),
      upcoming.length > 0 && node("a", { class: "copy-download", href: "/v1/" + base + "/calendar.ics", download: club.name + " sessions.ics" }, "Add all to calendar"))),
    quiet("Sessions are times the club agrees to read or talk together. Joining a live session shows the others you are here; nothing is tracked from your reading."),
    planning.zoneNote(),
    upcoming.length ? eventList(upcoming) : emptyState("🕯️", "No sessions scheduled", manager ? "Schedule one below. Members can RSVP and add it to their calendars." : "The host hasn’t scheduled a session yet."),
    showPastEvents && past.length > 0 && [node("h3", {}, "Past sessions"), eventList(past)]),
    openPolls,
    manager && panel(title("Schedule a session"), eventForm(club)),
    askForm, earlierPolls,
    !member && !manager && panel(observerNote()));
}

async function sessionDetail(club) {
  const id = eventID;
  const base = clubPath(club.id) + "/events/" + id;
  let event;
  try {
    event = await api(base);
  } catch (error) {
    if (error.status !== 404) throw error;
    eventID = undefined;
    await stopPresence(false);
    return panel(title("This session is no longer available."), button("Back to sessions", () => render()));
  }
  if (presence && (presence.path !== base + "/presence" || event.status === "ended")) await stopPresence(event.status !== "ended");
  if (presence) presence.away = false;
  const manager = isManager(club);
  const member = isMember(club);
  const rooms = has("quiet-rooms") && Boolean(event.room);
  const draftKey = eventDraftKey(club, event);
  let offset = event.serverTime - Date.now();
  const now = () => Date.now() + offset;
  const liveness = () => now() >= event.endsAt ? "ended" : now() >= event.startsAt - earlyJoin ? "live" : "scheduled";
  const room = () => roomAt(event.room ?? openRoom, event.endsAt, now());
  const joined = () => presence?.path === base + "/presence";
  const shownDetails = (entry) => JSON.stringify([entry.title, entry.description, entry.startsAt, entry.durationMinutes, Boolean(entry.discussion)]);
  const view = panel();
  const eyebrow = node("span", { class: "eyebrow" });
  const timeNode = node("p", { class: "countdown", role: "timer", "aria-live": "off" });
  const roomRegion = node("section", { class: "room", "aria-labelledby": "room-heading" });
  const rsvpRegion = node("div");
  const peopleRegion = node("div", { class: "pair" });

  const follow = (open) => () => {
    if (rooms && joined()) presence.away = true;
    selectClub(event.discussion.clubID);
    readID = event.discussion.readID;
    return open();
  };
  const discussionLinks = (primary) => event.discussion && line(
    button("Open the reading discussion", follow(() => openThread(event.discussion.threadID)), { class: primary ? "primary" : undefined }),
    rooms && has("reading-moments") && button("Open moments", follow(() => { section = "Moments"; return render(); })));

  const paint = () => {
    const live = liveness();
    const phase = room();
    eyebrow.textContent = live === "live" ? "Happening now" : live === "ended" ? "Past session" : "Scheduled";
    timeNode.textContent = roomClock(event, phase, offset);
    if (joined()) Object.assign(presence, { room: event.room ?? null, startsAt: event.startsAt, endsAt: event.endsAt, offset });
    const present = event.present.filter(({ expiresAt }) => expiresAt > event.serverTime);
    repaint(rsvpRegion, JSON.stringify([live, event.myRSVP]), () => member && live !== "ended" &&
      [node("h3", {}, "Will you be there?"), rsvpButtons(base, event.myRSVP, true, refresh)]);
    repaint(peopleRegion, JSON.stringify([live, joined(), event.participants.map(({ accountID, name, status }) => [accountID, name, status]),
      present.map(({ accountID, name }) => [accountID, name])]), () => {
      const groups = ["going", "maybe", "declined"].map((status) => {
        const people = event.participants.filter((entry) => entry.status === status);
        return people.length > 0 && node("div", {}, node("strong", {}, rsvpNames[status] + " · " + people.length), quiet(people.map(({ name }) => name).join(", ")));
      });
      return [node("div", {}, node("h3", {}, "Replies"), groups.some(Boolean) ? groups : quiet("No replies yet.")),
        node("div", {}, node("h3", {}, "Here now"),
          present.length ? node("ul", { class: "reader-chips" }, present.map((entry) => node("li", { class: "reader-chip" }, memberAvatar(entry.accountID, entry.name), node("span", {}, entry.name)))) :
            quiet(live === "live" ? "Nobody has joined yet." : "People appear here while the session is live and they have joined."),
          !rooms && presenceControls(live))];
    });
    if (rooms) {
      repaint(roomRegion, JSON.stringify([live, phase.phase, phase.phaseEndsAt, phase.version, joined(), member, manager]), () => [
        node("span", { class: "eyebrow" }, "Reading room"),
        node("h3", { id: "room-heading" }, live === "scheduled" ? "Opens 10 minutes before the start" : together.phaseNames[phase.phase]),
        quiet(live === "scheduled" ? "When it opens, members can join quietly, the host can run a quiet reading timer, and the discussion follows." : together.phaseNotes[phase.phase]),
        (phase.phase === "discussion" || phase.phase === "ended") && discussionLinks(true),
        presenceControls(live),
        phase.phase !== "discussion" && phase.phase !== "ended" && discussionLinks(false),
        manager && live === "live" && together.roomHost(phase, setPhase),
      ]);
      // Announced once per change, never by a later repaint.
      if (roomSeen?.id === id && roomSeen.phase !== phase.phase) toast(together.roomChange(phase, now()));
      roomSeen = { id, phase: phase.phase };
    }
  };

  let refreshing = false;
  async function refresh() {
    if (refreshing) return;
    refreshing = true;
    try {
      const next = await api(base);
      if (!view.isConnected) return;
      const edited = shownDetails(next) !== shownDetails(event);
      event = next;
      offset = next.serverTime - Date.now();
      const typing = view.contains(document.activeElement) && fieldTags.includes(document.activeElement.tagName);
      if (edited && !typing && !isDirty(draftKey)) await render();
      else paint();
    } catch (error) {
      if (error.status !== 404 || !view.isConnected) throw error;
      await render();
    } finally {
      refreshing = false;
    }
  }

  const beat = async () => {
    const path = base + "/presence";
    if (presence?.path !== path || document.visibilityState === "hidden" || !presenceCovers() || Date.now() + presence.offset >= presence.endsAt) return;
    try { await api(path, "PUT", {}); }
    catch (error) { await stopPresence(false); toast(error.message, true); await render(); }
  };
  const join = async () => {
    const path = base + "/presence";
    await api(path, "PUT", {});
    presence = { path, clubID: club.id, eventID: id, title: event.title, away: false, timer: setInterval(beat, 30_000),
      room: event.room ?? null, startsAt: event.startsAt, endsAt: event.endsAt, offset };
    await refresh();
  };
  const leave = async () => {
    await stopPresence();
    await refresh();
  };
  function presenceControls(live) {
    if (!member || live !== "live") return null;
    return joined() ?
      [quiet("You are here. Your presence is renewed only while this page, or the discussion you open from it, stays open and visible."),
        line(button(rooms ? "Leave the room" : "Leave session", leave, { "data-focus": "presence" }))] :
      [quiet("Joining tells the club you are here for the next 90 seconds at a time, renewed while you stay. Nothing is shown until you join."),
        line(button(rooms ? "Join quietly" : "Join session", join, { class: "primary", "data-focus": "presence" }))];
  }
  async function setPhase(phase, minutes) {
    try {
      const result = await api(base + "/room", "PUT", { phase, minutes, version: event.room.version });
      event = { ...event, room: result.room };
      offset = result.serverTime - Date.now();
      roomSeen = { id, phase: result.room.phase };
      paint();
      toast(together.roomChange(result.room, result.serverTime));
    } catch (error) {
      if (error.status === 409 || error.status === 404) await refresh();
      throw error;
    }
  }

  view.replaceChildren(...[
    node("div", { class: "between" }, node("div", {}, eyebrow, title(event.title), quiet(zonedDateTime(event.startsAt, browserZone()) + " · " + duration(event.durationMinutes))),
    line(node("a", { class: "copy-download", href: "/v1/" + base + "/calendar.ics", download: event.title + ".ics" }, "Add to calendar"),
      button("All sessions", async () => { eventID = undefined; await stopPresence(); await render(); }))),
    timeNode,
    event.description && node("p", { class: "pre" }, event.description),
    rooms && roomRegion,
    rsvpRegion,
    peopleRegion,
    !rooms && discussionLinks(false),
    manager && node("details", { open: editingEvent || isDirty(draftKey) || undefined }, node("summary", {}, "Edit or cancel this session"),
      eventForm(club, event),
      button("Cancel session", async () => {
        if (!confirm("Cancel “" + event.title + "” for everyone?")) return;
        await stopPresence(false);
        await api(base, "DELETE");
        eventID = undefined;
        await render();
      }, { class: "danger" })),
  ].flat(Infinity).filter((child) => child != null && child !== false));
  paint();

  // Polls only while the session is live and the page is visible.
  let seen = [liveness(), room().phase];
  let nextPoll = Date.now() + 20_000;
  track(setInterval(() => {
    if (!view.isConnected || section !== "Sessions" || eventID !== id) return;
    const live = liveness();
    const boundary = live !== seen[0] || room().phase !== seen[1];
    seen = [live, room().phase];
    if (boundary) {
      if (live === "ended" && joined()) stopPresence(false);
      paint();
    } else {
      timeNode.textContent = roomClock(event, room(), offset);
    }
    if (document.visibilityState !== "visible" || (!boundary && (live !== "live" || Date.now() < nextPoll))) return;
    nextPoll = Date.now() + (joined() ? 20_000 : 45_000);
    refresh().catch((error) => { if (error.status === 401) perform(null, () => { throw error; }); });
  }, 1000));
  return view;
}

async function clubHistory(club) {
  if (scrapbookReadID && has("club-scrapbook")) return scrapbook(club);
  const past = club.reads.filter((read) => read.closedAt != null);
  return panel(title("Past reads"), past.length ? [node("div", { class: "shelf" }, past.map((read) => cover(read, { open: () => {
    if (has("club-scrapbook")) scrapbookReadID = read.id; else { readID = read.id; section = "Reading"; resetRead(); }
    return render();
  } }))),
  list(past.map((read) => node("div", { class: "between" }, node("div", {}, node("strong", {}, read.title), quiet([read.author, "finished " + day(read.closedAt)].filter(Boolean).join(" · "))),
    line(has("club-scrapbook") && button("Scrapbook", () => { scrapbookReadID = read.id; return render(); }, { "aria-label": "Open the scrapbook for " + read.title }),
      button("Reading plan", () => { readID = read.id; section = "Reading"; resetRead(); return render(); }, { "aria-label": "Open the reading plan for " + read.title })))))] :
  quiet("No past readings yet."));
}

async function scrapbook(club) {
  const read = club.reads.find(({ id }) => id === scrapbookReadID);
  if (!read) { scrapbookReadID = undefined; return clubHistory(club); }
  const scrapbookPath = readPath(club, read.id) + "/scrapbook";
  let data;
  try {
    data = await api(scrapbookPath + (momentsReveal ? "?reveal=true" : ""));
  } catch (error) {
    if (error.status === 409) return panel(title(read.title), quiet("The scrapbook opens once this reading is finished."), button("Back to history", () => { scrapbookReadID = undefined; return render(); }));
    throw error;
  }
  const base = readPath(club, read.id) + "/moments";
  const quotes = data.quotes ?? [];
  for (const id of new Set([...data.featured, ...data.favorites, ...data.predictions, ...data.timeline].map(({ id }) => id))) {
    await refreshReplies(base, id);
  }
  const featured = new Set(data.featured.map(({ id }) => id));
  const member = isMember(club);
  const manager = isManager(club);
  const state = { archived: true, member, manager, canFeature: data.canCurate, featured, scrapbookPath };
  const cards = (items) => node("ul", { class: "feed" }, items.map((moment) => node("li", {}, momentCard(club, base, moment, state))));
  const allMoments = (text) => button(text, () => { readID = read.id; section = "Moments"; resetMoments(); return render(); });
  const readingPlan = (text) => button(text, () => { readID = read.id; section = "Reading"; resetRead(); return render(); });
  const stats = data.stats && node("div", { class: "stats" }, [[data.stats.moments, "moment", "moments"], [data.stats.quotes, "quote kept", "quotes kept"],
    [data.stats.passages, "passage marked", "passages marked"], [data.stats.replies, "reply", "replies"], [data.stats.sessions, "session together", "sessions together"]]
    .filter(([value], index) => value > 0 || index === 0).map(([value, one, many]) =>
      node("div", { class: "stat" }, node("strong", {}, String(value)), node("span", {}, value === 1 ? one : many))));
  // A gated quote is counted, never placed in the page.
  const openQuotes = quotes.filter((moment) => !moment.concealed && moment.quote);
  const days = [];
  for (const moment of data.timeline) {
    const key = dateInputValue(moment.createdAt);
    if (days.at(-1)?.key !== key) days.push({ key, at: moment.createdAt, moments: [] });
    days.at(-1).moments.push(moment);
  }
  return node("div", { class: "stack scrapbook" },
    node("header", { class: "book" }, cover(read, { large: true }), node("div", {}, node("span", { class: "eyebrow" }, "Scrapbook"), node("h1", {}, read.title),
      quiet([read.author, read.series, "finished " + day(read.closedAt)].filter(Boolean).join(" · ")),
      quiet([count(data.memberCount, "member"), data.completionCount != null && data.completionCount + " finished the final checkpoint", data.poll?.winner && "Chosen by vote: " + count(data.poll.votes, "vote")].filter(Boolean).join(" · ")),
      line(button("Back to history", () => { scrapbookReadID = undefined; return render(); }),
        button(momentsReveal ? "Hide spoilers again" : "Reveal spoilers", () => { momentsReveal = !momentsReveal; return render(); }, { "aria-pressed": String(momentsReveal) })))),
    data.canCurate && quiet("You can feature up to 12 moments. Featured moments open the scrapbook for every member."),
    together.chapters([
      { id: "chapter-began", heading: "How it began", body: [
        node("p", {}, "Read together from ", together.time(read.createdAt, day(read.createdAt)), " to ", together.time(read.closedAt, day(read.closedAt)), "."),
        data.poll?.winner && node("div", {}, node("p", {}, "The club chose it in the vote “" + data.poll.name + "”."),
          data.poll.winner.reason && node("figure", { class: "pull-quote" }, node("blockquote", { class: "pre" }, data.poll.winner.reason), node("figcaption", {}, "Why it was nominated"))),
        stats] },
      { id: "chapter-featured", heading: "Featured by the host", body: data.featured.length ? cards(data.featured) :
        emptyState("⭐", "Nothing is featured yet", data.canCurate ? "Use “Feature in scrapbook” on any moment in the chapters below." : "The host hasn’t featured anything yet.") },
      (quotes.length > 0 || data.stats) && { id: "chapter-quotes", heading: "Lines we kept", body: [
        openQuotes.length > 0 && node("div", { class: "pull-quotes" }, openQuotes.map((moment) => together.pullQuote(moment, together.passageNote(club, moment),
          data.canCurate && line(featureToggle(state, moment))))),
        quotes.length > openQuotes.length && quiet(count(quotes.length - openQuotes.length, "more quote is", "more quotes are") + " hidden as spoilers. “Reveal spoilers” above shows them."),
        !quotes.length && emptyState("🔖", "No quotes were kept", "Quotes are saved as moments while a book is being read.")] },
      { id: "chapter-loved", heading: "Most loved", body: data.favorites.length ? cards(data.favorites) :
        [emptyState("❤️", "No reactions yet", member ? "React to a moment and it lands here." : "Reactions decide what lands here."), member && line(allMoments("Open the moments to react"))] },
      { id: "chapter-predictions", heading: "Predictions, revealed", body: [data.predictions.length ? cards(data.predictions) : quiet("Nobody made predictions during this read."),
        data.truncated?.predictions && quiet("Showing the first " + data.predictions.length + " predictions. Open all moments for the rest.")] },
      { id: "chapter-reviews", heading: "Reviews from the club", body: [
        data.reviewSummary?.count > 0 && quiet(count(data.reviewSummary.count, "review") + " you can see" +
          (data.reviewSummary.average != null ? " · average " + data.reviewSummary.average.toFixed(1) + " of 5" : "")),
        data.reviews.length ? node("ul", { class: "feed" }, data.reviews.map((review) => node("li", {}, reviewCard(review)))) :
          emptyState("✍️", "No reviews you can see yet", data.book ? "Members review the book from its page." : "Reviews gather on a book page, and this reading isn’t linked to one yet."),
        has("books") && data.book && line(button(data.reviews.length ? "Add your review on the book page" : "Write the first review", () => openBook(data.book.id),
          { class: data.reviews.length ? undefined : "primary" })),
        has("books") && !data.book && manager && line(readingPlan("Link this reading to a book page"))] },
      { id: "chapter-story", heading: "Reading moments", body: [
        node("div", { class: "between" }, quiet(data.truncated?.timeline ? "The first " + data.timeline.length + " moments from this read. Open all moments for the complete, pageable list." : "Every moment from this read, oldest first."),
          allMoments("All moments")),
        days.length ? node("ol", { class: "timeline" }, days.map(({ at, moments: items }) => node("li", {}, node("h3", {}, together.time(at, day(at))), cards(items)))) :
          quiet("No moments were shared during this read.")] },
    ]));
}

function accountControls() {
  const unreadDot = node("span", { "data-unread": true });
  const notifications = has("notifications") && button(["Notifications", unreadDot], () => go("Notifications", () => { notificationsPage = undefined; }),
    { "aria-current": section === "Notifications" ? "page" : undefined });
  if (notifications) paintUnread(unreadDot);
  const identity = myProfile ? button([avatar(myProfile, "small"), node("span", {}, me.name)], () => openProfile(me.id), { class: "identity", "aria-label": "Your profile, " + me.name }) :
    node("span", {}, me.name);
  return line(identity, node("span", { class: "badge" }, roleName(me.role)), notifications,
    button("Settings", () => go("Settings"), { "aria-current": section === "Settings" ? "page" : undefined }),
    me.role === "admin" && button("Admin", () => go("Admin"), { "aria-current": section === "Admin" ? "page" : undefined }),
    button("Sign out", async () => {
      await stopPresence();
      await api("me/session", "DELETE");
      signedOut();
      await render();
    }));
}

// Links from the reader page: #club=<id>&read=<id>[&section=<name>][&thread=<checkpoint id or "general">].
const linkSections = { home: "Club home", reading: "Reading", moments: "Moments", discussion: "Discussion", notes: "Notes", sessions: "Sessions" };

function applyLocation() {
  const club = hashParam("club");
  if (!me || !club) return false;
  const read = hashParam("read");
  const linkedThread = hashParam("thread");
  const named = linkSections[hashParam("section").toLowerCase()];
  history.replaceState(null, "", "/");
  if (!clubs.some(({ id }) => id === club)) {
    toast("That club isn’t one of yours on this instance.", true);
    return false;
  }
  selectClub(club);
  if (read) readID = read;
  if (linkedThread || named === "Discussion") {
    thread = linkedThread || "general";
    section = "Discussion";
  } else {
    section = named ?? "Reading";
  }
  return true;
}

function openClubRead(club, read) {
  selectClub(club);
  readID = read;
  section = "Reading";
  return render();
}

function openSession(club, id) {
  if (clubID !== club) selectClub(club);
  eventID = id;
  section = "Sessions";
  return render();
}

const ui = {
  api, node, title, quiet, panel, line, list, badge, input, area, choices, group, button, form, draftForm, drafts, isDirty, toast, perform,
  render: () => render(), has, count, day, dateTime, duration, emptyState, cover, bookRow, bookPicker, fileSize, hashParam, dateInputValue,
  clubs: () => clubs, openBook, openClubRead, openSession, memberAvatar, refocus, me: () => me,
  refreshDiscovery: async () => { discovery = await api("discovery"); },
};
const onboarding = createOnboarding(ui);
const planning = createPlanning(ui);
const journal = createJournal(ui);
const setup = createSetup(ui);
const together = createTogether(ui);

function announceRoute() {
  const club = clubs.find(({ id }) => id === clubID) ?? (observed?.id === clubID ? observed : null);
  const label = !me ? { signup: "Create your profile", recover: "Restore your profile" }[screen] ?? "Sign in" :
    hashParam("join") ? "Join a club" :
    section === "Manage clubs" || (!club && !standaloneSections.includes(section)) ? "Clubs" :
    standaloneSections.includes(section) ? section :
    [section === "Sessions" && eventID ? "Session" : section === "History" && scrapbookReadID ? "Scrapbook" : clubSectionLabels[section] ?? section, club.name].join(" · ");
  document.title = label + " · book club: by Enve";
  if (announced !== undefined && announced !== label) announcer.textContent = label;
  announced = label;
}

async function render() {
  const current = ++version;
  clearScreenTimers();
  const request = pendingFocus;
  pendingFocus = undefined;
  const source = request?.source ?? document.activeElement;
  const memo = describeFocus(source, app) ?? describeFocus(source, accountBar) ?? (request?.keys ? { root: app } : carriedFocus);
  carriedFocus = memo;
  const settle = () => {
    carriedFocus = undefined;
    if (memo && !restoreFocus(memo, request?.keys) && memo.root === app) focusContent({ preventScroll: true });
    announceRoute();
  };
  if (!me) {
    accountBar.replaceChildren();
    app.replaceChildren(accountScreen());
    app.inert = false;
    app.ariaBusy = "false";
    settle();
    return;
  }
  if (presence && !presenceCovers()) await stopPresence();
  accountBar.replaceChildren(accountControls());
  app.inert = true;
  app.ariaBusy = "true";
  let shown = false;
  try {
    let content;
    if (hashParam("join")) content = onboarding.joinPanel(me, joinedClub, () => { history.replaceState(null, "", "/"); return render(); });
    else if (section === "Home" && has("social-feed")) content = await socialHome();
    else if (section === "Books" && has("books")) content = await booksScreen();
    else if (section === "Book" && has("books") && bookID) content = await bookScreen();
    else if (section === "People" && has("social-profiles")) content = await peopleScreen();
    else if (section === "Profile" && has("social-profiles") && profileID) content = await profileScreen();
    else if (section === "Notifications" && has("notifications")) content = await notificationsScreen();
    else if (section === "Club Feed") content = await clubFeed();
    else if (section === "My notes") content = await notes();
    else if (section === "Journal" && has("journal")) content = await journal.screen();
    else if (section === "Settings") content = await settingsScreen();
    else if (section === "Admin" && me.role === "admin") content = await adminScreen();
    else if (!clubID || ["Manage clubs", "Admin", "Home", "Books", "Book", "People", "Profile", "Notifications", "Journal"].includes(section)) content = clubsPanel();
    else content = await clubScreen();
    if (version === current) {
      app.replaceChildren(node("div", { class: "shell" }, sidebar(), node("div", { class: "work" }, keyPanel(), resetPanel(), !hashParam("join") && welcomeView(), content)));
      shown = true;
    }
  } catch (error) {
    if (version === current && (error.status === 403 || error.status === 404)) {
      const discussion = app.querySelector("[data-discussion]");
      if (discussion) {
        resetDiscussion();
        discussion.replaceChildren(quiet(error.message));
      } else {
        // The authoritative reload failed, so content from before the access change must not stay on screen.
        app.replaceChildren(node("div", { class: "shell" }, sidebar(), node("div", { class: "work" },
          panel(title("This page is no longer available"), quiet(error.message), button("Back to your clubs", () => { resetSocial(); return reloadClubs(); })))));
      }
    }
    throw error;
  } finally {
    if (version === current) {
      app.inert = false;
      app.ariaBusy = "false";
      if (shown) settle();
      else carriedFocus = undefined;
    }
  }
}

async function boot() {
  sessionStorage.removeItem("enve.book-club.session");
  discovery = await api("discovery");
  if (/^https?:\/\//u.test(discovery.source)) sourceLink.href = discovery.source;
  if (hashParam("invite")) screen = "signup";
  try {
    me = await api("me");
  } catch (error) {
    if (error.status !== 401) throw error;
  }
  if (me) {
    await loadProfile();
    if (has("notifications")) {
      await refreshUnread();
      unreadTimer = setInterval(refreshUnread, 60_000);
    }
    if (has("social-feed")) section = "Home";
    // A sign-up invitation is of no use to someone who already has a profile.
    if (hashParam("invite") && !hashParam("join")) history.replaceState(null, "", "/");
    await reloadClubs();
    if (applyLocation()) await render();
  } else {
    await render();
  }
}

window.addEventListener("hashchange", () => perform(null, () => {
  if (!me && hashParam("invite")) screen = "signup";
  applyLocation();
  return render();
}));
document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible" && me) perform(null, refreshUnread);
});
document.addEventListener("keydown", () => { keyboardUser = true; }, true);
document.addEventListener("pointerdown", () => { keyboardUser = false; }, true);
document.addEventListener("keydown", (event) => {
  if (event.key !== "Escape" || event.defaultPrevented) return;
  const menu = document.querySelector(".more-menu[open]");
  if (menu) {
    event.preventDefault();
    menu.open = false;
    menu.querySelector("summary").focus();
    return;
  }
  const dismissible = event.target.closest?.("[data-dismiss]");
  const cancel = dismissible?.querySelector("[data-cancel]");
  if (!cancel) return;
  event.preventDefault();
  if (dismissible.dataset.draft && isDirty(dismissible.dataset.draft) && !confirm("Discard what you typed?")) return;
  cancel.click();
});
document.addEventListener("click", (event) => {
  for (const menu of document.querySelectorAll(".more-menu[open]")) if (!menu.contains(event.target)) menu.open = false;
});
skipLink.addEventListener("click", (event) => {
  event.preventDefault();
  keyboardUser = true;
  focusContent();
});
window.addEventListener("pagehide", () => {
  if (presence && me) {
    const { path } = presence;
    presence = null;
    // The page is closing, so the request may not complete; the server expires presence within 90 seconds anyway.
    fetch("/v1/" + path, { method: "DELETE", headers: { "X-CSRF-Token": me.csrfToken }, keepalive: true }).catch(() => {});
  }
});
perform(null, boot);
