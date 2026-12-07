import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { asManager } from "./community.mjs";
import { live } from "./social.mjs";
import { canOwnClubs, manages } from "./permissions.mjs";
import { addZonedDays, timeZone } from "./zones.mjs";

const maxTemplates = 100;
const maxCheckpoints = 24;
const twoYears = 2 * 366 * 86_400_000;
const fields = `id, owner_id AS ownerID, club_id AS clubID, name, description, interval_days AS intervalDays, checkpoints,
  created_at AS createdAt, updated_at AS updatedAt`;

const unavailable = () => new HTTPError(404, "This plan template is unavailable.");
const hostRequired = () => new HTTPError(403, "Only a host can do that.", "host_required");

const template = ({ ownerID, checkpoints, ...row }) => ({ ...row, scope: row.clubID ? "club" : "personal", checkpoints: JSON.parse(checkpoints) });

// A template scope is either the caller's own collection (hosts and administrators) or one club, managed by its host or an administrator.
function scopeOf(c, club) {
  if (club) {
    const authority = asManager(c, club);
    return { column: "club_id", value: club, authority, require: () => c.requireMembership(club, true) };
  }
  const session = live(c);
  return { column: "owner_id", value: c.user, authority: { sql: `${session.sql} AND ${canOwnClubs}`, args: [...session.args, c.user] },
    require() { if (c.account.role === "member") throw hostRequired(); } };
}

function checkpointList(value, env) {
  if (!Array.isArray(value) || value.length < 1 || value.length > maxCheckpoints) throw new HTTPError(400, `Add 1 to ${maxCheckpoints} checkpoints.`);
  return value.map((entry) => {
    const label = text(entry?.label, 100);
    const chapterKey = text(entry?.chapterKey, 120, false);
    passFilter(env, label, chapterKey);
    return { label, chapterKey };
  });
}

async function copiedPlan(c, club, readID) {
  if (typeof readID !== "string" || readID.length > 36) throw new HTTPError(400, "Choose a read to copy.");
  const read = await c.first("SELECT club_id AS clubID FROM reads WHERE id = ?", readID);
  const allowed = read && (club ? read.clubID === club : await c.first(`SELECT 1 WHERE ${manages}`, read.clubID, c.user, c.user));
  if (!allowed) throw new HTTPError(404, "This club read is unavailable.");
  const rows = await c.all("SELECT label, chapter_key AS chapterKey FROM checkpoints WHERE read_id = ? ORDER BY sort_order", readID);
  if (!rows.length) throw new HTTPError(400, "This read has no checkpoints to save.");
  return rows;
}

async function templateInput(c, club, input, partial) {
  const values = {};
  if (!partial || input.name !== undefined) values.name = text(input.name, 80);
  if (!partial || input.description !== undefined) values.description = text(input.description, 500, false);
  if (!partial || input.intervalDays !== undefined) {
    const interval = partial ? input.intervalDays : input.intervalDays ?? 7;
    if (!Number.isInteger(interval) || interval < 1 || interval > 90) throw new HTTPError(400, "Space checkpoints 1 to 90 days apart.");
    values.intervalDays = interval;
  }
  if (input.fromReadID !== undefined && input.checkpoints !== undefined) throw new HTTPError(400, "Copy a read or list checkpoints, not both.");
  if (input.fromReadID !== undefined) values.checkpoints = await copiedPlan(c, club, input.fromReadID);
  else if (!partial || input.checkpoints !== undefined) values.checkpoints = checkpointList(input.checkpoints, c.env);
  if (partial && !Object.keys(values).length) throw new HTTPError(400, "Choose a change to make.");
  passFilter(c.env, values.name, values.description);
  return values;
}

async function list(c, scope) {
  await scope.require();
  const rows = await c.all(`SELECT ${fields} FROM plan_templates WHERE ${scope.column} = ? ORDER BY updated_at DESC, id DESC LIMIT ${maxTemplates}`, scope.value);
  return response({ templates: rows.map(template) });
}

