import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { asManager, asMember, visibleAccount } from "./community.mjs";
import { notifyClub } from "./notifications.mjs";
import { timeZone } from "./zones.mjs";

const availabilities = new Set(["yes", "maybe", "no"]);
const twoYears = 2 * 366 * 86_400_000;
const oneYear = 366 * 86_400_000;
const maxOptions = 12;
const maxOpenPolls = 10;
const fields = `id, club_id AS clubID, title, description, time_zone AS timeZone, duration_minutes AS durationMinutes, created_by AS createdBy,
  created_at AS createdAt, updated_at AS updatedAt, closes_at AS closesAt, closed_at AS closedAt, chosen_option_id AS chosenOptionID, event_id AS eventID`;
// (now): voting is possible until the host closes, schedules or the deadline passes.
const open = "closed_at IS NULL AND chosen_option_id IS NULL AND (closes_at IS NULL OR closes_at > ?)";

const unavailable = () => new HTTPError(404, "This meeting poll is unavailable.");
const closed = () => new HTTPError(409, "This meeting poll is closed.", "poll_closed");
const scheduled = () => new HTTPError(409, "A time was already chosen for this poll.", "poll_scheduled");
const hostRequired = () => new HTTPError(403, "Only the host can do that.", "host_required");

const state = (poll, now) => poll.chosenOptionID ? "scheduled" : poll.closedAt != null || (poll.closesAt != null && poll.closesAt <= now) ? "closed" : "open";

function startTime(c, value) {
  const startsAt = date(value);
  if (startsAt == null || startsAt <= c.now || startsAt > c.now + twoYears) throw new HTTPError(400, "Choose meeting times between now and two years ahead.");
  return startsAt;
}

function pollInput(c, input, partial) {
  const values = {};
  if (!partial || input.title !== undefined) values.title = text(input.title, 120);
  if (!partial || input.description !== undefined) values.description = text(input.description, 2000, false);
  if (!partial || input.timeZone !== undefined) values.timeZone = timeZone(input.timeZone);
  if (!partial || input.durationMinutes !== undefined) {
    const duration = partial ? input.durationMinutes : input.durationMinutes ?? 60;
    if (!Number.isInteger(duration) || duration < 15 || duration > 600) throw new HTTPError(400, "Meetings last 15 minutes to 10 hours.");
    values.durationMinutes = duration;
  }
  if (input.closesAt !== undefined) {
    const closesAt = date(input.closesAt);
    if (closesAt != null && (closesAt <= c.now || closesAt > c.now + oneYear)) throw new HTTPError(400, "Choose a voting deadline within the next year.");
    values.closesAt = closesAt;
  }
  if (partial && !Object.keys(values).length) throw new HTTPError(400, "Choose a change to make.");
  passFilter(c.env, values.title, values.description);
  return values;
}

