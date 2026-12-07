// The checkpoint map, quiet-room host controls, the next-book plan and the scrapbook's chapters.
import { browserZone, zonedDateTime } from "/planning.mjs";

const dayMs = 86_400_000;
const chipLimit = 8;
const queueLimit = 12;
const startOfDay = (ms) => new Date(ms).setHours(0, 0, 0, 0);
const percent = (fraction) => Math.round(fraction * 100) + "%";

const phaseNames = { open: "Gathering", reading: "Quiet reading", discussion: "Discussion", ended: "Session ended" };
const phaseNotes = {
  open: "The room is open. The host starts the quiet reading timer when everyone is ready.",
  reading: "Read your own copy in companionable quiet. Nothing about your reading is tracked or shown.",
  discussion: "Quiet time is over. Talk it through in the club discussion.",
  ended: "This session has ended.",
};

export function createTogether(ui) {
  const { api, node, title, quiet, panel, line, badge, input, area, choices, button, form, draftForm, drafts, toast, render, has, count, emptyState,
    memberAvatar, refocus, dateInputValue, me } = ui;
  let editingNomination;
  let datingEntry;
  let minutes = { reading: "25", discussion: "" };

  function reset() {
    editingNomination = undefined;
    datingEntry = undefined;
    minutes = { reading: "25", discussion: "" };
  }

  const time = (ms, text) => node("time", { datetime: new Date(ms).toISOString() }, text);
  const calendarDay = (ms, now) => new Intl.DateTimeFormat(undefined, { weekday: "short", month: "short", day: "numeric",
    ...(new Date(ms).getFullYear() === new Date(now).getFullYear() ? {} : { year: "numeric" }) }).format(ms);

  function distance(ms, now) {
    const days = Math.round((startOfDay(ms) - startOfDay(now)) / dayMs);
    const relative = new Intl.RelativeTimeFormat(undefined, { numeric: "auto" });
    if (Math.abs(days) < 14) return relative.format(days, "day");
    if (Math.abs(days) < 63) return relative.format(Math.round(days / 7), "week");
    return relative.format(Math.round(days / 30), "month");
  }

  const dated = (ms, now) => [time(ms, calendarDay(ms, now)), " · " + distance(ms, now)];

  // A stale write means the screen is out of date, so it is rebuilt before the error is reported.
  async function fresh(action) {
    try {
      return await action();
    } catch (error) {
      if (error.status === 409 || error.status === 404) await render();
      throw error;
    }
  }

  // What was typed is put back as the draft before the rebuild.
  async function freshKeeping(key, data, action) {
    try {
      return await action();
    } catch (error) {
      if (error.status === 409 || error.status === 404) {
        drafts.set(key, Object.fromEntries(data));
        await render();
      }
      throw error;
    }
  }

  function readerChips(readers, labelText) {
    return node("div", { class: "stop-readers" },
      node("ul", { class: "reader-chips", "aria-label": labelText }, readers.slice(0, chipLimit).map((reader) =>
        node("li", { class: "reader-chip" + (reader.isMe ? " me" : "") }, memberAvatar(reader.accountID, reader.name),
          node("span", {}, reader.isMe ? reader.name + " (you)" : reader.name, reader.fraction != null && " · " + percent(reader.fraction))))),
      readers.length > chipLimit && quiet("and " + count(readers.length - chipLimit, "more reader") + ", named in the list below"));
  }

  function readingMap(data, { member, manager, discuss, checkIn, openSession }) {
    const { checkpoints, readers, viewer, upcoming, serverTime: now } = data;
    const closed = data.read.closedAt != null;
    const byStop = new Map(checkpoints.map(({ id }) => [id, []]));
    const settingOut = [];
    let keptPrivate = 0;
    for (const reader of readers) {
      if (byStop.has(reader.checkpointID)) byStop.get(reader.checkpointID).push(reader);
      else if (reader.fraction != null) settingOut.push(reader);
      else keptPrivate++;
    }
    const privateNote = keptPrivate > 0 && count(keptPrivate, "member keeps", "members keep") + " their place to themselves. Sharing is always a choice.";
    const mine = checkpoints.findIndex(({ id }) => id === viewer.checkpointID);
    const stop = (step, index) => {
      const reached = member && index <= mine;
      const next = member && !closed && index === mine + 1;
      const here = byStop.get(step.id);
      return node("li", { class: "stop" + (reached ? " reached" : "") + (next ? " next" : ""), "aria-current": next ? "step" : undefined },
        node("span", { class: "stop-mark", "aria-hidden": "true" }, reached ? "✓" : String(index + 1)),
        node("div", { class: "stop-body" },
          node("h3", {}, node("span", { class: "sr-only" }, "Checkpoint " + (index + 1) + ": "), step.label),
          node("p", { class: "quiet" }, step.dueAt ? ["Planned for ", dated(step.dueAt, now)] : "No date set",
            reached && " · You checked in here", next && " · Your next checkpoint"),
          here.length > 0 && readerChips(here, "Readers whose latest check-in is " + step.label),
          quiet(step.reachedCount ? count(step.reachedCount, "reader has", "readers have") + " checked in here or further on." : "Nobody has checked in here yet."),
          line(button("Discuss", () => discuss(step), { "aria-label": "Discuss " + step.label, "data-focus": "discuss:" + step.id }),
            member && !closed && !reached && button("Check in here", () => checkIn(step), { "aria-label": "Check in at " + step.label }))));
    };
    const start = (settingOut.length > 0 || keptPrivate > 0) && node("li", { class: "stop start" },
      node("span", { class: "stop-mark", "aria-hidden": "true" }, "◦"),
      node("div", { class: "stop-body" }, node("h3", {}, "Setting out"),
        settingOut.length > 0 && readerChips(settingOut, "Readers sharing a percentage before their first check-in"),
        privateNote && quiet(privateNote)));
    const placed = readers.filter((reader) => byStop.has(reader.checkpointID) || reader.fraction != null);
    const labels = new Map(checkpoints.map(({ id, label }) => [id, label]));
    const asList = placed.length > 0 && node("details", { class: "map-list" }, node("summary", {}, "Read the map as a list"),
      node("div", { class: "scroll", tabindex: "0", role: "region", "aria-label": "Shared places, reader by reader" },
        node("table", { class: "answers" },
          node("thead", {}, node("tr", {}, ["Reader", "Latest check-in", "Shared percentage"].map((text) => node("th", { scope: "col" }, text)))),
          node("tbody", {}, placed.map((reader) => node("tr", {}, node("th", { scope: "row" }, reader.isMe ? reader.name + " (you)" : reader.name),
            node("td", {}, labels.get(reader.checkpointID) ?? "None yet"), node("td", {}, reader.fraction != null ? percent(reader.fraction) : "Not shared")))))),
      privateNote && quiet(privateNote));
    const dates = node("section", { class: "map-dates", "aria-labelledby": "map-dates-heading" }, node("h3", { id: "map-dates-heading" }, "Coming up"),
      upcoming.length ? node("ul", { class: "rows compact" }, upcoming.map((item) => item.kind === "session" ?
        node("li", {}, node("strong", {}, item.title), node("p", { class: "quiet" }, "Session · ", time(item.at, zonedDateTime(item.at, browserZone()))),
          has("reading-sessions") && button("Open session", () => openSession(item.eventID), { "aria-label": "Open the session " + item.title })) :
        node("li", {}, node("strong", {}, item.label), node("p", { class: "quiet" }, "Checkpoint · ", dated(item.at, now))))) :
        quiet(closed ? "This reading is finished." : manager ? "No dates are coming up. Date the checkpoints from Plans, or schedule a session." : "No dates are coming up yet."));
    return node("section", { class: "panel map", "aria-labelledby": "map-heading" },
      node("div", { class: "between" },
        node("div", {}, node("span", { class: "eyebrow" }, closed ? "Where the club finished" : "Reading map"),
          node("h2", { id: "map-heading" }, closed ? "The route through this book" : "Where the club is")),
        node("span", { class: "map-glyph", "aria-hidden": "true" }, "🧭")),
      quiet("Checkpoints in reading order. The map shows check-ins and any percentage a member chose to share, and nothing else about anyone’s reading."),
      node("div", { class: "map-layout" },
        node("div", {},
          (start || checkpoints.length > 0) && node("ol", { class: "trail", "aria-label": "Checkpoints in reading order" }, start, checkpoints.map(stop)),
          !checkpoints.length && emptyState("🧭", "No checkpoints on the map yet", manager ? "Add checkpoints below to lay out the route." : "The host hasn’t set checkpoints for this book yet.")),
        dates),
      data.truncated && quiet("Showing " + readers.length + " of " + data.readerCount + " readers."),
      asList,
      member && !closed && quiet(viewer.sharing ? "You are sharing your percentage with the club. You can stop below at any time." :
        "Your check-ins appear on the map. A percentage appears only if you share it below."));
  }

  function passageNote(club, moment) {
    const passage = moment.passage;
    if (!passage) return null;
    if (!passage.current || !Number.isInteger(passage.fileIndex)) return quiet("Marked in an earlier club copy, so it can’t be opened in the book.");
    if (!has("passage-moments")) return null;
    const href = "/reader/#" + new URLSearchParams({ club: club.id, read: moment.readID, file: passage.fileIndex, moment: moment.id });
    return node("p", { class: "passage-link" }, node("a", { class: "copy-download", href, "aria-label": "Open the passage " + moment.authorName + " marked, in the book" },
      "Open this passage in the book"));
  }

  function roomChange(room, now) {
    const left = room.phaseEndsAt && Math.max(1, Math.round((room.phaseEndsAt - now) / 60_000));
    switch (room.phase) {
      case "reading": return "Quiet reading has started" + (left ? ", " + count(left, "minute") + "." : ".");
      case "discussion": return "Quiet time is over. The discussion is open.";
      case "open": return "The room is open again.";
      default: return "The session has ended.";
    }
  }

  function roomHost(room, set) {
    const field = (kind, text, required) => {
      const control = input(text, "minutes", { type: "number", min: 1, max: 180, step: 1, inputmode: "numeric", value: minutes[kind], required });
      control.querySelector("input").addEventListener("input", (event) => { minutes[kind] = event.target.value; });
      return control;
    };
    return node("fieldset", { class: "room-host" }, node("legend", {}, "Host controls"),
      quiet("Everyone in the room sees the same timer. It never runs past the end of the session, and nothing changes phase unless you or the timer does it."),
      node("div", { class: "pair" },
        form(room.phase === "reading" ? "Restart quiet reading" : "Start quiet reading", (data) => set("reading", Number(data.get("minutes"))),
          field("reading", "Quiet reading, in minutes", true)),
        form(room.phase === "reading" ? "End quiet time, open discussion" : room.phase === "discussion" ? "Restart discussion" : "Open discussion",
          (data) => set("discussion", data.get("minutes") ? Number(data.get("minutes")) : null),
          field("discussion", "Discussion timer, in minutes (blank for none)", false))),
      room.phase !== "open" && line(button("Back to gathering", () => set("open", null))));
  }

  async function nextBook(club, { manager: hostView, member, observerNote, startWinner, startEntry }) {
    const base = "clubs/" + club.id;
    const data = await api(base + "/next");
    const { nominations, polls } = data;
    const manager = data.canManage ?? hostView;
    const queue = has("read-queue") && Array.isArray(data.queue) ? data.queue : null;
    const reasons = has("nomination-reasons");
    const now = Date.now();
    const myID = me().id;
    const nomination = (id) => nominations.find((book) => book.id === id);
    const queued = new Set((queue ?? []).map(({ nominationID }) => nominationID));
    const room = queue && queue.length < queueLimit;
    const openPoll = polls.find(({ closedAt }) => closedAt == null);
    if (!nominations.some(({ id }) => id === editingNomination)) editingNomination = undefined;
    if (!queue?.some(({ id }) => id === datingEntry)) datingEntry = undefined;

    const plan = async (body) => {
      const { id } = await fresh(() => api(base + "/queue", "POST", body));
      refocus("queue-date:" + id);
      await render();
      toast("Added to the planned books. Set the date you intend to start, if you have one.");
    };

    const reorder = async (entry, index, delta) => {
      const ids = queue.map(({ id }) => id);
      ids.splice(index, 1);
      ids.splice(index + delta, 0, entry.id);
      await fresh(() => api(base + "/queue/order", "PUT", { entryIDs: ids }));
      const [first, second] = delta < 0 ? ["up", "down"] : ["down", "up"];
      refocus("queue-" + first + ":" + entry.id, "queue-" + second + ":" + entry.id);
      await render();
      toast("“" + entry.title + "” is now number " + (index + delta + 1) + " of " + ids.length + ".");
    };

    const dateForm = (entry) => {
      const close = () => { datingEntry = undefined; refocus("queue-date:" + entry.id); return render(); };
      const limit = new Date(now);
      limit.setFullYear(limit.getFullYear() + 2);
      return node("div", { "data-dismiss": true }, form("Save date", async (fields) => {
        const value = fields.get("date");
        const intendedStartAt = value ? new Date(value + "T12:00:00").getTime() : null;
        if (value && !Number.isFinite(intendedStartAt)) throw new Error("Choose a date.");
        await fresh(() => api(base + "/queue/" + entry.id, "PATCH", { intendedStartAt }));
        datingEntry = undefined;
        refocus("queue-date:" + entry.id);
        await render();
        toast(value ? "Date saved." : "Date cleared.");
      }, input("Intended start for " + entry.title + " (blank for no date)", "date",
        { type: "date", value: dateInputValue(entry.intendedStartAt), max: dateInputValue(limit.getTime()), "data-focus": "queue-date-field:" + entry.id }),
      button("Cancel", close, { "data-cancel": true })));
    };

    const queueEntry = (entry, index) => node("li", { class: "queue-entry" },
      node("span", { class: "queue-position", "aria-hidden": "true" }, String(index + 1)),
      node("div", { class: "stack" },
        node("div", {}, node("h3", {}, node("span", { class: "sr-only" }, "Number " + (index + 1) + ": "), entry.title), entry.author && quiet(entry.author)),
        node("p", { class: "quiet" }, entry.source === "poll" ? "Chosen by vote" + (entry.votes != null ? " · " + count(entry.votes, "vote") : "") : "Added by the host", " · ",
          entry.intendedStartAt ? ["Planned to start ", dated(entry.intendedStartAt, now)] : "No start date yet"),
        entry.reason && node("blockquote", { class: "pre" }, entry.reason),
        manager && line(
          button("Move up", () => reorder(entry, index, -1), { disabled: index === 0, "data-focus": "queue-up:" + entry.id,
            "aria-label": "Move " + entry.title + " up" + (index ? ", to number " + index : "") }),
          button("Move down", () => reorder(entry, index, 1), { disabled: index === queue.length - 1, "data-focus": "queue-down:" + entry.id,
            "aria-label": "Move " + entry.title + " down" + (index < queue.length - 1 ? ", to number " + (index + 2) : "") }),
          button(entry.intendedStartAt ? "Change date" : "Set date", () => {
            datingEntry = datingEntry === entry.id ? undefined : entry.id;
            refocus(datingEntry ? "queue-date-field:" + entry.id : "queue-date:" + entry.id);
            return render();
          }, { "aria-expanded": String(datingEntry === entry.id), "data-focus": "queue-date:" + entry.id,
            "aria-label": (entry.intendedStartAt ? "Change the date for " : "Set a date for ") + entry.title }),
          button("Start reading", () => startEntry(entry), { class: "primary", "aria-label": "Start reading " + entry.title + " now" }),
          button("Remove", async () => {
            if (!confirm("Remove “" + entry.title + "” from the planned books? Its nomination and any votes stay.")) return;
            await fresh(() => api(base + "/queue/" + entry.id, "DELETE"));
            await render();
            toast("Removed from the planned books.");
          }, { class: "danger", "aria-label": "Remove " + entry.title + " from the planned books" })),
        manager && datingEntry === entry.id && dateForm(entry)));

    const queueSection = queue && node("section", { class: "panel", "aria-labelledby": "queue-heading" },
      node("h2", { id: "queue-heading" }, "Planned books"),
      quiet("What this club intends to read next, in order. Dates are plans, not timers: a book starts only when the host starts it."),
      queue.length ? node("ol", { class: "queue" }, queue.map(queueEntry)) :
        emptyState("📚", "No planned books yet", manager ? "Add a vote’s winner or any nomination below, then give it the date you intend to start." :
          "The host adds books here after a vote, or straight from the nominations."),
      manager && !room && quiet("The plan holds up to " + queueLimit + " books. Start or remove one to add another."));

    const editForm = (book) => {
      const key = "nomination:" + book.id;
      const close = () => { editingNomination = undefined; drafts.delete(key); refocus("nomination-edit:" + book.id); return render(); };
      return node("div", { "data-dismiss": true, "data-draft": key }, draftForm(key, "Save nomination", async (fields) => {
        const body = { reason: fields.get("reason").trim() || null, ...(book.locked ? {} : { name: fields.get("name"), author: fields.get("author").trim() || null }) };
        await freshKeeping(key, fields, () => api(base + "/nominations/" + book.id, "PATCH", body));
        editingNomination = undefined;
        refocus("nomination-edit:" + book.id);
        await render();
        toast("Nomination saved.");
      }, !book.locked && input("Book title", "name", { value: book.name, maxlength: 160, required: true }),
      !book.locked && input("Author", "author", { value: book.author ?? "", maxlength: 120 }),
      area("Why this book? (optional)", "reason", book.reason ?? "", { maxlength: 500, class: "short", "data-focus": "nomination-reason:" + book.id }),
      book.locked && quiet("The title and author are fixed now that this book is in a vote or planned. Your reason can still change."),
      button("Cancel", close, { "data-cancel": true })));
    };

    const nominationRow = (book) => {
      const own = book.isMine ?? book.accountID === myID;
      const planned = queued.has(book.id);
      const inVote = Boolean(openPoll?.optionIDs.includes(book.id));
      const awaitingStart = polls.some((poll) => poll.closedAt != null && poll.winnerID === book.id && !poll.startedReadID);
      const alreadyRead = club.reads.some((read) => read.title === book.name && (read.author ?? null) === (book.author ?? null));
      const editing = editingNomination === book.id;
      return node("li", {},
        node("strong", {}, book.name),
        quiet([book.author, book.memberName && "Suggested by " + book.memberName, book.editedAt && "edited"].filter(Boolean).join(" · ")),
        !editing && book.reason && node("blockquote", { class: "pre" }, book.reason),
        (planned || inVote) && node("p", {}, planned && badge("Planned"), inVote && badge("In the current vote")),
        editing ? editForm(book) : line(
          reasons && own && member && button(book.reason ? "Edit" : "Add a reason", () => {
            editingNomination = book.id;
            refocus("nomination-reason:" + book.id);
            return render();
          }, { "data-focus": "nomination-edit:" + book.id, "aria-label": (book.reason ? "Edit your nomination of " : "Add a reason to your nomination of ") + book.name }),
          manager && room && !planned && !inVote && !awaitingStart && !alreadyRead && button("Add to planned books",
            () => plan({ nominationID: book.id, pollID: null, intendedStartAt: null }), { "aria-label": "Add " + book.name + " to the planned books" }),
          book.locked === false && ((own && member) || manager) && button(own ? "Remove" : "Remove nomination", async () => {
            if (!confirm(own ? "Remove your nomination of “" + book.name + "”?" : "Remove the nomination of “" + book.name + "”" + (book.memberName ? " by " + book.memberName : "") + "?")) return;
            await fresh(() => api(base + "/nominations/" + book.id, "DELETE"));
            drafts.delete("nomination:" + book.id);
            await render();
            toast("Nomination removed.");
          }, { class: "danger", "aria-label": "Remove the nomination of " + book.name })));
    };

    const nominate = member ? draftForm("nominate:" + club.id, "Nominate a book", async (fields) => {
      const reason = reasons ? fields.get("reason").trim() : "";
      await api(base + "/nominations", "POST", { name: fields.get("name"), author: fields.get("author") || null, ...(reason ? { reason } : {}) });
      await render();
      toast("Nomination added.");
    }, input("Book title", "name", { maxlength: 160, required: true }), input("Author", "author", { maxlength: 120 }),
    reasons && area("Why this book? (optional)", "reason", "", { maxlength: 500, class: "short", placeholder: "A sentence or two for the club" })) : observerNote();

    const pollPanel = (poll) => {
      const open = !poll.closedAt && (!poll.closesAt || poll.closesAt > now);
      const votesFor = (id) => poll.votes.filter(({ nominationID }) => nominationID === id);
      const top = Math.max(...poll.optionIDs.map((id) => votesFor(id).length));
      const leaders = poll.optionIDs.filter((id) => votesFor(id).length === top);
      const winner = nomination(poll.winnerID);
      const planned = winner && queued.has(winner.id);
      return panel(title(poll.name), node("ul", { class: "rows" }, poll.optionIDs.map((id) => {
        const book = nomination(id);
        const voters = votesFor(id);
        return node("li", {}, open && member ? button("Vote for " + book.name, async () => {
          await api(base + "/polls/" + poll.id + "/vote", "PUT", { nominationID: id });
          await render();
        }, { "aria-pressed": String(voters.some(({ accountID }) => accountID === myID)) }) : node("strong", {}, book.name),
        book.reason && node("blockquote", { class: "pre" }, book.reason),
        quiet(count(voters.length, "vote") + (voters.length ? " · " + voters.map(({ memberName }) => memberName).join(", ") : "")));
      })), winner && quiet("Next pick: " + winner.name),
      manager && !poll.closedAt && form("Close vote", async (fields) => {
        await api(base + "/polls/" + poll.id + "/close", "POST", { winnerID: fields.get("winner") ?? null });
        await render();
      }, leaders.length > 1 && choices("Break the tie", "winner", leaders.map((id) => [id, nomination(id).name]), leaders[0])),
      winner && planned && quiet("In the planned books above. Start it from there."),
      winner && manager && !poll.startedReadID && !planned && line(
        room && button("Add " + winner.name + " to planned books", () => plan({ nominationID: winner.id, pollID: poll.id, intendedStartAt: null })),
        button("Start " + winner.name, () => startWinner(winner, poll))));
    };

    return node("div", { class: "stack" }, queueSection,
      panel(title("Nominations"),
        quiet("Nominations, reasons and votes are seen only by this club’s members and the instance’s administrators. Votes are shown under each member’s club name."),
        nominations.length ? node("ul", { class: "rows" }, nominations.map(nominationRow)) : quiet("No nominations yet."),
        nominate),
      manager && nominations.length >= 2 && !openPoll && panel(title("Start a vote"), form("Open vote", async (fields) => {
        await api(base + "/polls", "POST", { name: fields.get("name"), optionIDs: fields.getAll("option") });
        await render();
      }, input("Poll title", "name", { maxlength: 100, required: true }), nominations.map(({ id, name }) => input(name, "option", { type: "checkbox", value: id })))),
      polls.map(pollPanel));
  }

  function chapters(entries) {
    const shown = entries.filter(Boolean);
    const open = (id) => () => {
      const heading = document.getElementById(id);
      heading.scrollIntoView({ behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth", block: "start" });
      heading.focus({ preventScroll: true });
    };
    return [
      node("nav", { class: "contents", "aria-label": "Scrapbook chapters" }, node("ol", {}, shown.map(({ id, heading }) => node("li", {}, button(heading, open(id), { class: "link" }))))),
      shown.map(({ id, heading, body }, index) => node("section", { class: "chapter", "aria-labelledby": id },
        node("header", {}, node("span", { class: "eyebrow" }, "Chapter " + (index + 1)), node("h2", { id, tabindex: "-1" }, heading)), body)),
    ];
  }

  function pullQuote(moment, ...footer) {
    return node("figure", { class: "pull-quote" }, node("blockquote", { class: "pre" }, moment.quote),
      node("figcaption", {}, ["Kept by " + moment.authorName, moment.checkpointLabel && "at " + moment.checkpointLabel].filter(Boolean).join(" · ")),
      moment.body && node("p", { class: "pre" }, moment.body), footer);
  }

  return { reset, readingMap, passageNote, phaseNames, phaseNotes, roomChange, roomHost, nextBook, chapters, pullQuote, dated, time };
}
