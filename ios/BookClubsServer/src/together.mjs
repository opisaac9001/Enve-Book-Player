import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { checkpoint, startStatements } from "./clubs.mjs";
import { asManager, visibleAccount } from "./community.mjs";

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/u;
const mapReaders = 100;
const upcomingLimit = 8;
const queueLimit = 12;
const twoYears = 2 * 366 * 86_400_000;

const hostRequired = () => new HTTPError(403, "Only the host can do that.", "host_required");
const queueChanged = () => new HTTPError(409, "The reading queue changed. Refresh and try again.", "queue_changed");
const unavailableEntry = () => new HTTPError(404, "This queued book is unavailable.");

// (club, user, user)
const mapReader = `FROM memberships JOIN accounts ON accounts.id = memberships.account_id AND accounts.disabled_at IS NULL
  WHERE memberships.club_id = ? AND memberships.state = 'active' AND ${visibleAccount("memberships.account_id")}`;

// Check-ins plus opted-in progress rounded to a percent; no timestamps, presence or locators, so reading habits cannot be inferred.
async function readingMap(c, club, read) {
  await c.requireMembership(club);
  await c.requireRead(club, read);
  const furthest = `(SELECT checkpoints.id FROM completions JOIN checkpoints ON checkpoints.id = completions.checkpoint_id
    WHERE checkpoints.read_id = ? AND completions.account_id = memberships.account_id ORDER BY checkpoints.sort_order DESC LIMIT 1)`;
  const shared = `(SELECT progress.fraction FROM progress JOIN sharing ON sharing.read_id = progress.read_id AND sharing.account_id = progress.account_id
    WHERE progress.read_id = ? AND progress.account_id = memberships.account_id)`;
  const [readRows, steps, reached, readers, total, sharing, events] = await c.batch([
    c.sql("SELECT id, title, author, closed_at AS closedAt FROM reads WHERE id = ? AND club_id = ?", read, club),
    c.sql("SELECT id, label, sort_order AS sortOrder, due_at AS dueAt FROM checkpoints WHERE read_id = ? ORDER BY sort_order", read),
    c.sql(`SELECT completions.checkpoint_id AS id, count(*) AS n FROM completions JOIN checkpoints ON checkpoints.id = completions.checkpoint_id
      JOIN (SELECT memberships.account_id ${mapReader}) AS visibleReaders ON visibleReaders.account_id = completions.account_id
      WHERE checkpoints.read_id = ? GROUP BY completions.checkpoint_id`, club, c.user, c.user, read),
    c.sql(`SELECT memberships.account_id AS accountID, COALESCE(memberships.display_name, accounts.name) AS name,
      ${furthest} AS checkpointID, ${shared} AS fraction ${mapReader}
      ORDER BY name COLLATE NOCASE, accountID LIMIT ${mapReaders}`, read, read, club, c.user, c.user),
    c.sql(`SELECT count(*) AS n ${mapReader}`, club, c.user, c.user),
    c.sql("SELECT 1 FROM sharing WHERE read_id = ? AND account_id = ?", read, c.user),
    c.sql(`SELECT id, title, starts_at AS startsAt, starts_at + duration_minutes * 60000 AS endsAt FROM club_events
      WHERE club_id = ? AND starts_at + duration_minutes * 60000 > ? ORDER BY starts_at, id LIMIT ${upcomingLimit}`, club, c.now),
  ]);
  const record = readRows.results[0];
  if (!record) throw new HTTPError(404, "This club read is unavailable.");
  const counts = new Map(reached.results.map(({ id, n }) => [id, n]));
  const mine = await c.first(`SELECT checkpoints.id FROM completions JOIN checkpoints ON checkpoints.id = completions.checkpoint_id
    WHERE checkpoints.read_id = ? AND completions.account_id = ? ORDER BY checkpoints.sort_order DESC LIMIT 1`, read, c.user);
  const upcoming = record.closedAt != null ? [] : [
    ...steps.results.filter(({ dueAt }) => dueAt != null && dueAt > c.now)
      .map(({ id, label, dueAt }) => ({ kind: "checkpoint", checkpointID: id, label, at: dueAt })),
    ...events.results.map(({ id, title, startsAt, endsAt }) => ({ kind: "session", eventID: id, title, at: startsAt, endsAt })),
  ].sort((a, b) => a.at - b.at).slice(0, upcomingLimit);
  return response({
    serverTime: c.now, read: record,
    checkpoints: steps.results.map((step) => ({ ...step, reachedCount: counts.get(step.id) ?? 0 })),
    readers: readers.results.map(({ fraction, ...reader }) => ({ ...reader, isMe: reader.accountID === c.user,
      fraction: fraction == null ? null : Math.round(fraction * 100) / 100 })),
    readerCount: total.results[0].n, truncated: total.results[0].n > mapReaders,
    viewer: { checkpointID: mine?.id ?? null, sharing: sharing.results.length > 0 }, upcoming,
  });
}