async function load(c, club, clause, args, limit) {
  const scope = `SELECT id FROM meeting_polls WHERE club_id = ? AND ${clause} ORDER BY created_at DESC, id DESC LIMIT ${limit}`;
  const counted = `FROM meeting_poll_votes JOIN meeting_poll_options ON meeting_poll_options.id = meeting_poll_votes.option_id
    JOIN memberships ON memberships.account_id = meeting_poll_votes.account_id AND memberships.club_id = ? AND memberships.state = 'active'
    WHERE meeting_poll_options.poll_id IN (${scope}) AND ${visibleAccount("meeting_poll_votes.account_id")}`;
  const [polls, options, counts, respondents, mine] = await c.batch([
    c.sql(`SELECT ${fields} FROM meeting_polls WHERE club_id = ? AND ${clause} ORDER BY created_at DESC, id DESC LIMIT ${limit}`, club, ...args),
    c.sql(`SELECT id, poll_id AS pollID, starts_at AS startsAt FROM meeting_poll_options WHERE poll_id IN (${scope}) ORDER BY starts_at, id`, club, ...args),
    c.sql(`SELECT option_id AS optionID, availability, count(*) AS count ${counted} GROUP BY option_id, availability`, club, club, ...args, c.user, c.user),
    c.sql(`SELECT poll_id AS pollID, count(DISTINCT meeting_poll_votes.account_id) AS count ${counted} GROUP BY poll_id`, club, club, ...args, c.user, c.user),
    c.sql(`SELECT option_id AS optionID, availability FROM meeting_poll_votes WHERE account_id = ?
      AND option_id IN (SELECT id FROM meeting_poll_options WHERE poll_id IN (${scope}))`, c.user, club, ...args),
  ]);
  const tallies = new Map();
  for (const { optionID, availability, count } of counts.results) tallies.set(optionID, { ...tallies.get(optionID), [availability]: count });
  const own = new Map(mine.results.map(({ optionID, availability }) => [optionID, availability]));
  const responded = new Map(respondents.results.map(({ pollID, count }) => [pollID, count]));
  return polls.results.map((poll) => ({ ...poll, state: state(poll, c.now), respondentCount: responded.get(poll.id) ?? 0,
    options: options.results.filter(({ pollID }) => pollID === poll.id).map(({ id, startsAt }) => ({ id, startsAt,
      endsAt: startsAt + poll.durationMinutes * 60_000, counts: { yes: 0, maybe: 0, no: 0, ...tallies.get(id) }, mine: own.get(id) ?? null })) }));
}

async function one(c, club, id) {
  const [poll] = await load(c, club, "id = ?", [id], 1);
  if (!poll) throw unavailable();
  return poll;
}

async function detail(c, club, id) {
  await c.requireMembership(club);
  const poll = await one(c, club, id);
  const rows = await c.all(`SELECT meeting_poll_votes.account_id AS accountID, COALESCE(memberships.display_name, accounts.name) AS name,
    option_id AS optionID, availability FROM meeting_poll_votes JOIN meeting_poll_options ON meeting_poll_options.id = meeting_poll_votes.option_id
    JOIN memberships ON memberships.account_id = meeting_poll_votes.account_id AND memberships.club_id = ? AND memberships.state = 'active'
    JOIN accounts ON accounts.id = meeting_poll_votes.account_id
    WHERE meeting_poll_options.poll_id = ? AND ${visibleAccount("meeting_poll_votes.account_id")} ORDER BY name, accountID`, club, id, c.user, c.user);
  const respondents = new Map();
  for (const { accountID, name, optionID, availability } of rows) {
    const entry = respondents.get(accountID) ?? { accountID, name, availability: {} };
    entry.availability[optionID] = availability;
    respondents.set(accountID, entry);
  }
  return response({ ...poll, serverTime: c.now, respondents: [...respondents.values()] });
}

// Explains a guarded write that changed nothing, from the most to the least specific cause.
async function failure(c, club, id, authority) {
  const poll = await c.first("SELECT closes_at AS closesAt, closed_at AS closedAt, chosen_option_id AS chosenOptionID FROM meeting_polls WHERE id = ? AND club_id = ?", id, club);
  if (!poll) return unavailable();
  if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) return authority.manager ? hostRequired() : new HTTPError(409, "Your membership changed. Refresh the club.");
  const current = state(poll, c.now);
  return current === "scheduled" ? scheduled() : current === "closed" ? closed() : new HTTPError(409, "This meeting poll changed. Refresh and try again.", "poll_changed");
}

const managing = (c, club) => ({ ...asManager(c, club), manager: true });

