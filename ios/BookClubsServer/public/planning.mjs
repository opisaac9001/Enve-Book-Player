const dayMs = 86_400_000;
const formatters = new Map();
const pad = (number, width = 2) => String(number).padStart(width, "0");

export const browserZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone;

function formatter(zone) {
  let value = formatters.get(zone);
  if (!value) {
    value = new Intl.DateTimeFormat("en-US", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric",
      hour: "numeric", minute: "numeric", second: "numeric" });
    formatters.set(zone, value);
  }
  return value;
}

function wallClock(ms, zone) {
  return Object.fromEntries(formatter(zone).formatToParts(ms).filter(({ type }) => type !== "literal").map(({ type, value }) => [type, Number(value)]));
}

const offsetAt = (ms, zone) => {
  const { year, month, day, hour, minute, second } = wallClock(ms, zone);
  return Date.UTC(year, month - 1, day, hour, minute, second) - Math.floor(ms / 1000) * 1000;
};

// Same policy as the server: a repeated wall-clock time is its earlier instant, a skipped one moves past the gap.
function zonedTime(local, zone) {
  const before = offsetAt(local - dayMs, zone);
  const after = offsetAt(local + dayMs, zone);
  const matches = [local - before, local - after].filter((candidate) => offsetAt(candidate, zone) === local - candidate);
  return matches.length ? Math.min(...matches) : local - before;
}

export function fromZonedInput(value, zone) {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/u.exec(value ?? "");
  if (!match) return NaN;
  return zonedTime(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]), Number(match[4]), Number(match[5])), zone);
}

export function toZonedInput(ms, zone) {
  const { year, month, day, hour, minute } = wallClock(ms, zone);
  return `${pad(year, 4)}-${pad(month)}-${pad(day)}T${pad(hour)}:${pad(minute)}`;
}

export const zoneLabel = (zone) => zone.replaceAll("_", " ");

export function zonedDateTime(ms, zone) {
  return new Intl.DateTimeFormat(undefined, { weekday: "short", month: "short", day: "numeric", hour: "numeric", minute: "2-digit", timeZone: zone, timeZoneName: "short" }).format(ms);
}

function zoneOptions(selected) {
  let known = [];
  try { known = Intl.supportedValuesOf("timeZone"); } catch { /* older browsers offer the local zone and UTC */ }
  return [...new Set([selected, browserZone(), "UTC", ...known].filter(Boolean))].map((zone) => [zone, zoneLabel(zone)]);
}

const answerNames = { yes: "Yes", maybe: "If needed", no: "No" };
const sessionLeads = [[15, "15 minutes before"], [30, "30 minutes before"], [60, "1 hour before"], [120, "2 hours before"], [360, "6 hours before"], [720, "12 hours before"], [1440, "1 day before"]];
const checkpointLeads = [[1, "1 hour before"], [3, "3 hours before"], [12, "12 hours before"], [24, "1 day before"], [48, "2 days before"], [72, "3 days before"], [168, "1 week before"]];