export const queueStatement = (c, club) => c.sql(`SELECT read_queue.id, read_queue.nomination_id AS nominationID, read_queue.poll_id AS pollID,
    nominations.name AS title, nominations.author, CASE WHEN ${visibleAccount("nominations.account_id")} THEN nominations.reason END AS reason,
    read_queue.intended_start_at AS intendedStartAt, read_queue.created_at AS addedAt,
    CASE WHEN read_queue.poll_id IS NULL THEN NULL ELSE (SELECT count(*) FROM votes WHERE votes.poll_id = read_queue.poll_id
      AND votes.nomination_id = read_queue.nomination_id) END AS votes
  FROM read_queue JOIN nominations ON nominations.id = read_queue.nomination_id
  WHERE read_queue.club_id = ? AND read_queue.started_at IS NULL ORDER BY read_queue.position, read_queue.created_at, read_queue.id LIMIT ${queueLimit}`,
c.user, c.user, club);

function intendedDate(c, value) {
  const at = date(value ?? null);
  if (at != null && (at < c.now - 86_400_000 || at > c.now + twoYears)) throw new HTTPError(400, "Choose a date between today and two years ahead.");
  return at;
}

const pollWinner = "EXISTS (SELECT 1 FROM polls WHERE id = ? AND club_id = ? AND closed_at IS NOT NULL AND winner_id = ? AND started_read_id IS NULL)";
const unstarted = "(SELECT count(*) FROM read_queue WHERE club_id = ? AND started_at IS NULL)";

async function addEntry(c, club) {
  await c.requireMembership(club, true);
  const input = await c.body();
  const nomination = text(input.nominationID, 36);
  const poll = text(input.pollID, 36, false);
  const intended = intendedDate(c, input.intendedStartAt);
  if (!await c.first("SELECT 1 FROM nominations WHERE id = ? AND club_id = ?", nomination, club)) throw new HTTPError(404, "This nomination is unavailable.");
  const authority = asManager(c, club);
  const id = crypto.randomUUID();
  const result = await c.run(`INSERT INTO read_queue (id, club_id, nomination_id, poll_id, position, intended_start_at, added_by, created_at)
    SELECT ?, ?, ?, ?, (SELECT COALESCE(max(position) + 1, 0) FROM read_queue WHERE club_id = ? AND started_at IS NULL), ?, ?, ?
    WHERE ${authority.sql} AND EXISTS (SELECT 1 FROM nominations WHERE id = ? AND club_id = ?)
      AND (? IS NULL OR ${pollWinner}) AND ${unstarted} < ?
    ON CONFLICT(club_id, nomination_id) DO NOTHING`,
  id, club, nomination, poll, club, intended, c.user, c.now, ...authority.args, nomination, club, poll, poll, club, nomination, club, queueLimit);
  if (!result.meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw hostRequired();
    if (await c.first("SELECT 1 FROM read_queue WHERE club_id = ? AND nomination_id = ?", club, nomination)) {
      throw new HTTPError(409, "This book is already in the reading queue.", "already_queued");
    }
    if (poll && !await c.first(`SELECT 1 WHERE ${pollWinner}`, poll, club, nomination)) {
      throw new HTTPError(409, "Choose the unused winner of a closed poll.", "poll_not_winner");
    }
    if ((await c.first(`SELECT ${unstarted} AS n`, club)).n >= queueLimit) {
      throw new HTTPError(409, `The reading queue holds up to ${queueLimit} books.`, "queue_full");
    }
    throw new HTTPError(404, "This nomination is unavailable.");
  }
  return response({ id }, 201);
}