async function create(c, club) {
  await c.requireMembership(club, true);
  const input = await c.body();
  const values = pollInput(c, input, false);
  if (!Array.isArray(input.options) || input.options.length < 2 || input.options.length > maxOptions) throw new HTTPError(400, `Offer 2 to ${maxOptions} meeting times.`);
  const starts = input.options.map((value) => startTime(c, value));
  if (new Set(starts).size !== starts.length) throw new HTTPError(400, "Offer each meeting time once.");
  const id = crypto.randomUUID();
  const authority = asManager(c, club);
  const results = await c.batch([
    c.sql(`INSERT INTO meeting_polls (id, club_id, title, description, time_zone, duration_minutes, created_by, created_at, updated_at, closes_at)
      SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${authority.sql}
      AND (SELECT count(*) FROM meeting_polls WHERE club_id = ? AND ${open}) < ${maxOpenPolls}`,
    id, club, values.title, values.description, values.timeZone, values.durationMinutes, c.user, c.now, c.now, values.closesAt ?? null,
    ...authority.args, club, c.now),
    ...starts.map((startsAt) => c.sql("INSERT INTO meeting_poll_options (id, poll_id, starts_at) SELECT ?, ?, ? WHERE EXISTS (SELECT 1 FROM meeting_polls WHERE id = ?)",
      crypto.randomUUID(), id, startsAt, id)),
    c.sql("INSERT INTO activity SELECT ?, ?, ?, 'meetingPoll', ?, ? WHERE EXISTS (SELECT 1 FROM meeting_polls WHERE id = ?)", crypto.randomUUID(), club, c.user, values.title, c.now, id),
    notifyClub(c, { kind: "club_meeting_poll", clubID: club, targetID: id, subjectKey: "meeting:" + id,
      guard: { sql: "EXISTS (SELECT 1 FROM meeting_polls WHERE id = ?)", args: [id] } }),
  ]);
  if (!results[0].meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw hostRequired();
    throw new HTTPError(409, `A club can run up to ${maxOpenPolls} open meeting polls.`, "meeting_poll_limit");
  }
  return response({ id }, 201);
}

async function update(c, club, id) {
  await c.requireMembership(club, true);
  const values = pollInput(c, await c.body(), true);
  const columns = { title: "title", description: "description", timeZone: "time_zone", durationMinutes: "duration_minutes", closesAt: "closes_at" };
  const keys = Object.keys(values);
  const authority = managing(c, club);
  const result = await c.run(`UPDATE meeting_polls SET ${keys.map((key) => `${columns[key]} = ?`).join(", ")}, updated_at = ?
    WHERE id = ? AND club_id = ? AND ${open} AND ${authority.sql}`, ...keys.map((key) => values[key]), c.now, id, club, c.now, ...authority.args);
  if (!result.meta.changes) throw await failure(c, club, id, authority);
  return response(await one(c, club, id));
}

async function remove(c, club, id) {
  await c.requireMembership(club, true);
  const authority = managing(c, club);
  const results = await c.batch([
    c.sql(`DELETE FROM notifications WHERE kind = 'club_meeting_poll' AND club_id = ? AND target_id = ? AND ${authority.sql}`, club, id, ...authority.args),
    c.sql(`DELETE FROM meeting_polls WHERE id = ? AND club_id = ? AND ${authority.sql}`, id, club, ...authority.args),
  ]);
  if (!results[1].meta.changes) throw await failure(c, club, id, authority);
  return response({ ok: true });
}

async function addOption(c, club, id) {
  await c.requireMembership(club, true);
  const startsAt = startTime(c, (await c.body()).startsAt);
  const option = crypto.randomUUID();
  const authority = managing(c, club);
  const [result] = await c.batch([
    c.sql(`INSERT INTO meeting_poll_options (id, poll_id, starts_at) SELECT ?, ?, ?
      WHERE EXISTS (SELECT 1 FROM meeting_polls WHERE id = ? AND club_id = ? AND ${open}) AND ${authority.sql}
      AND (SELECT count(*) FROM meeting_poll_options WHERE poll_id = ?) < ${maxOptions}
      ON CONFLICT(poll_id, starts_at) DO NOTHING`, option, id, startsAt, id, club, c.now, ...authority.args, id),
    c.sql("UPDATE meeting_polls SET updated_at = ? WHERE id = ? AND EXISTS (SELECT 1 FROM meeting_poll_options WHERE id = ?)", c.now, id, option),
  ]);
  if (!result.meta.changes) {
    const error = await failure(c, club, id, authority);
    if (error.code !== "poll_changed") throw error;
    if (await c.first("SELECT 1 FROM meeting_poll_options WHERE poll_id = ? AND starts_at = ?", id, startsAt)) throw new HTTPError(409, "That time is already an option.", "option_exists");
    throw new HTTPError(409, `A meeting poll offers up to ${maxOptions} times.`, "option_limit");
  }
  return response({ id: option }, 201);
}