export function createPlanning(ui) {
  const { api, node, title, quiet, panel, line, list, badge, input, area, choices, group, button, form, draftForm, drafts, isDirty, toast, render,
    perform, count, duration, emptyState } = ui;
  let openAnswers;
  let focusPoll;
  let pollTimes = 3;

  function reset() {
    openAnswers = undefined;
    focusPoll = undefined;
    pollTimes = 3;
  }

  const localZone = browserZone();
  const time = (ms, zone = localZone) => node("time", { datetime: new Date(ms).toISOString() }, zonedDateTime(ms, zone));
  const optionTime = (ms, zone) => zone === localZone || zonedDateTime(ms, zone) === zonedDateTime(ms, localZone) ? time(ms) :
    [time(ms), node("span", { class: "quiet" }, " · " + zonedDateTime(ms, zone))];
  const zoneField = (text, selected) => choices(text, "zone", zoneOptions(selected), selected);
  const zoneNote = () => quiet("Times are shown in your time zone, " + zoneLabel(localZone) + ".");

  // A stale write means the screen is out of date, so it is rebuilt before the error is reported.
  async function fresh(action) {
    try {
      return await action();
    } catch (error) {
      if (error.status === 409 || error.status === 404) await render();
      throw error;
    }
  }

  function leaders(poll) {
    if (!poll.respondentCount) return new Set();
    const score = ({ counts }) => counts.yes * 1000 + counts.maybe;
    const best = Math.max(...poll.options.map(score));
    return new Set(poll.options.filter((option) => score(option) === best && best > 0).map(({ id }) => id));
  }

  function availabilityForm(base, poll) {
    const best = leaders(poll);
    const answered = poll.options.some(({ mine }) => mine);
    return form(answered ? "Update my availability" : "Save my availability", async (data) => {
      const availability = Object.fromEntries(poll.options.map(({ id }) => [id, data.get("option-" + id)]).filter(([, value]) => value));
      if (!Object.keys(availability).length) throw new Error("Answer at least one time, or leave the poll unanswered.");
      await fresh(() => api(base + "/availability", "PUT", { availability }));
      toast("Availability saved.");
      await render();
    }, poll.options.map((option) => node("fieldset", { class: "option" },
      node("legend", {}, optionTime(option.startsAt, poll.timeZone), best.has(option.id) && [" ", badge("Works for most")]),
      node("div", { class: "swatches", role: "radiogroup", "aria-label": "Can you make " + zonedDateTime(option.startsAt, localZone) + "?" },
        Object.entries(answerNames).map(([value, text]) => node("label", {},
          node("input", { type: "radio", name: "option-" + option.id, value, checked: option.mine === value }), text))),
      quiet(tally(option.counts)))));
  }

  const tally = (counts) => [count(counts.yes, "yes", "yes"), counts.maybe + " if needed", counts.no + " no"].join(" · ");

  async function answersTable(base, poll) {
    const detail = await api(base);
    if (!detail.respondents.length) return quiet("Nobody has answered yet.");
    const marks = { yes: "Yes", maybe: "If needed", no: "No" };
    return node("div", { class: "scroll", tabindex: "0", role: "region", "aria-label": "Everyone’s answers for " + poll.title },
      node("table", { class: "answers" },
        node("thead", {}, node("tr", {}, node("th", { scope: "col" }, "Member"),
          detail.options.map((option) => node("th", { scope: "col" }, time(option.startsAt))))),
        node("tbody", {}, detail.respondents.map((person) => node("tr", {}, node("th", { scope: "row" }, person.name),
          detail.options.map((option) => {
            const answer = person.availability[option.id];
            return node("td", { class: answer ? "answer-" + answer : "answer-none" }, marks[answer] ?? "—");
          }))))));
  }

  function manageOpenPoll(base, poll, club) {
    const editKey = "meeting-poll-edit:" + poll.id;
    const shownDeadline = poll.closesAt ? toZonedInput(poll.closesAt, poll.timeZone) : "";
    return node("details", { open: isDirty(editKey) || undefined }, node("summary", {}, "Manage this poll"),
      node("div", { class: "stack" },
        scheduleButtons(base, poll, club),
        form("Add this time", async (data) => {
          const startsAt = fromZonedInput(data.get("time"), poll.timeZone);
          if (!Number.isFinite(startsAt)) throw new Error("Choose a date and time.");
          await fresh(() => api(base + "/options", "POST", { startsAt }));
          await render();
        }, input("Another time (" + zoneLabel(poll.timeZone) + ")", "time", { type: "datetime-local", required: true }),
        poll.options.length >= 12 && quiet("A poll offers up to 12 times.")),
        poll.options.length > 2 && node("div", {}, node("h4", {}, "Remove a time"), line(poll.options.map((option) =>
          button(zonedDateTime(option.startsAt, localZone), async () => {
            if (!confirm("Remove this time? Answers for it are discarded.")) return;
            await fresh(() => api(base + "/options/" + option.id, "DELETE"));
            await render();
          }, { class: "danger", "aria-label": "Remove " + zonedDateTime(option.startsAt, localZone) })))),
        node("div", {}, node("h4", {}, "Edit details"), draftForm(editKey, "Save poll", async (data) => {
          const zone = data.get("zone");
          const deadline = data.get("deadline");
          // The field shows the deadline in the poll's old zone, so it is only re-read, in the new zone, when it was edited.
          const change = deadline === shownDeadline ? {} : { closesAt: deadline ? fromZonedInput(deadline, zone) : null };
          await fresh(() => api(base, "PATCH", { title: data.get("title"), description: data.get("description").trim() || null, timeZone: zone,
            durationMinutes: Number(data.get("duration")), ...change }));
          toast("Poll updated.");
          await render();
        }, input("Title", "title", { value: poll.title, maxlength: 120, required: true }),
        area("Description", "description", poll.description ?? "", { maxlength: 2000 }),
        node("div", { class: "pair" }, zoneField("Time zone the times are planned in", poll.timeZone),
          input("Length in minutes", "duration", { type: "number", min: 15, max: 600, step: 5, value: poll.durationMinutes, required: true })),
        input("Answer by (optional)", "deadline", { type: "datetime-local", value: shownDeadline }))),
        line(button("Close voting without scheduling", async () => {
          if (!confirm("Stop collecting answers for “" + poll.title + "”? You can still schedule one of its times afterwards.")) return;
          await fresh(() => api(base + "/close", "POST", {}));
          await render();
        }), deleteButton(base, poll))));
  }

  function scheduleButtons(base, poll, club) {
    return node("div", {}, node("h4", {}, "Schedule the session"),
      quiet("Choosing a time creates a reading session, closes this poll and notifies the club."),
      line(poll.options.map((option) => button([zonedDateTime(option.startsAt, localZone), " · ", tally(option.counts)], async () => {
        if (!confirm("Schedule “" + poll.title + "” for " + zonedDateTime(option.startsAt, localZone) + "?")) return;
        const result = await fresh(() => api(base + "/close", "POST", { optionID: option.id }));
        toast("Session scheduled. Members can RSVP now.");
        if (result.eventID) return ui.openSession(club.id, result.eventID);
        await render();
      }, { "aria-label": "Schedule the session for " + zonedDateTime(option.startsAt, localZone) }))));
  }

  const deleteButton = (base, poll) => button("Delete poll", async () => {
    if (!confirm("Delete the poll “" + poll.title + "” and its answers? A session already scheduled from it stays.")) return;
    await fresh(() => api(base, "DELETE"));
    if (openAnswers === poll.id) openAnswers = undefined;
    await render();
  }, { class: "danger" });

  async function pollCard(club, poll, manager, member) {
    const base = "clubs/" + club.id + "/meeting-polls/" + poll.id;
    const open = poll.state === "open";
    const chosen = poll.options.find(({ id }) => id === poll.chosenOptionID);
    const card = node("article", { class: "card poll", id: "meeting-poll-" + poll.id, tabindex: "-1" },
      node("header", {}, node("div", {}, node("h3", {}, poll.title),
        quiet([duration(poll.durationMinutes), "planned in " + zoneLabel(poll.timeZone), count(poll.respondentCount, "member") + " answered",
          open && poll.closesAt && "answer by " + zonedDateTime(poll.closesAt, localZone)].filter(Boolean).join(" · "))),
      badge(poll.state === "scheduled" ? "Scheduled" : open ? "Collecting answers" : "Closed")),
      poll.description && node("p", { class: "pre" }, poll.description),
      chosen && node("p", {}, "Meeting ", time(chosen.startsAt), "."),
      poll.eventID && line(button("Open the session", () => ui.openSession(club.id, poll.eventID), { class: "primary", "aria-label": "Open the session for " + poll.title })),
      open && member ? availabilityForm(base, poll) : !chosen && list(poll.options.map((option) => node("div", {}, node("strong", {}, optionTime(option.startsAt, poll.timeZone)), quiet(tally(option.counts))))),
      node("div", { class: "actions" },
        open && member && poll.options.some(({ mine }) => mine) && button("Clear my answers", async () => {
          await fresh(() => api(base + "/availability", "DELETE"));
          await render();
        }),
        button(openAnswers === poll.id ? "Hide everyone’s answers" : "See everyone’s answers", () => {
          openAnswers = openAnswers === poll.id ? undefined : poll.id;
          return render();
        }, { "aria-expanded": String(openAnswers === poll.id) })),
      openAnswers === poll.id && await answersTable(base, poll),
      manager && open && manageOpenPoll(base, poll, club),
      manager && poll.state === "closed" && node("div", { class: "stack" }, scheduleButtons(base, poll, club), line(deleteButton(base, poll))),
      manager && poll.state === "scheduled" && line(deleteButton(base, poll)));
    if (focusPoll === poll.id) {
      focusPoll = undefined;
      setTimeout(() => { if (card.isConnected) { card.scrollIntoView({ block: "center" }); card.focus({ preventScroll: true }); } }, 60);
    }
    return card;
  }

  function newPollForm(club) {
    const key = "meeting-poll:" + club.id;
    const base = "clubs/" + club.id + "/meeting-polls";
    return draftForm(key, "Start the poll", async (data) => {
      const zone = data.get("zone");
      const options = [...new Set(Array.from({ length: pollTimes }, (_, index) => data.get("time-" + index)).filter(Boolean).map((value) => fromZonedInput(value, zone)))];
      if (options.some((value) => !Number.isFinite(value)) || options.length < 2) throw new Error("Offer at least two different times.");
      const deadline = data.get("deadline");
      const { id } = await api(base, "POST", { title: data.get("title"), description: data.get("description").trim() || null, timeZone: zone,
        durationMinutes: Number(data.get("duration")), ...(deadline ? { closesAt: fromZonedInput(deadline, zone) } : {}), options });
      pollTimes = 3;
      focusPoll = id;
      toast("Poll started. Members were notified.");
      await render();
    }, input("What are you meeting about?", "title", { maxlength: 120, required: true, placeholder: "Chapters 1 to 8" }),
    area("Details (optional)", "description", "", { maxlength: 2000 }),
    node("div", { class: "pair" }, zoneField("Time zone you are planning in", localZone),
      input("Length in minutes", "duration", { type: "number", min: 15, max: 600, step: 5, value: 60, required: true })),
    group("Times to offer", node("div", { class: "controls" }, Array.from({ length: pollTimes }, (_, index) =>
      input("Time " + (index + 1), "time-" + index, { type: "datetime-local", required: index < 2 })))),
    pollTimes < 12 && button("Add another time", () => { pollTimes++; return render(); }),
    input("Answer by (optional)", "deadline", { type: "datetime-local" }),
    quiet("Enter times in the zone you picked. Every member sees them converted to their own."));
  }

  async function meetingPolls(club, manager, member) {
    const { polls } = await api("clubs/" + club.id + "/meeting-polls");
    const active = polls.filter(({ state }) => state === "open");
    const settled = polls.filter(({ state }) => state !== "open");
    const cards = async (items) => node("ul", { class: "feed" }, await Promise.all(items.map(async (poll) => node("li", {}, await pollCard(club, poll, manager, member)))));
    return [
      panel(title("Find a time"), quiet("A poll collects who can make which time before a session is scheduled. Only this club’s members and instance administrators see the answers."),
        active.length ? await cards(active) : emptyState("🗓️", "No polls are open", manager ? "Start one below when the club needs to agree on a time." : "The host hasn’t asked for availability yet.")),
      manager && panel(title("Ask the club when it can meet"), newPollForm(club)),
      settled.length > 0 && panel(node("details", { open: settled.some(({ id }) => id === focusPoll || id === openAnswers) || undefined },
        node("summary", {}, count(settled.length, "earlier poll")), await cards(settled))),
    ];
  }

  function focusMeetingPoll(id) {
    focusPoll = id;
  }

  const describeTemplate = (template) => count(template.checkpoints.length, "checkpoint") + " · every " + count(template.intervalDays, "day");
  const linesOf = (value) => value.split("\n").map((entry) => entry.trim()).filter(Boolean);

  function scheduleFields(startLabel) {
    const tomorrow = toZonedInput(Date.now() + dayMs, localZone).slice(0, 11) + "19:00";
    return [input(startLabel, "starts", { type: "datetime-local", required: true, value: tomorrow }), zoneField("Time zone", localZone)];
  }

  function templateEditor(path, template) {
    const key = "plan-template:" + template.id;
    return node("details", { open: isDirty(key) || undefined }, node("summary", {}, "Edit or delete"),
      draftForm(key, "Save template", async (data) => {
        const labels = linesOf(data.get("checkpoints"));
        if (!labels.length) throw new Error("List at least one checkpoint.");
        // Chapter matching added by the apps is kept for every label that was not retyped.
        const checkpoints = labels.map((label) => ({ label, chapterKey: template.checkpoints.find((entry) => entry.label === label)?.chapterKey ?? null }));
        await fresh(() => api(path + "/" + template.id, "PATCH", { name: data.get("name"), description: data.get("description").trim() || null,
          intervalDays: Number(data.get("interval")), checkpoints }));
        toast("Template saved.");
        await render();
      }, input("Name", "name", { value: template.name, maxlength: 80, required: true }),
      area("Description", "description", template.description ?? "", { maxlength: 500 }),
      input("Days between checkpoints", "interval", { type: "number", min: 1, max: 90, value: template.intervalDays, required: true }),
      area("Checkpoints, one per line (up to 24)", "checkpoints", template.checkpoints.map(({ label }) => label).join("\n"), { required: true, maxlength: 2600 })),
      button("Delete template", async () => {
        if (!confirm("Delete the template “" + template.name + "”? Plans already applied from it are not changed.")) return;
        await fresh(() => api(path + "/" + template.id, "DELETE"));
        drafts.delete(key);
        await render();
      }, { class: "danger" }));
  }

  async function planScreen(club, reading) {
    const clubPath = "clubs/" + club.id + "/plan-templates";
    const [shared, own] = await Promise.all([api(clubPath), api("me/plan-templates")]);
    const all = [...shared.templates, ...own.templates];
    const active = reading && !reading.read.closedAt ? reading : null;
    const readBase = active && "clubs/" + club.id + "/reads/" + active.read.id;
    const steps = active?.checkpoints ?? [];
    const current = active ? panel(node("span", { class: "eyebrow" }, "Current reading"), title(active.read.title),
      steps.length ? list(steps.map((step) => node("div", { class: "between" }, node("strong", {}, step.label),
        step.dueAt ? time(step.dueAt) : quiet("No date")))) : quiet("This reading has no checkpoints yet. Apply a template below or add them on the Reading tab."),
      zoneNote()) :
      panel(title("No reading in progress"), quiet("Start a reading to date its checkpoints. Templates below can be prepared at any time."));
    const schedule = active && steps.length > 0 && panel(title("Set the dates"),
      quiet("Checkpoints are dated in order, at the same clock time on each date, even across a daylight-saving change. Discussion is not touched."),
      form("Set dates", async (data) => {
        const zone = data.get("zone");
        const startsAt = fromZonedInput(data.get("starts"), zone);
        if (!Number.isFinite(startsAt)) throw new Error("Choose when the first checkpoint is due.");
        const from = data.get("from");
        await fresh(() => api(readBase + "/plan/schedule", "PUT", { startsAt, intervalDays: Number(data.get("interval")), timeZone: zone, ...(from ? { fromCheckpointID: from } : {}) }));
        toast("Reading plan dated.");
        await render();
      }, node("div", { class: "controls" }, scheduleFields("First due date and time"),
        input("Days between checkpoints", "interval", { type: "number", min: 1, max: 90, value: 7, required: true }),
        choices("Start from", "from", [["", "The first checkpoint"], ...steps.slice(1).map((step) => [step.id, step.label])], ""))));
    const apply = active && panel(title("Add checkpoints from a template"),
      all.length ? form("Add to this reading", async (data) => {
        const zone = data.get("zone");
        const startsAt = fromZonedInput(data.get("starts"), zone);
        if (!Number.isFinite(startsAt)) throw new Error("Choose when the first new checkpoint is due.");
        const spacing = data.get("interval");
        const result = await fresh(() => api(readBase + "/plan/apply", "POST", { templateID: data.get("template"), startsAt, timeZone: zone,
          ...(spacing ? { intervalDays: Number(spacing) } : {}) }));
        toast("Added " + count(result.checkpoints.length, "checkpoint") + ".");
        await render();
      }, choices("Template", "template", all.map((template) => [template.id, (template.scope === "club" ? club.name : "Mine") + " · " + template.name + " (" + describeTemplate(template) + ")"]), all[0].id),
      node("div", { class: "controls" }, scheduleFields("First new checkpoint due"),
        input("Days between (blank uses the template’s)", "interval", { type: "number", min: 1, max: 90 })),
      quiet("A reading holds up to 24 checkpoints; this one has " + steps.length + ". A template that does not fit is not applied at all.")) :
        quiet("There are no templates yet. Save this reading’s plan or write one below."));
    const save = active && steps.length > 0 && panel(title("Save this plan for next time"),
      form("Save as a template", async (data) => {
        await api(data.get("scope") === "club" ? clubPath : "me/plan-templates", "POST", { name: data.get("name"), intervalDays: Number(data.get("interval")), fromReadID: active.read.id });
        toast("Template saved.");
        await render();
      }, input("Template name", "name", { value: (active.read.title + " plan").slice(0, 80), maxlength: 80, required: true }),
      node("div", { class: "controls" }, choices("Keep it in", "scope", [["club", club.name + " (any host of this club)"], ["personal", "My templates (any club I host)"]], "club"),
        input("Days between checkpoints", "interval", { type: "number", min: 1, max: 90, value: 7, required: true }))));
    const library = (heading, note, path, templates) => panel(title(heading), quiet(note),
      templates.length ? list(templates.map((template) => node("div", {}, node("strong", {}, template.name), quiet(describeTemplate(template)),
        template.description && node("p", { class: "pre" }, template.description),
        node("details", {}, node("summary", {}, "Show checkpoints"), node("ol", {}, template.checkpoints.map(({ label }) => node("li", {}, label)))),
        templateEditor(path, template)))) : quiet("Nothing saved here yet."));
    const create = panel(title("Write a new template"), draftForm("plan-template:new:" + club.id, "Create template", async (data) => {
      const checkpoints = linesOf(data.get("checkpoints")).map((label) => ({ label }));
      if (!checkpoints.length) throw new Error("List at least one checkpoint.");
      await api(data.get("scope") === "club" ? clubPath : "me/plan-templates", "POST", { name: data.get("name"), description: data.get("description").trim() || null,
        intervalDays: Number(data.get("interval")), checkpoints });
      toast("Template created.");
      await render();
    }, input("Name", "name", { maxlength: 80, required: true, placeholder: "Four weeks, four parts" }),
    area("Description (optional)", "description", "", { maxlength: 500 }),
    area("Checkpoints, one per line (up to 24)", "checkpoints", "", { required: true, maxlength: 2600, placeholder: "Part one\nPart two\nPart three\nThe end" }),
    node("div", { class: "controls" }, input("Days between checkpoints", "interval", { type: "number", min: 1, max: 90, value: 7, required: true }),
      choices("Keep it in", "scope", [["club", club.name], ["personal", "My templates"]], "club"))));
    return node("div", { class: "stack" }, current, schedule && apply ? node("div", { class: "pair" }, schedule, apply) : [schedule, apply], save,
      library("Templates for " + club.name, "Shared with whoever hosts this club.", clubPath, shared.templates),
      library("My templates", "Only you see these. Use them in any club you host.", "me/plan-templates", own.templates), create);
  }

  async function reminderPanel() {
    const settings = await api("me/notifications/reminders");
    const save = (control, patch) => perform(control, async () => {
      try { await api("me/notifications/reminders", "PATCH", patch); }
      catch (error) { await render(); throw error; }
    });
    const toggle = (key, text) => {
      const field = input(text, key, { type: "checkbox", checked: settings[key] });
      field.querySelector("input").addEventListener("change", (event) => save(event.target, { [key]: event.target.checked }));
      return field;
    };
    const lead = (key, text, options) => {
      const known = options.some(([value]) => value === settings[key]) ? options : [[settings[key], settings[key] + (key === "reminderLeadMinutes" ? " minutes before" : " hours before")], ...options];
      const field = choices(text, key, known, settings[key]);
      field.querySelector("select").addEventListener("change", (event) => save(event.target, { [key]: Number(event.target.value) }));
      return field;
    };
    return panel(title("Reminders"),
      quiet("Off unless you turn them on. A reminder is a notification inside this site, shown the next time you open it; nothing is emailed or pushed to your phone. Muted clubs stay silent."),
      node("div", { class: "pair" },
        node("div", { class: "stack" }, toggle("sessionReminders", "Remind me before reading sessions"), lead("reminderLeadMinutes", "How early", sessionLeads),
          quiet("Skipped for sessions you declined.")),
        node("div", { class: "stack" }, toggle("checkpointReminders", "Remind me before checkpoints are due"), lead("checkpointLeadHours", "How early", checkpointLeads),
          quiet("Skipped for checkpoints you already checked in at."))));
  }

  return { reset, zoneNote, zoneField, meetingPolls, focusMeetingPoll, planScreen, reminderPanel };
}