async function missingEntry(c, club, entry, authority) {
  if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) return hostRequired();
  const row = await c.first("SELECT started_at AS startedAt FROM read_queue WHERE id = ? AND club_id = ?", entry, club);
  return row ? queueChanged() : unavailableEntry();
}

async function updateEntry(c, club, entry) {
  await c.requireMembership(club, true);
  const input = await c.body();
  if (!("intendedStartAt" in input)) throw new HTTPError(400, "Choose a change to make.");
  const intended = intendedDate(c, input.intendedStartAt);
  const authority = asManager(c, club);
  const result = await c.run(`UPDATE read_queue SET intended_start_at = ? WHERE id = ? AND club_id = ? AND started_at IS NULL AND ${authority.sql}`,
    intended, entry, club, ...authority.args);
  if (!result.meta.changes) throw await missingEntry(c, club, entry, authority);
  return response({ ok: true });
}

async function removeEntry(c, club, entry) {
  await c.requireMembership(club, true);
  const authority = asManager(c, club);
  const result = await c.run(`DELETE FROM read_queue WHERE id = ? AND club_id = ? AND started_at IS NULL AND ${authority.sql}`, entry, club, ...authority.args);
  if (!result.meta.changes) throw await missingEntry(c, club, entry, authority);
  return response({ ok: true });
}

// Every statement re-checks the exact waiting set, so a stale order changes nothing.
async function reorder(c, club) {
  await c.requireMembership(club, true);
  const ids = (await c.body()).entryIDs;
  if (!Array.isArray(ids) || ids.length > queueLimit || ids.some((id) => typeof id !== "string" || !uuid.test(id)) || new Set(ids).size !== ids.length) {
    throw new HTTPError(400, "List every queued book once.");
  }
  const authority = asManager(c, club);
  const placeholders = ids.map(() => "?").join(",");
  const exact = `${authority.sql} AND ${unstarted} = ?` +
    (ids.length ? ` AND (SELECT count(*) FROM read_queue WHERE club_id = ? AND started_at IS NULL AND id IN (${placeholders})) = ?` : "");
  const exactArgs = [...authority.args, club, ids.length, ...(ids.length ? [club, ...ids, ids.length] : [])];
  if (!ids.length) {
    if (!await c.first(`SELECT 1 WHERE ${exact}`, ...exactArgs)) throw await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args) ? queueChanged() : hostRequired();
    return response({ ok: true });
  }
  const results = await c.batch(ids.map((id, position) =>
    c.sql(`UPDATE read_queue SET position = ? WHERE id = ? AND club_id = ? AND started_at IS NULL AND ${exact}`, position, id, club, ...exactArgs)));
  if (results.some((result) => !result.meta.changes)) {
    throw await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args) ? queueChanged() : hostRequired();
  }
  return response({ ok: true });
}