async function removeOption(c, club, id, option) {
  await c.requireMembership(club, true);
  const authority = managing(c, club);
  const guard = `EXISTS (SELECT 1 FROM meeting_polls WHERE id = ? AND club_id = ? AND ${open}) AND ${authority.sql}`;
  const guardArgs = [id, club, c.now, ...authority.args];
  const [result] = await c.batch([
    c.sql(`DELETE FROM meeting_poll_options WHERE id = ? AND poll_id = ? AND ${guard}
      AND (SELECT count(*) FROM meeting_poll_options WHERE poll_id = ?) > 2`, option, id, ...guardArgs, id),
    c.sql(`UPDATE meeting_polls SET updated_at = ? WHERE id = ? AND NOT EXISTS (SELECT 1 FROM meeting_poll_options WHERE id = ?) AND ${guard}`,
      c.now, id, option, ...guardArgs),
  ]);
  if (!result.meta.changes) {
    const error = await failure(c, club, id, authority);
    if (error.code !== "poll_changed") throw error;
    if (!await c.first("SELECT 1 FROM meeting_poll_options WHERE id = ? AND poll_id = ?", option, id)) throw new HTTPError(404, "This meeting time is unavailable.");
    throw new HTTPError(409, "A meeting poll needs at least two times.", "option_minimum");
  }
  return response({ ok: true });
}

// Answers replace the caller's previous ones only while every submitted time still belongs to the open poll; a time removed
// meanwhile rejects the whole write and leaves the earlier answers untouched.
async function answer(c, club, id) {
  await c.requireMembership(club, "member");
  const input = c.method === "PUT" ? await c.body() : {};
  const entries = c.method === "PUT" ? Object.entries(availabilityInput(input.availability)) : [];
  const authority = asMember(c, club);
  const submitted = entries.length ? ` AND (SELECT count(*) FROM meeting_poll_options WHERE poll_id = ? AND id IN (${entries.map(() => "?").join(", ")})) = ${entries.length}` : "";
  const guard = `EXISTS (SELECT 1 FROM meeting_polls WHERE id = ? AND club_id = ? AND ${open}) AND ${authority.sql}${submitted}`;
  const guardArgs = [id, club, c.now, ...authority.args, ...(entries.length ? [id, ...entries.map(([option]) => option)] : [])];
  const [check] = await c.batch([
    c.sql(`SELECT 1 AS ok WHERE ${guard}`, ...guardArgs),
    c.sql(`DELETE FROM meeting_poll_votes WHERE account_id = ? AND option_id IN (SELECT id FROM meeting_poll_options WHERE poll_id = ?) AND ${guard}`,
      c.user, id, ...guardArgs),
    ...entries.map(([option, value]) => c.sql(`INSERT INTO meeting_poll_votes (option_id, account_id, availability, updated_at)
      SELECT id, ?, ?, ? FROM meeting_poll_options WHERE id = ? AND poll_id = ? AND ${guard}`, c.user, value, c.now, option, id, ...guardArgs)),
  ]);
  if (!check.results.length) {
    const error = await failure(c, club, id, authority);
    throw error.code === "poll_changed" ? new HTTPError(409, "The meeting times changed. Refresh and answer again.", "options_changed") : error;
  }
  return c.method === "PUT" ? response(await one(c, club, id)) : response({ ok: true });
}

function availabilityInput(value) {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new HTTPError(400, "Choose your availability for each time.");
  const entries = Object.entries(value);
  if (entries.length > maxOptions || entries.some(([option, answer]) => option.length > 36 || !availabilities.has(answer))) {
    throw new HTTPError(400, "Answer yes, maybe or no for each time.");
  }
  return value;
}

