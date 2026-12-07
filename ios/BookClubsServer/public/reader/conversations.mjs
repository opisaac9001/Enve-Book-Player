// Passage conversations beside the book: composer, visible conversations, replies and reactions.

import { announce, field, node } from "./dom.mjs";
import { anchorFor, audienceOf, createPoller, draftProblems, gateFor, limits, mergePages, momentRequest, momentsQuery, placeOf, quoteFrom, replyRequest, size } from "./passages.mjs";

const emojis = [["❤️", "Love"], ["😂", "Funny"], ["😮", "Surprised"], ["👏", "Applause"], ["📚", "Bookish"]];
const stamp = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const clockTime = new Intl.DateTimeFormat(undefined, { timeStyle: "short" });
const plural = (count, one, many) => `${count} ${count === 1 ? one : many}`;
// Past this many reply pages the club's Moments page takes over.
const threadPages = 4;
const refreshedThreads = 5;
const formats = { pdf: "a PDF", audio: "an audiobook" };

// Not disabled while busy, so a repaint can hand focus back to it.
function act(text, action, key, attributes = {}) {
  const control = node("button", { type: "button", "data-key": key, ...attributes }, text);
  control.addEventListener("click", async () => {
    if (control.getAttribute("aria-busy") === "true") return;
    control.setAttribute("aria-busy", "true");
    try {
      await action();
    } catch (error) {
      announce(error.message, true);
    } finally {
      control.removeAttribute("aria-busy");
    }
  });
  return control;
}

// No maxlength: an over-long paste is counted and refused, not cut silently.
function limited(label, limit, rows, key) {
  const area = node("textarea", { rows, "data-key": key });
  const wrapper = field(label, area);
  const count = node("span", { class: "count", id: area.id + "-count" }, "");
  const problem = node("p", { class: "problem", id: area.id + "-problem", hidden: true });
  area.setAttribute("aria-describedby", `${count.id} ${problem.id}`);
  const tally = () => {
    const used = size(area.value);
    count.textContent = `${used} of ${limit} characters`;
    count.classList.toggle("over", used > limit);
  };
  const complain = (message) => {
    problem.textContent = message ?? "";
    problem.hidden = !message;
    if (message) area.setAttribute("aria-invalid", "true");
    else area.removeAttribute("aria-invalid");
  };
  area.addEventListener("input", tally);
  tally();
  return { area, tally, complain, nodes: [wrapper, count, problem] };
}