// The claim, the archive of currentReadID and the new read commit together; an already-started entry answers with its read.
async function startEntry(c, club, entry) {
  await c.requireMembership(club, true);
  const input = await c.body();
  if (input.currentReadID !== null && typeof input.currentReadID !== "string") throw new HTTPError(400, "Send the current read ID, or null when there is none.");
  const checkpoints = input.checkpoints ?? [];
  if (!Array.isArray(checkpoints) || checkpoints.length > 24) throw new HTTPError(400, "Add up to 24 checkpoints.");
  const plan = checkpoints.map((step) => checkpoint(step, c.env));
  const series = text(input.series, 120, false);
  passFilter(c.env, series);
  const row = await c.first(`SELECT read_queue.poll_id AS pollID, read_queue.started_at AS startedAt, read_queue.started_read_id AS startedReadID,
    nominations.name, nominations.author FROM read_queue JOIN nominations ON nominations.id = read_queue.nomination_id
    WHERE read_queue.id = ? AND read_queue.club_id = ?`, entry, club);
  if (!row) throw unavailableEntry();
  if (row.startedAt != null) {
    if (row.startedReadID) return response({ readID: row.startedReadID });
    throw queueChanged();
  }
  const authority = asManager(c, club);
  const id = crypto.randomUUID();
  const claimed = { sql: " AND EXISTS (SELECT 1 FROM read_queue WHERE id = ? AND started_at = ? AND started_read_id IS NULL)", args: [entry, c.now] };
  const pollGuard = row.pollID ? " AND EXISTS (SELECT 1 FROM polls WHERE id = ? AND club_id = ? AND closed_at IS NOT NULL AND started_read_id IS NULL)" : "";
  const results = await c.batch([
    c.sql(`UPDATE read_queue SET started_at = ? WHERE id = ? AND club_id = ? AND started_at IS NULL AND ${authority.sql}
      AND (SELECT id FROM reads WHERE club_id = ? AND closed_at IS NULL) IS ?${pollGuard}`,
    c.now, entry, club, ...authority.args, club, input.currentReadID, ...(row.pollID ? [row.pollID, club] : [])),
    ...startStatements(c, club, id, [row.name, row.author, series], plan, claimed),
    c.sql("UPDATE read_queue SET started_read_id = ? WHERE id = ? AND started_at = ? AND started_read_id IS NULL AND EXISTS (SELECT 1 FROM reads WHERE id = ?)",
      id, entry, c.now, id),
    // Keyed on the nomination so a winner queued without its poll still closes the legacy "start winning book" path.
    c.sql(`UPDATE polls SET started_read_id = ? WHERE club_id = ? AND closed_at IS NOT NULL AND started_read_id IS NULL
      AND winner_id = (SELECT nomination_id FROM read_queue WHERE id = ?) AND EXISTS (SELECT 1 FROM reads WHERE id = ?)`, id, club, entry, id),
  ]);
  if (results[0].meta.changes) return response({ readID: id }, 201);
  const latest = await c.first("SELECT started_at AS startedAt, started_read_id AS startedReadID FROM read_queue WHERE id = ? AND club_id = ?", entry, club);
  if (!latest) throw unavailableEntry();
  if (latest.startedReadID) return response({ readID: latest.startedReadID });
  if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw hostRequired();
  if (row.pollID && await c.first("SELECT 1 FROM polls WHERE id = ? AND started_read_id IS NOT NULL", row.pollID)) throw queueChanged();
  throw new HTTPError(409, "The current read changed. Refresh and try again.", "read_changed");
}

export async function togetherRoutes(c) {
  const [root, club, section, id, action, target] = c.path;
  if (root !== "clubs" || !club) return null;
  if (section === "reads" && id && action === "map" && !target && c.method === "GET") return readingMap(c, club, id);
  if (section !== "queue") return null;
  if (!id && c.method === "POST") return addEntry(c, club);
  if (id === "order" && !action && c.method === "PUT") return reorder(c, club);
  if (!id || !uuid.test(id)) return null;
  if (!action && c.method === "PATCH") return updateEntry(c, club, id);
  if (!action && c.method === "DELETE") return removeEntry(c, club, id);
  if (action === "start" && !target && c.method === "POST") return startEntry(c, club, id);
  return null;
}