async function close(c, club, id) {
  await c.requireMembership(club, true);
  const input = await c.body();
  const authority = managing(c, club);
  const current = await one(c, club, id);
  if (current.state === "scheduled") throw scheduled();
  if (input.optionID == null) {
    const result = await c.run(`UPDATE meeting_polls SET closed_at = COALESCE(closed_at, ?), updated_at = ? WHERE id = ? AND club_id = ?
      AND chosen_option_id IS NULL AND ${authority.sql}`, c.now, c.now, id, club, ...authority.args);
    if (!result.meta.changes) throw await failure(c, club, id, authority);
    return response(await one(c, club, id));
  }
  const option = current.options.find((entry) => entry.id === input.optionID);
  if (!option) throw new HTTPError(404, "This meeting time is unavailable.");
  if (option.startsAt < c.now - 3_600_000) throw new HTTPError(409, "That time has already passed. Choose another time.", "option_past");
  const title = input.title === undefined ? current.title : text(input.title, 120);
  const description = input.description === undefined ? current.description : text(input.description, 2000, false);
  passFilter(c.env, title, description);
  const event = crypto.randomUUID();
  const created = "EXISTS (SELECT 1 FROM club_events WHERE id = ?)";
  const results = await c.batch([
    c.sql(`INSERT INTO club_events (id, club_id, title, description, starts_at, duration_minutes, created_by, created_at, updated_at)
      SELECT ?, meeting_polls.club_id, ?, ?, meeting_poll_options.starts_at, meeting_polls.duration_minutes, ?, ?, ?
      FROM meeting_poll_options JOIN meeting_polls ON meeting_polls.id = meeting_poll_options.poll_id
      WHERE meeting_poll_options.id = ? AND meeting_polls.id = ? AND meeting_polls.club_id = ? AND meeting_polls.chosen_option_id IS NULL AND ${authority.sql}`,
    event, title, description, c.user, c.now, c.now, option.id, id, club, ...authority.args),
    c.sql(`UPDATE meeting_polls SET closed_at = COALESCE(closed_at, ?), chosen_option_id = ?, event_id = ?, updated_at = ? WHERE id = ? AND ${created}`,
      c.now, option.id, event, c.now, id, event),
    c.sql(`INSERT INTO activity SELECT ?, ?, ?, 'sessionScheduled', ?, ? WHERE ${created}`, crypto.randomUUID(), club, c.user, title, c.now, event),
    notifyClub(c, { kind: "club_event", clubID: club, targetID: event, subjectKey: "event:" + event, guard: { sql: created, args: [event] } }),
  ]);
  if (!results[0].meta.changes) throw await failure(c, club, id, authority);
  return response(await one(c, club, id));
}

export async function meetingRoutes(c) {
  const [root, club, section, id, action, target] = c.path;
  if (root !== "clubs" || !club || section !== "meeting-polls") return null;
  if (c.path.length === 3) {
    if (c.method === "POST") return create(c, club);
    if (c.method !== "GET") return null;
    await c.requireMembership(club);
    const filter = c.url.searchParams.get("state") ?? "all";
    if (!["open", "all"].includes(filter)) throw new HTTPError(400, "Choose open or all meeting polls.");
    return response({ serverTime: c.now, polls: await load(c, club, filter === "open" ? open : "1", filter === "open" ? [c.now] : [], 50) });
  }
  if (c.path.length === 4) {
    if (c.method === "GET") return detail(c, club, id);
    if (c.method === "PATCH") return update(c, club, id);
    if (c.method === "DELETE") return remove(c, club, id);
    return null;
  }
  if (action === "options" && c.path.length === 5 && c.method === "POST") return addOption(c, club, id);
  if (action === "options" && c.path.length === 6 && c.method === "DELETE") return removeOption(c, club, id, target);
  if (action === "availability" && c.path.length === 5 && ["PUT", "DELETE"].includes(c.method)) return answer(c, club, id);
  if (action === "close" && c.path.length === 5 && c.method === "POST") return close(c, club, id);
  return null;
}