async function create(c, club, scope) {
  await scope.require();
  const values = await templateInput(c, club, await c.body(), false);
  const id = crypto.randomUUID();
  const result = await c.run(`INSERT INTO plan_templates (id, owner_id, club_id, name, description, interval_days, checkpoints, created_by, created_at, updated_at)
    SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${scope.authority.sql} AND (SELECT count(*) FROM plan_templates WHERE ${scope.column} = ?) < ${maxTemplates}`,
  id, club ? null : c.user, club ?? null, values.name, values.description, values.intervalDays, JSON.stringify(values.checkpoints), c.user, c.now, c.now,
  ...scope.authority.args, scope.value);
  if (!result.meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${scope.authority.sql}`, ...scope.authority.args)) throw hostRequired();
    throw new HTTPError(409, `Keep up to ${maxTemplates} plan templates here.`, "template_limit");
  }
  return response(template(await c.first(`SELECT ${fields} FROM plan_templates WHERE id = ?`, id)), 201);
}

async function change(c, club, scope, id) {
  await scope.require();
  if (c.method === "DELETE") {
    const result = await c.run(`DELETE FROM plan_templates WHERE id = ? AND ${scope.column} = ? AND ${scope.authority.sql}`, id, scope.value, ...scope.authority.args);
    if (!result.meta.changes) throw await missing(c, scope, id);
    return response({ ok: true });
  }
  const values = await templateInput(c, club, await c.body(), true);
  const columns = { name: "name", description: "description", intervalDays: "interval_days", checkpoints: "checkpoints" };
  const keys = Object.keys(values);
  const result = await c.run(`UPDATE plan_templates SET ${keys.map((key) => `${columns[key]} = ?`).join(", ")}, updated_at = ?
    WHERE id = ? AND ${scope.column} = ? AND ${scope.authority.sql}`,
  ...keys.map((key) => key === "checkpoints" ? JSON.stringify(values[key]) : values[key]), c.now, id, scope.value, ...scope.authority.args);
  if (!result.meta.changes) throw await missing(c, scope, id);
  return response(template(await c.first(`SELECT ${fields} FROM plan_templates WHERE id = ?`, id)));
}

async function missing(c, scope, id) {
  if (!await c.first(`SELECT 1 FROM plan_templates WHERE id = ? AND ${scope.column} = ?`, id, scope.value)) return unavailable();
  return hostRequired();
}

function schedule(c, input) {
  const startsAt = date(input.startsAt);
  if (startsAt == null || Math.abs(startsAt - c.now) > twoYears) throw new HTTPError(400, "Choose a first due date within two years.");
  return { startsAt, zone: timeZone(input.timeZone) };
}

function interval(value) {
  if (!Number.isInteger(value) || value < 1 || value > 90) throw new HTTPError(400, "Space checkpoints 1 to 90 days apart.");
  return value;
}

const activeRead = "EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ? AND closed_at IS NULL)";

async function apply(c, club, read) {
  await c.requireMembership(club, true);
  await c.requireRead(club, read, true);
  const input = await c.body();
  if (typeof input.templateID !== "string" || input.templateID.length > 36) throw new HTTPError(400, "Choose a plan template.");
  const { startsAt, zone } = schedule(c, input);
  const row = await c.first(`SELECT ${fields} FROM plan_templates WHERE id = ? AND (club_id = ? OR owner_id = ?)`, input.templateID, club, c.user);
  if (!row) throw unavailable();
  const chosen = template(row);
  const spacing = input.intervalDays === undefined ? chosen.intervalDays : interval(input.intervalDays);
  const authority = asManager(c, club);
  const owned = "EXISTS (SELECT 1 FROM plan_templates WHERE id = ? AND (club_id = ? OR owner_id = ?))";
  const created = chosen.checkpoints.map(({ label, chapterKey }, index) => ({ id: crypto.randomUUID(), label, chapterKey, dueAt: addZonedDays(startsAt, index * spacing, zone) }));
  const [first, ...rest] = created;
  const landed = "EXISTS (SELECT 1 FROM checkpoints WHERE id = ?)";
  const insert = "INSERT INTO checkpoints (id, read_id, sort_order, label, chapter_key, due_at, track_position) SELECT ?, ?, (SELECT COALESCE(MAX(sort_order) + 1, 0) FROM checkpoints WHERE read_id = ?), ?, ?, ?, NULL";
  // Only the first row checks authority and whole-template capacity; every later row and the activity depend on that row landing in this batch.
  const results = await c.batch([
    c.sql(`${insert} WHERE ${authority.sql} AND ${activeRead} AND ${owned} AND (SELECT count(*) FROM checkpoints WHERE read_id = ?) + ? <= ${maxCheckpoints}`,
      first.id, read, read, first.label, first.chapterKey, first.dueAt, ...authority.args, read, club, chosen.id, club, c.user, read, created.length),
    ...rest.map(({ id, label, chapterKey, dueAt }) => c.sql(`${insert} WHERE ${landed}`, id, read, read, label, chapterKey, dueAt, first.id)),
    c.sql(`INSERT INTO activity SELECT ?, ?, ?, 'planChanged', 'Applied a plan template', ? WHERE ${landed}`, crypto.randomUUID(), club, c.user, c.now, first.id),
  ]);
  if (!results[0].meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${authority.sql} AND ${activeRead}`, ...authority.args, read, club)) throw new HTTPError(409, "This read changed. Refresh the club.");
    if (!await c.first(`SELECT 1 WHERE ${owned}`, chosen.id, club, c.user)) throw unavailable();
    throw new HTTPError(409, `A read can have up to ${maxCheckpoints} checkpoints.`, "checkpoint_limit");
  }
  return response({ checkpoints: created.map(({ id, label, dueAt }) => ({ id, label, dueAt })) }, 201);
}