// `book` is null for PDFs and audiobooks, where text cannot be anchored.
export function createConversations({ api, readPath, me, copy, fileIndex, kind, book, reading, completed, canTakePart, member, links, isOpen, openPanel, closePanel, beside }) {
  const base = readPath + "/moments";
  // Anchors only point into EPUB files.
  const listable = copy.files.some((file) => file.contentType === "application/epub+zip");
  const shells = new Map();
  const threads = new Map();
  const expanded = new Set();
  const revealed = new Set();
  let first = [];
  let older = [];
  let listed = new Map();
  let before = null;
  let pinned = null;
  let linkNote = "";
  let currentID = null;
  let reveal = false;
  let archived = Boolean(reading().read.closedAt);
  let loadedAt = 0;
  let loading = null;
  let failure = "";
  let draft = null;

  const composeBox = node("section", { class: "talk-compose", "aria-labelledby": "talk-compose-title", hidden: true });
  const notes = node("div", { class: "talk-notes" });
  const tools = node("div", { class: "talk-tools" });
  const list = node("ol", { class: "talk-list", "aria-label": "Conversations" });
  const more = node("div", { class: "row" });
  const elsewhere = node("section", {});
  const root = node("div", { class: "talk" }, composeBox, notes, tools, list, more, elsewhere);

  const open = () => canTakePart() && !archived;
  const canStart = () => kind === "epub" && Boolean(book) && open();
  const moments = () => {
    const merged = mergePages(first, older);
    return pinned && !merged.some(({ id }) => id === pinned.id) ? [pinned, ...merged] : merged;
  };
  const find = (key) => [...root.querySelectorAll("[data-key]")].find((element) => element.dataset.key === key);
  const focus = (key) => (find(key) ?? find(key.split(":")[0] + ":title"))?.focus();
  const closedBy = (error) => {
    if (error.code !== "read_archived") return;
    archived = true;
    paint();
  };

  function syncMarks() {
    if (!book) return;
    const here = moments().filter((moment) => placeOf(moment, copy, fileIndex) === "here");
    book.mark(here.map(({ passage }) => passage.locator), here.find(({ id }) => id === currentID)?.passage.locator ?? null);
  }

  const threadOf = (moment) => {
    const fetched = threads.get(moment.id);
    const replies = fetched?.replies ?? listed.get(moment.id) ?? [];
    return { replies, more: fetched ? Boolean(fetched.after) : moment.replyCount > replies.length, pages: fetched?.pages ?? 0 };
  };

  async function fetchThread(id, pages) {
    let replies = [];
    let after = null;
    let read = 0;
    do {
      const query = new URLSearchParams();
      if (reveal || revealed.has(id)) query.set("reveal", "true");
      if (after) query.set("after", after);
      const page = await api(`${base}/${id}/replies${query.size ? "?" + query : ""}`);
      replies = replies.concat(page.replies);
      after = page.after;
      read += 1;
    } while (after && read < pages);
    threads.set(id, { replies, after, pages: read });
  }

  async function fetchPinned() {
    if (!pinned) return;
    try {
      const { replies, after, ...moment } = await api(`${base}/${pinned.id}${reveal || revealed.has(pinned.id) ? "?reveal=true" : ""}`);
      pinned = moment;
      threads.set(moment.id, { replies, after, pages: 1 });
    } catch (error) {
      if (error.status !== 404) throw error;
      threads.delete(pinned.id);
      pinned = null;
      linkNote = "That conversation is no longer available.";
    }
  }

  function load() {
    loading ??= (async () => {
      try {
        if (listable) {
          const page = await api(`${readPath}/${momentsQuery({ reveal })}`);
          first = page.moments;
          listed = new Map(Object.entries(page.replies));
          archived = Boolean(page.archived);
          if (!older.length) before = page.before;
        }
        if (pinned && first.some(({ id }) => id === pinned.id)) pinned = null;
        const known = new Set(moments().map(({ id }) => id));
        for (const id of [...threads.keys()]) if (!known.has(id)) threads.delete(id);
        await fetchPinned();
        for (const id of [...threads.keys()].filter((id) => expanded.has(id) && id !== pinned?.id).slice(-refreshedThreads)) {
          await fetchThread(id, threads.get(id).pages);
        }
        failure = "";
        loadedAt = Date.now();
      } catch (error) {
        failure = error.status === 401 ? "You were signed out, so conversations can’t be loaded." : "Conversations could not be loaded just now.";
        throw error;
      } finally {
        loading = null;
        paint();
        syncMarks();
      }
    })();
    return loading;
  }

  const refresh = () => {
    poller.touch();
    return load();
  };
  const poller = createPoller({ load, active: () => (listable || Boolean(pinned)) && isOpen() && document.visibilityState === "visible" });

  async function show(moment) {
    currentID = moment.id;
    // Over the page the panel would hide the passage.
    const stays = beside();
    if (!stays && isOpen()) closePanel();
    paint();
    syncMarks();
    const result = await book.show(moment.passage.locator);
    if (result === "passage") {
      announce(`Showing the passage${stays ? "" : ". Open Discuss to return to the conversation"}. Your saved place stays where it was until you turn the page.`);
    } else if (result === "chapter") {
      announce("The exact words could not be found, so the start of their chapter is shown.", true);
    } else {
      announce("This passage could not be found in this club copy.", true);
    }
  }

  async function react(moment, emoji, enabled) {
    await api(`${base}/${moment.id}/reactions`, "PUT", { emoji, enabled });
    await refresh();
  }

  async function revealOne(rootID) {
    revealed.add(rootID);
    if (pinned?.id === rootID) await fetchPinned();
    else await fetchThread(rootID, Math.max(1, threads.get(rootID)?.pages ?? 1));
    expanded.add(rootID);
    paint();
    syncMarks();
    focus(rootID + ":title");
    announce("Spoiler revealed.");
  }

  const reactions = (moment) => node("div", { class: "row reactions", role: "group", "aria-label": "Reactions" }, emojis.map(([emoji, name]) => {
    const given = moment.reactions.filter((reaction) => reaction.emoji === emoji);
    const mine = given.some(({ accountID }) => accountID === me.id);
    return act(emoji + (given.length ? " " + given.length : ""), () => react(moment, emoji, !mine), `${moment.id}:${name}`,
      { "aria-pressed": String(mine), "aria-label": name + (given.length ? ", " + given.length : ""), ...(member ? {} : { disabled: true }) });
  }));

  const hiddenText = (moment, rootID) => node("div", { class: "veil" },
    node("p", {}, moment.gate === "prediction" ? "This prediction stays hidden until you reach its checkpoint." : "Hidden until you check in at this checkpoint."),
    moment.gate === "spoiler" && act("Reveal anyway", () => revealOne(rootID), `${moment.id}:reveal`));

  function gateNote(moment) {
    const label = moment.checkpointLabel;
    if (moment.gate === "prediction") {
      return moment.concealed ? `Prediction · revealed after ${label ?? "its checkpoint"}, or when the read closes` : `Prediction for ${label ?? "a checkpoint"}`;
    }
    if (moment.gate === "spoiler") return "Spoiler for " + (label ?? "a checkpoint");
    return label ? "At " + label : null;
  }

  function placeLine(moment) {
    const place = placeOf(moment, copy, fileIndex);
    if (place === "here") {
      const chapter = book.chapter(moment.passage.locator);
      return node("div", { class: "row" }, act("Show in book", () => show(moment), `${moment.id}:show`),
        chapter && node("span", { class: "quiet" }, "In “" + chapter + "”"));
    }
    if (place === "other-file") {
      return node("p", { class: "quiet" }, kind === "epub" ? "This passage is in another part of the club copy. " : "This passage is in the EPUB of this club copy. ",
        node("a", { href: links.passage(moment.passage.fileIndex, moment.id), "data-key": `${moment.id}:show` }, "Open it there"));
    }
    if (place === "earlier-copy") {
      return node("p", { class: "quiet" }, "This conversation began in an earlier club copy, so its place in the current copy isn’t known. The quote is what remains of where it was.");
    }
    if (place === "unusable") return node("p", { class: "quiet" }, "This passage’s place can’t be shown in this reader.");
    return null;
  }

  function content(moment) {
    const count = moment.replyCount;
    const gate = gateNote(moment);
    return [
      node("header", {},
        node("h3", { tabindex: "-1", "data-key": moment.id + ":title" }, moment.authorName),
        node("span", { class: "quiet" }, [stamp.format(moment.createdAt), moment.editedAt && "edited", moment.id === pinned?.id && "linked"].filter(Boolean).join(" · "))),
      gate && node("p", { class: "quiet" }, gate),
      ...(moment.concealed ? [hiddenText(moment, moment.id)] : [
        moment.quote && node("blockquote", {}, moment.quote),
        placeLine(moment),
        node("p", { class: "words" }, moment.body),
        reactions(moment),
      ]),
      !moment.concealed && node("div", { class: "row" },
        count ? act(plural(count, "reply", "replies"), () => {
          if (expanded.has(moment.id)) expanded.delete(moment.id);
          else expanded.add(moment.id);
          poller.touch();
          paint();
        }, `${moment.id}:replies`, { "aria-expanded": String(expanded.has(moment.id)) }) : node("span", { class: "quiet" }, "No replies yet"),
        open() && act("Reply", () => openReply(moment), `${moment.id}:reply`, { "aria-label": "Reply to " + moment.authorName })),
    ];
  }

  function thread(moment) {
    if (!expanded.has(moment.id) || moment.concealed) return [];
    const { replies, more: further, pages } = threadOf(moment);
    if (!replies.length && !further) return [];
    return [
      node("ol", { class: "talk-replies", "aria-label": "Replies to " + moment.authorName }, replies.map((reply) => node("li", {},
        node("header", {}, node("strong", {}, reply.authorName),
          node("span", { class: "quiet" }, [stamp.format(reply.createdAt), reply.editedAt && "edited"].filter(Boolean).join(" · "))),
        ...(reply.concealed ? [hiddenText(reply, moment.id)] : [node("p", { class: "words" }, reply.body), reactions(reply)])))),
      further && (pages < threadPages ? act("More replies", async () => {
        await fetchThread(moment.id, pages + 1);
        poller.touch();
        paint();
      }, `${moment.id}:more`) : links.moments("Read the rest in the club’s Moments")),
    ];
  }

  function openReply(moment) {
    const shell = shells.get(moment.id);
    if (!shell) return;
    if (shell.slot.childElementCount) {
      shell.slot.querySelector("textarea").focus();
      return;
    }
    const note = limited("Reply to " + moment.authorName, limits.body, 3, moment.id + ":reply-text");
    const close = () => {
      shell.slot.replaceChildren();
      focus(moment.id + ":reply");
    };
    shell.slot.replaceChildren(...note.nodes, node("div", { class: "row" },
      act("Post reply", async () => {
        const used = size(note.area.value);
        if (!used || used > limits.body) {
          note.complain(used ? `Your reply is ${used - limits.body} characters over the ${limits.body} limit.` : "Write a reply first.");
          note.area.focus();
          return;
        }
        try {
          await api(base, "POST", replyRequest(moment.id, note.area.value));
        } catch (error) {
          closedBy(error);
          note.complain(error.message);
          note.area.focus();
          return;
        }
        expanded.add(moment.id);
        if (threads.has(moment.id) && moment.id !== pinned?.id) await fetchThread(moment.id, threads.get(moment.id).pages).catch(() => {});
        close();
        announce("Reply posted.");
        await refresh();
      }, moment.id + ":reply-post", { class: "primary" }),
      act("Cancel", close, moment.id + ":reply-cancel")));
    note.area.focus();
  }

  function paintNotes() {
    const lines = [];
    if (linkNote) lines.push(node("p", { role: "status" }, linkNote));
    if (kind !== "epub") {
      lines.push(node("p", {}, `Passage conversations start from text selected in an EPUB. This club copy is open as ${formats[kind]}, so there is no text here to select or point to.` +
        (listable ? " Conversations begun in its EPUB are listed below." : " Use the checkpoint discussions below instead.")));
    }
    if (archived) lines.push(node("p", {}, "This reading is archived. Its conversations can still be read; new ones and replies are closed."));
    else if (!member) lines.push(node("p", {}, "You are viewing this club as an administrator. Join it from the club’s Members tab to take part."));
    else if (canStart()) lines.push(node("p", { class: "quiet" }, "To start a conversation, select a sentence in the book and choose “Discuss selected passage”. Nothing is shared until you have written your note and confirmed it."));
    notes.replaceChildren(...lines);
  }

  function paintTools() {
    if (!listable) return tools.replaceChildren();
    return tools.replaceChildren(...[
      node("div", { class: "row" },
        act(reveal ? "Hide spoilers again" : "Reveal spoilers", () => {
          reveal = !reveal;
          revealed.clear();
          threads.clear();
          older = [];
          return refresh();
        }, "tools:reveal", { "aria-pressed": String(reveal) }),
        act("Refresh", refresh, "tools:refresh")),
      node("p", { class: "quiet" }, failure || [
        reveal ? "Showing spoilers for every checkpoint." : "Spoilers for checkpoints you haven’t checked in at are left out until you reveal them.",
        "Predictions stay hidden until their checkpoint.", loadedAt && "Updated " + clockTime.format(loadedAt) + "."].filter(Boolean).join(" ")),
      failure && act("Try again", refresh, "tools:retry")].filter(Boolean));
  }

  function paintList() {
    const wanted = moments();
    const ids = new Set(wanted.map(({ id }) => id));
    for (const [id, shell] of shells) {
      if (ids.has(id)) continue;
      shell.item.remove();
      shells.delete(id);
      expanded.delete(id);
    }
    wanted.forEach((moment, position) => {
      let shell = shells.get(moment.id);
      if (!shell) {
        shell = { body: node("div", { class: "talk-body" }), thread: node("div", { class: "talk-thread" }), slot: node("div", { class: "talk-slot" }) };
        shell.item = node("li", {}, node("article", { class: "talk-card" }, shell.body, shell.thread, shell.slot));
        shells.set(moment.id, shell);
      }
      const state = [open(), member, moment.id === currentID, moment.id === pinned?.id, expanded.has(moment.id)];
      const bodyKey = JSON.stringify([moment, state]);
      if (shell.bodyKey !== bodyKey) {
        shell.bodyKey = bodyKey;
        shell.body.replaceChildren(...content(moment).filter(Boolean));
        shell.item.firstChild.classList.toggle("current", moment.id === currentID);
      }
      const threadKey = JSON.stringify([expanded.has(moment.id) && threadOf(moment), state]);
      if (shell.threadKey !== threadKey) {
        shell.threadKey = threadKey;
        shell.thread.replaceChildren(...thread(moment).filter(Boolean));
      }
      if (!open()) shell.slot.replaceChildren();
      // Moving only out-of-place cards keeps focus in a reply being typed.
      if (list.children[position] !== shell.item) list.insertBefore(shell.item, list.children[position] ?? null);
    });
    list.hidden = !wanted.length;
    more.replaceChildren(...[
      !wanted.length && listable && !failure && node("p", { class: "quiet" }, loadedAt ? "No conversations on this club copy yet." : "Loading conversations…"),
      before && act("Older conversations", async () => {
        const page = await api(`${readPath}/${momentsQuery({ reveal, before })}`);
        older = mergePages(older, page.moments);
        for (const [id, replies] of Object.entries(page.replies)) listed.set(id, replies);
        before = page.before;
        poller.touch();
        paint();
        syncMarks();
      }, "tools:older"),
    ].filter(Boolean));
  }

  function paintElsewhere() {
    const done = completed();
    const steps = reading().checkpoints;
    const next = steps.find(({ id }) => !done.has(id));
    elsewhere.replaceChildren(node("h3", {}, "Checkpoint discussions"),
      node("p", { class: "quiet" }, "Each checkpoint has its own discussion in the club, and every moment is listed there too."),
      node("div", { class: "row" }, next && links.discuss(next.id, "Discuss " + next.label), links.discuss("general", "General discussion"),
        links.moments("All moments")));
  }

  function paint() {
    const key = root.contains(document.activeElement) ? document.activeElement.dataset.key : null;
    paintNotes();
    paintTools();
    paintList();
    paintElsewhere();
    if (key && !root.contains(document.activeElement)) focus(key);
  }

  function setStage(stage, message) {
    const { quote, note, gate, spoiler, actions, alert } = draft;
    draft.stage = stage;
    const editing = stage === "edit";
    quote.area.readOnly = note.area.readOnly = !editing;
    gate.disabled = !editing;
    spoiler.disabled = !editing || !reading().checkpoints.length;
    alert.textContent = message ?? "";
    alert.hidden = !message;
    const discard = act("Discard", () => {
      if (size(note.area.value) && !confirm("Discard this draft? Nothing has been shared.")) return;
      endDraft();
      announce("Draft discarded. Nothing was shared.");
      (find("tools:refresh") ?? root.closest("aside")?.querySelector("h2"))?.focus();
    }, "draft:discard");
    if (stage === "edit") {
      actions.replaceChildren(act("Review before posting", review, "draft:review", { class: "primary" }), discard);
    } else if (stage === "review") {
      const values = { quote: quote.area.value, body: note.area.value, spoiler: spoiler.checked, checkpointID: gate.value };
      const question = node("h4", { tabindex: "-1", "data-key": "draft:confirm" }, "Post this to the club?");
      actions.replaceChildren(node("div", { class: "talk-confirm", role: "group", "aria-label": "Confirm posting" }, question,
        node("p", {}, audienceOf(values, reading().checkpoints)),
        node("p", { class: "quiet" }, "It is posted under your name with the quote above. Your saved place and reading progress are not part of it."),
        node("div", { class: "row" }, act("Post to the club", () => post(values), "draft:post", { class: "primary" }),
          act("Keep editing", () => { setStage("edit"); note.area.focus(); }, "draft:edit"))));
      question.focus();
    } else {
      actions.replaceChildren(...[stage === "copy" && act("Reload the book", () => location.reload(), "draft:reload", { class: "primary" }), discard].filter(Boolean));
      alert.focus();
    }
  }

  function review() {
    const { quote, note, gate, spoiler, gateProblem } = draft;
    const problems = draftProblems({ quote: quote.area.value, body: note.area.value, spoiler: spoiler.checked, checkpointID: gate.value });
    quote.complain(problems.quote);
    note.complain(problems.body);
    gateProblem.textContent = problems.checkpoint ?? "";
    gateProblem.hidden = !problems.checkpoint;
    if (problems.checkpoint) gate.setAttribute("aria-invalid", "true");
    else gate.removeAttribute("aria-invalid");
    const wrong = problems.quote ? quote.area : problems.body ? note.area : problems.checkpoint ? gate : null;
    if (wrong) return wrong.focus();
    return setStage("review");
  }

  async function post(values) {
    let id;
    try {
      ({ id } = await api(base, "POST", momentRequest(values, draft.anchor)));
    } catch (error) {
      if (error.code === "copy_changed") {
        return setStage("copy", "The host replaced this club copy while you were writing, so this passage can no longer be linked. Nothing was posted. " +
          "Your words are still here to copy; reload to open the current copy and select the passage again.");
      }
      if (error.code === "read_archived") {
        setStage("closed", "This reading was archived while you were writing, so new conversations are closed. Nothing was posted. Your words are still here to copy.");
        return closedBy(error);
      }
      return setStage("edit", error.message + " Nothing was posted.");
    }
    endDraft();
    book.deselect();
    currentID = id;
    expanded.add(id);
    announce("Conversation posted to the club.");
    await refresh().catch(() => {});
    focus(id + ":title");
    return undefined;
  }

  function endDraft() {
    draft = null;
    composeBox.hidden = true;
    composeBox.replaceChildren();
  }

  function startDraft(selection, anchor, carried = "") {
    const steps = reading().checkpoints;
    const { quote: words, shortened, selected } = quoteFrom(selection.text);
    const title = node("h3", { id: "talk-compose-title", tabindex: "-1", "data-key": "draft:title" }, "Discuss this passage");
    const quote = limited("Quote from the book", limits.quote, 4, "draft:quote");
    quote.area.value = words;
    quote.tally();
    const note = limited("What do you want to say about it?", limits.body, 4, "draft:body");
    note.area.value = carried;
    note.tally();
    const gate = node("select", { "data-key": "draft:checkpoint" }, node("option", { value: "" }, steps.length ? "Choose a checkpoint" : "This reading has no checkpoints"),
      steps.map(({ id, label }) => node("option", { value: id }, label)));
    gate.value = gateFor(steps, completed(), selection.fraction, selection.away) ?? "";
    const gateField = field("Checkpoint this belongs to", gate);
    const gateProblem = node("p", { class: "problem", id: gate.id + "-problem", hidden: true });
    gate.setAttribute("aria-describedby", gateProblem.id);
    const spoiler = node("input", { type: "checkbox", "data-key": "draft:spoiler" });
    spoiler.checked = steps.length > 0;
    const alert = node("p", { class: "problem", role: "alert", tabindex: "-1", hidden: true });
    const swap = node("div", { class: "talk-swap", hidden: true });
    draft = { anchor, title, quote, note, gate, gateProblem, spoiler, alert, swap, actions: node("div", { class: "talk-actions" }) };
    composeBox.replaceChildren(...[title,
      node("p", { class: "quiet" }, [selection.chapter && "From “" + selection.chapter + "”", reading().read.title].filter(Boolean).join(" · ")),
      swap,
      shortened && node("p", { class: "talk-cut" }, `You selected ${selected} characters and a quote holds ${limits.quote}, so the quote below was shortened where the “…” is. ` +
        "The conversation still points at everything you selected. Edit the quote if you would rather keep a different part."),
      ...quote.nodes, ...note.nodes, gateField, gateProblem,
      node("label", { class: "check" }, spoiler, node("span", {}, "Hide as a spoiler until members check in there")),
      node("p", { class: "quiet" }, steps.length ?
        "Spoiler protection is on unless you turn it off. Members who haven’t checked in at the checkpoint see that a hidden moment exists, not its words or where it is." :
        "This reading has no checkpoints, so nothing can be held back as a spoiler: every member will see this straight away."),
      alert, draft.actions].filter(Boolean));
    setStage("edit");
    composeBox.hidden = false;
  }

  function compose(selection) {
    if (!canStart()) {
      announce(archived ? "This reading is archived, so new conversations are closed." : "Join this club to start a conversation.", true);
      return;
    }
    const anchor = anchorFor(copy, fileIndex, selection.locator);
    if (!anchor) {
      announce("This selection can’t be linked to a conversation. Select text inside one chapter and try again.", true);
      return;
    }
    if (!draft || (draft.anchor.locator !== anchor.locator && draft.stage === "edit" && !size(draft.note.area.value))) {
      startDraft(selection, anchor);
    } else if (draft.anchor.locator !== anchor.locator && draft.stage === "edit") {
      draft.swap.replaceChildren(node("p", {}, "You are already writing about another passage."),
        act("Move my note to the new selection", () => {
          startDraft(selection, anchor, draft.note.area.value);
          draft.title.focus();
        }, "draft:swap"));
      draft.swap.hidden = false;
    }
    openPanel();
    draft.title.focus();
    composeBox.scrollIntoView({ block: "start" });
  }

  paint();

  return {
    element: root,
    canStart,
    compose,
    refresh,
    opened() {
      poller.touch();
      if (Date.now() - loadedAt > 5000) load().catch(() => {});
    },
    closed: () => poller.pause(),
    visibility() {
      if (document.visibilityState === "visible") poller.wake();
      else poller.pause();
    },
    openPassage(locator) {
      const match = moments().find((moment) => placeOf(moment, copy, fileIndex) === "here" && moment.passage.locator === locator);
      if (!match) return;
      currentID = match.id;
      expanded.add(match.id);
      openPanel();
      paint();
      syncMarks();
      focus(match.id + ":title");
    },
    // `detail` was fetched without reveal; null means the moment is gone.
    async link(detail) {
      if (!detail) {
        linkNote = "The linked conversation is unavailable. It may have been removed, or its author may not be visible to you.";
        openPanel();
        return paint();
      }
      const { replies, after, ...moment } = detail;
      pinned = moment;
      threads.set(moment.id, { replies, after, pages: 1 });
      currentID = moment.id;
      expanded.add(moment.id);
      paint();
      syncMarks();
      if (placeOf(moment, copy, fileIndex) !== "here") {
        openPanel();
        return focus(moment.id + ":title");
      }
      // On a small screen the page comes first; Discuss holds the conversation.
      if (beside()) {
        openPanel();
        focus(moment.id + ":title");
      }
      return show(moment);
    },
  };
}