async function reschedule(c, club, read) {
  await c.requireMembership(club, true);
  await c.requireRead(club, read, true);
  const input = await c.body();
  const { startsAt, zone } = schedule(c, input);
  const spacing = interval(input.intervalDays);
  const steps = await c.all("SELECT id, label, sort_order AS sortOrder FROM checkpoints WHERE read_id = ? ORDER BY sort_order", read);
  const from = input.fromCheckpointID == null ? 0 : steps.findIndex(({ id }) => id === input.fromCheckpointID);
  if (from < 0) throw new HTTPError(404, "This checkpoint is unavailable.");
  const dated = steps.slice(from).map(({ id, label }, index) => ({ id, label, dueAt: addZonedDays(startsAt, index * spacing, zone) }));
  if (!dated.length) throw new HTTPError(400, "Add checkpoints before scheduling the plan.");
  const authority = asManager(c, club);
  // Every statement re-asserts that the plan still has exactly the checkpoints, in the order, that the dates were computed from.
  const unchanged = `(SELECT count(*) FROM checkpoints WHERE read_id = ?) = ${steps.length} AND (SELECT count(*) FROM checkpoints WHERE read_id = ? AND (${
    steps.map(() => "(id = ? AND sort_order = ?)").join(" OR ")})) = ${steps.length}`;
  const guard = { sql: `${authority.sql} AND ${activeRead} AND ${unchanged}`, args: [...authority.args, read, club, read, read, ...steps.flatMap(({ id, sortOrder }) => [id, sortOrder])] };
  const results = await c.batch([
    c.sql(`INSERT INTO activity SELECT ?, ?, ?, 'planChanged', 'Rescheduled the reading plan', ? WHERE ${guard.sql}`, crypto.randomUUID(), club, c.user, c.now, ...guard.args),
    ...dated.map(({ id, dueAt }) => c.sql(`UPDATE checkpoints SET due_at = ? WHERE id = ? AND read_id = ? AND ${guard.sql}`, dueAt, id, read, ...guard.args)),
  ]);
  if (!results[0].meta.changes) throw new HTTPError(409, "The reading plan changed. Refresh and try again.", "plan_changed");
  return response({ checkpoints: dated });
}

export async function planRoutes(c) {
  const [root, second, third, fourth, fifth, sixth] = c.path;
  if (root === "me" && second === "plan-templates") {
    const scope = scopeOf(c, null);
    if (c.path.length === 2 && c.method === "GET") return list(c, scope);
    if (c.path.length === 2 && c.method === "POST") return create(c, null, scope);
    if (c.path.length === 3 && ["PATCH", "DELETE"].includes(c.method)) return change(c, null, scope, third);
    return null;
  }
  if (root !== "clubs" || !second) return null;
  if (third === "plan-templates") {
    const scope = scopeOf(c, second);
    if (c.path.length === 3 && c.method === "GET") return list(c, scope);
    if (c.path.length === 3 && c.method === "POST") return create(c, second, scope);
    if (c.path.length === 4 && ["PATCH", "DELETE"].includes(c.method)) return change(c, second, scope, fourth);
    return null;
  }
  if (third === "reads" && fourth && fifth === "plan" && c.path.length === 6) {
    if (sixth === "apply" && c.method === "POST") return apply(c, second, fourth);
    if (sixth === "schedule" && c.method === "PUT") return reschedule(c, second, fourth);
  }
  return null;
}
