import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { hostedManifest } from "./hosted-copies.mjs";
import { activeMember, manages } from "./permissions.mjs";
import { locatorPattern } from "./reader.mjs";
import { notifyClub } from "./notifications.mjs";
import { personFields, personFrom, visible, visibleArgs } from "./social.mjs";

const palettes = new Set(["ember", "moss", "ocean", "plum", "slate", "sand", "rose", "midnight"]);
const icons = new Set(["book", "bookmark", "candle", "compass", "feather", "lantern", "leaf", "moon", "star", "teacup"]);
const emojis = new Set(["❤️", "😂", "😮", "👏", "📚"]);
const kinds = new Set(["thought", "quote", "reaction", "prediction"]);
const rsvpStates = new Set(["going", "maybe", "declined"]);
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/u;
const presenceLifetime = 90_000;
const earlyJoin = 600_000;
const twoYears = 2 * 366 * 86_400_000;
const featuredLimit = 12;
const replyPage = 50;

const changed = () => new HTTPError(409, "The club changed. Refresh and try again.");
const hostRequired = () => new HTTPError(403, "Only the host can do that.", "host_required");
const unavailableMoment = () => new HTTPError(404, "This moment is unavailable.");
const unavailableSession = () => new HTTPError(404, "This session is unavailable.");

// (user, user): the account in `column` is enabled and neither side has blocked the other.
export const visibleAccount = (column) => `EXISTS (SELECT 1 FROM accounts WHERE id = ${column} AND disabled_at IS NULL)
  AND NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_id = ${column}) OR (blocked_id = ? AND account_id = ${column}))`;
// Every write re-asserts inside its statement that the session is still live, the account enabled and the club role still held.
const liveSession = "EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?) AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND disabled_at IS NULL)";
export const asMember = (c, club) => ({ sql: `${liveSession} AND ${activeMember}`, args: [c.tokenHash, c.now, c.user, club, c.user] });
export const asManager = (c, club) => ({ sql: `${liveSession} AND ${manages}`, args: [c.tokenHash, c.now, c.user, club, c.user, c.user] });
// A write that changed nothing is only acceptable when the caller's authority still holds; otherwise the stale caller learns the truth.
async function confirm(c, result, authority) {
  if (!result.meta.changes && !await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw changed();
}

const momentFields = `moments.id, moments.read_id AS readID, moments.parent_id AS parentID, moments.kind,
  moments.author_id AS authorID, COALESCE(memberships.display_name, accounts.name) AS authorName,
  moments.checkpoint_id AS checkpointID, checkpoints.label AS checkpointLabel, moments.gate, moments.body, moments.quote,
  moments.created_at AS createdAt, moments.edited_at AS editedAt,
  moments.passage_copy_id AS passageCopyID, moments.passage_file_index AS passageFileIndex, moments.passage_locator AS passageLocator,
  moments.passage_copy_id = (SELECT id FROM hosted_copies WHERE read_id = moments.read_id) AS passageCurrent,
  (moments.author_id = ? OR moments.gate = 'none' OR (moments.gate = 'spoiler' AND ?) OR (moments.gate = 'prediction' AND reads.closed_at IS NOT NULL)
    OR EXISTS (SELECT 1 FROM completions WHERE checkpoint_id = moments.checkpoint_id AND account_id = ?)) AS unlocked,
  (SELECT json_group_array(json_object('emoji', emoji, 'accountID', account_id)) FROM moment_reactions
    WHERE moment_id = moments.id AND ${visibleAccount("moment_reactions.account_id")}) AS reactions,
  (SELECT count(*) FROM moments AS replies WHERE replies.parent_id = moments.id AND ${visibleAccount("replies.author_id")}) AS replyCount`;
// Every moment query joins its root (`roots` is NULL for a root) so a reply never outlives the visibility of the moment it answers.
const momentScope = "FROM moments JOIN reads ON reads.id = moments.read_id LEFT JOIN moments AS roots ON roots.id = moments.parent_id";
const momentJoins = `${momentScope} JOIN accounts ON accounts.id = moments.author_id
  LEFT JOIN memberships ON memberships.club_id = reads.club_id AND memberships.account_id = moments.author_id
  LEFT JOIN checkpoints ON checkpoints.id = moments.checkpoint_id`;
const momentArgs = (c, reveal) => [c.user, Number(reveal), c.user, c.user, c.user, c.user, c.user];
// (user, user): the author and, for a reply, the root's author are enabled and unblocked either way.
const momentVisible = `EXISTS (SELECT 1 FROM accounts WHERE id = moments.author_id AND disabled_at IS NULL)
  AND (moments.parent_id IS NULL OR EXISTS (SELECT 1 FROM accounts WHERE id = roots.author_id AND disabled_at IS NULL))
  AND NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_id IN (moments.author_id, roots.author_id))
    OR (blocked_id = ? AND account_id IN (moments.author_id, roots.author_id)))`;
// (user, user): replies and reactions need a moment the member can currently see; spoilers can be revealed at will, predictions cannot.
const engageable = `(moments.author_id = ? OR moments.gate <> 'prediction' OR reads.closed_at IS NOT NULL
  OR EXISTS (SELECT 1 FROM completions WHERE checkpoint_id = moments.checkpoint_id AND account_id = ?))`;
// (id, read, user, user, user, user): a moment in this read the member may currently engage with; replies accept reactions but not replies.
const engageableTarget = (rootOnly) => `EXISTS (SELECT 1 ${momentScope} WHERE moments.id = ? AND moments.read_id = ?
  ${rootOnly ? "AND moments.parent_id IS NULL" : ""} AND ${momentVisible} AND ${engageable})`;
const targetArgs = (c, id, read) => [id, read, c.user, c.user, c.user, c.user];
// (id, read, user, user): the moment exists in this read and is visible to the viewer; managers pass `any` to moderate past blocks.
const visibleTarget = (any = "0") => `EXISTS (SELECT 1 ${momentScope} WHERE moments.id = ? AND moments.read_id = ? AND (${any} OR ${momentVisible}))`;

const selectMoments = (c, reveal, tail, ...args) =>
  c.sql(`SELECT ${momentFields} ${momentJoins} WHERE ${momentVisible} AND ${tail}`, ...momentArgs(c, reveal), c.user, c.user, ...args);

// Concealment hides the place too; an anchor into a replaced copy keeps only its copy ID so nothing navigates the new edition.
function presentMoment(row, viewer) {
  const { unlocked, reactions, passageCopyID, passageFileIndex, passageLocator, passageCurrent, ...moment } = row;
  const concealed = !unlocked;
  const passage = concealed || passageCopyID == null ? null : passageCurrent
    ? { copyID: passageCopyID, fileIndex: passageFileIndex, locator: passageLocator, current: true }
    : { copyID: passageCopyID, fileIndex: null, locator: null, current: false };
  return { ...moment, concealed, isMine: row.authorID === viewer, ...(concealed ? { body: "", quote: null } : {}), passage, reactions: JSON.parse(reactions) };
}

function cursor(value, ascending = false) {
  if (value == null) return ascending ? [-1, ""] : [Number.MAX_SAFE_INTEGER, ""];
  const match = /^(\d{1,16})\.([a-f0-9-]{36})$/u.exec(value);
  if (!match || !Number.isSafeInteger(Number(match[1]))) throw new HTTPError(400, "The page cursor is invalid.", "invalid_cursor");
  return [Number(match[1]), match[2]];
}

const reveals = (c) => c.url.searchParams.get("reveal") === "true";

async function openRead(c, club, read) {
  const state = await c.requireRead(club, read);
  if (state.closedAt !== null) throw new HTTPError(409, "This read has been archived.", "read_archived");
  return state;
}

async function clubHome(c, club, manager) {
  const [clubRows, pageRows, readRows] = await c.batch([
    c.sql("SELECT name FROM clubs WHERE id = ?", club),
    c.sql("SELECT description, welcome, rules, banner_palette AS palette, banner_icon AS icon, updated_at AS updatedAt FROM club_pages WHERE club_id = ?", club),
    c.sql(`SELECT id, title, author, series, created_at AS createdAt, closed_at AS closedAt FROM reads
      WHERE club_id = ? AND closed_at IS NOT NULL ORDER BY closed_at DESC, id DESC LIMIT 50`, club),
  ]);
  if (!clubRows.results[0]) throw new HTTPError(404, "This club is unavailable.");
  const page = pageRows.results[0];
  const { events } = await eventSummaries(c, club, "starts_at + duration_minutes * 60000 > ?", [c.now], 5);
  return response({ clubID: club, name: clubRows.results[0].name,
    description: page?.description ?? null, welcome: page?.welcome ?? null, rules: page?.rules ?? null,
    banner: { palette: page?.palette ?? "ember", icon: page?.icon ?? "book" }, updatedAt: page?.updatedAt ?? null,
    canManage: manager, upcomingSessions: events, previousReads: readRows.results });
}

async function updateHome(c, club) {
  const input = await c.body();
  const values = { description: null, welcome: null, rules: null, banner_palette: "ember", banner_icon: "book" };
  const sets = [];
  for (const [key, max] of [["description", 1000], ["welcome", 1000], ["rules", 3000]]) {
    if (input[key] === undefined) continue;
    values[key] = text(input[key], max, false);
    sets.push(`${key} = excluded.${key}`);
  }
  if (input.banner !== undefined) {
    const banner = input.banner;
    if (!banner || typeof banner !== "object" || !palettes.has(banner.palette) || !icons.has(banner.icon)) {
      throw new HTTPError(400, "Choose a banner palette and icon from the offered set.");
    }
    values.banner_palette = banner.palette;
    values.banner_icon = banner.icon;
    sets.push("banner_palette = excluded.banner_palette", "banner_icon = excluded.banner_icon");
  }
  if (!sets.length) throw new HTTPError(400, "Choose a change to make.");
  passFilter(c.env, values.description, values.welcome, values.rules);
  const authority = asManager(c, club);
  const result = await c.run(`INSERT INTO club_pages (club_id, description, welcome, rules, banner_palette, banner_icon, updated_at, updated_by)
    SELECT ?, ?, ?, ?, ?, ?, ?, ? WHERE ${authority.sql}
    ON CONFLICT(club_id) DO UPDATE SET ${sets.join(", ")}, updated_at = excluded.updated_at, updated_by = excluded.updated_by`,
  club, values.description, values.welcome, values.rules, values.banner_palette, values.banner_icon, c.now, c.user, ...authority.args);
  if (!result.meta.changes) throw hostRequired();
  return clubHome(c, club, true);
}

function rootFilter(c, read) {
  const params = c.url.searchParams;
  const kind = params.get("kind");
  if (kind !== null && !kinds.has(kind)) throw new HTTPError(400, "Choose a moment kind.");
  const upTo = params.get("upTo");
  if (upTo !== null && !uuid.test(upTo)) throw new HTTPError(400, "The checkpoint ID is invalid.");
  const passages = params.get("passages");
  if (passages !== null && passages !== "current") throw new HTTPError(400, "Choose passages=current.");
  const file = params.get("fileIndex");
  if (file !== null && (passages === null || !/^\d{1,3}$/u.test(file))) throw new HTTPError(400, "Choose a file of the current copy.", "invalid_passage");
  const [createdAt, id] = cursor(params.get("before"));
  // Only anchors the viewer can already read are listed, so a hidden spoiler never marks its place in a chapter.
  const anchored = ` AND page.passage_copy_id = (SELECT id FROM hosted_copies WHERE read_id = page.read_id)${file === null ? "" : " AND page.passage_file_index = ?"}
    AND (page.author_id = ? OR page.gate = 'none' OR (page.gate = 'spoiler' AND ?)
      OR (page.gate = 'prediction' AND EXISTS (SELECT 1 FROM reads WHERE id = page.read_id AND closed_at IS NOT NULL))
      OR EXISTS (SELECT 1 FROM completions WHERE checkpoint_id = page.checkpoint_id AND account_id = ?))`;
  return {
    sql: `page.read_id = ? AND page.parent_id IS NULL AND (page.created_at, page.id) < (?, ?) AND ${visibleAccount("page.author_id")}` +
      (kind ? " AND page.kind = ?" : "") +
      (upTo ? ` AND (page.checkpoint_id IS NULL OR (SELECT sort_order FROM checkpoints WHERE id = page.checkpoint_id)
        <= (SELECT sort_order FROM checkpoints WHERE id = ? AND read_id = ?))` : "") +
      (passages ? anchored : ""),
    args: [read, createdAt, id, c.user, c.user, ...(kind ? [kind] : []), ...(upTo ? [upTo, read] : []),
      ...(passages ? [...(file === null ? [] : [Number(file)]), c.user, Number(reveals(c)), c.user] : [])],
    upTo,
  };
}

const editionStatements = (c, read) => [
  c.sql("SELECT label, updated_at AS updatedAt FROM read_editions WHERE read_id = ? AND account_id = ?", read, c.user),
  c.sql(`SELECT edition_checkpoints.checkpoint_id AS checkpointID, chapter, page, audio_seconds AS audioSeconds
    FROM edition_checkpoints JOIN checkpoints ON checkpoints.id = edition_checkpoints.checkpoint_id
    WHERE edition_checkpoints.read_id = ? AND edition_checkpoints.account_id = ? ORDER BY checkpoints.sort_order`, read, c.user),
];
const editionFrom = (labels, checkpoints) => labels.results[0] ? { ...labels.results[0], checkpoints: checkpoints.results } : null;

async function listMoments(c, club, read) {
  await c.requireMembership(club);
  const state = await c.requireRead(club, read);
  const filter = rootFilter(c, read);
  if (filter.upTo && !await c.first("SELECT 1 FROM checkpoints WHERE id = ? AND read_id = ?", filter.upTo, read)) {
    throw new HTTPError(404, "This checkpoint is unavailable.");
  }
  const roots = (limit) => `SELECT page.id FROM moments AS page WHERE ${filter.sql} ORDER BY page.created_at DESC, page.id DESC LIMIT ${limit}`;
  const [page, replyRows, completed, labels, mapped] = await c.batch([
    selectMoments(c, reveals(c), `moments.id IN (${roots(41)}) ORDER BY moments.created_at DESC, moments.id DESC`, ...filter.args),
    selectMoments(c, reveals(c), `moments.parent_id IN (${roots(40)}) ORDER BY moments.created_at, moments.id LIMIT 400`, ...filter.args),
    c.sql("SELECT checkpoint_id AS id FROM completions JOIN checkpoints ON checkpoints.id = checkpoint_id WHERE read_id = ? AND account_id = ? ORDER BY sort_order", read, c.user),
    ...editionStatements(c, read),
  ]);
  const moments = page.results.slice(0, 40).map((row) => presentMoment(row, c.user));
  const replies = {};
  for (const row of replyRows.results) (replies[row.parentID] ??= []).push(presentMoment(row, c.user));
  const last = moments.at(-1);
  return response({ moments, replies, before: page.results.length > moments.length ? `${last.createdAt}.${last.id}` : null,
    archived: state.closedAt != null, viewer: { completedCheckpointIDs: completed.results.map(({ id }) => id), edition: editionFrom(labels, mapped) } });
}

async function createMoment(c, club, read) {
  await c.requireMembership(club, "member");
  await openRead(c, club, read);
  const input = await c.body();
  const body = text(input.body, 1000);
  const parent = text(input.parentID, 36, false);
  let row;
  if (parent && input.passage != null) throw invalidPassage();
  if (parent) {
    const original = await c.first(`SELECT moments.checkpoint_id AS checkpointID, moments.gate ${momentScope}
      WHERE moments.id = ? AND moments.read_id = ? AND moments.parent_id IS NULL AND ${momentVisible} AND ${engageable}`, parent, read, c.user, c.user, c.user, c.user);
    if (!original) throw new HTTPError(404, "The original moment is unavailable.");
    row = { kind: "reply", quote: null, checkpoint: original.checkpointID, gate: original.gate };
    passFilter(c.env, body);
  } else {
    if (!kinds.has(input.kind)) throw new HTTPError(400, "Choose a moment kind.");
    if (input.isSpoiler !== undefined && typeof input.isSpoiler !== "boolean") throw new HTTPError(400, "Choose a spoiler setting.");
    const quote = text(input.quote, 600, false);
    const checkpoint = input.checkpointID == null ? null : text(input.checkpointID, 36);
    if ((input.isSpoiler || input.kind === "prediction") && !checkpoint) {
      throw new HTTPError(400, "Choose the checkpoint that reveals this moment.", "checkpoint_required");
    }
    if (checkpoint && !await c.first("SELECT 1 FROM checkpoints WHERE id = ? AND read_id = ?", checkpoint, read)) {
      throw new HTTPError(404, "This checkpoint is unavailable.");
    }
    passFilter(c.env, body, quote);
    row = { kind: input.kind, quote, checkpoint, gate: input.kind === "prediction" ? "prediction" : input.isSpoiler ? "spoiler" : "none",
      passage: await passageInput(c, read, input.passage, quote) };
  }
  const passage = row.passage ?? { copyID: null, fileIndex: null, locator: null };
  await c.rateLimit("moment", c.user, 30, 60_000);
  const id = crypto.randomUUID();
  const authority = asMember(c, club);
  const result = await c.run(`INSERT INTO moments (id, read_id, author_id, parent_id, kind, body, quote, checkpoint_id, gate, created_at,
      passage_copy_id, passage_file_index, passage_locator)
    SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${authority.sql}
    AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ? AND closed_at IS NULL)
    AND (? IS NULL OR EXISTS (SELECT 1 FROM checkpoints WHERE id = ? AND read_id = ?))
    AND (? IS NULL OR ${engageableTarget(true)})
    AND (? IS NULL OR EXISTS (SELECT 1 FROM hosted_copies WHERE read_id = ? AND id = ?))`,
  id, read, c.user, parent, row.kind, body, row.quote, row.checkpoint, row.gate, c.now, passage.copyID, passage.fileIndex, passage.locator,
  ...authority.args, read, club, row.checkpoint, row.checkpoint, read, parent, ...targetArgs(c, parent, read), passage.copyID, read, passage.copyID);
  if (!result.meta.changes) {
    if (passage.copyID && !await c.first("SELECT 1 FROM hosted_copies WHERE read_id = ? AND id = ?", read, passage.copyID)) throw copyChanged();
    throw changed();
  }
  return response({ id }, 201);
}

const invalidPassage = () => new HTTPError(400, "Choose a passage in this club's EPUB copy.", "invalid_passage");
const copyChanged = () => new HTTPError(409, "The club copy changed. Reopen the book and choose the passage again.", "copy_changed");

// The CFI is the bundled reader's for this exact copy and means nothing in any other.
async function passageInput(c, read, value, quote) {
  if (value == null) return null;
  if (!c.env.CLUB_MEDIA) throw new HTTPError(404, "This instance does not host club copies.", "reader_unavailable");
  if (typeof value !== "object" || Array.isArray(value) || typeof value.copyID !== "string" || !uuid.test(value.copyID) ||
    !Number.isInteger(value.fileIndex) || value.fileIndex < 0 || typeof value.locator !== "string" || !locatorPattern.test(value.locator)) {
    throw invalidPassage();
  }
  if (quote == null) throw new HTTPError(400, "Include the passage text as the quote.", "quote_required");
  const manifest = await hostedManifest(c, read);
  if (manifest?.id !== value.copyID) throw copyChanged();
  if (manifest.files[value.fileIndex]?.contentType !== "application/epub+zip") throw invalidPassage();
  return { copyID: value.copyID, fileIndex: value.fileIndex, locator: value.locator };
}

async function replyPageOf(c, id, read, after) {
  const [createdAt, cursorID] = cursor(after, true);
  const rows = (await selectMoments(c, reveals(c), `moments.parent_id = ? AND moments.read_id = ? AND (moments.created_at, moments.id) > (?, ?)
    ORDER BY moments.created_at, moments.id LIMIT ${replyPage + 1}`, id, read, createdAt, cursorID).all()).results;
  const replies = rows.slice(0, replyPage).map((row) => presentMoment(row, c.user));
  const last = replies.at(-1);
  return { replies, after: rows.length > replies.length ? `${last.createdAt}.${last.id}` : null };
}

async function momentDetail(c, club, read, id) {
  await c.requireMembership(club);
  await c.requireRead(club, read);
  const row = (await selectMoments(c, reveals(c), "moments.id = ? AND moments.read_id = ?", id, read).all()).results[0];
  if (!row) throw unavailableMoment();
  return response({ ...presentMoment(row, c.user), ...await replyPageOf(c, id, read, null) });
}

async function momentReplies(c, club, read, id) {
  await c.requireMembership(club);
  await c.requireRead(club, read);
  const root = await c.first(`SELECT replyCount FROM (SELECT ${momentFields} ${momentJoins}
    WHERE ${momentVisible} AND moments.id = ? AND moments.read_id = ? AND moments.parent_id IS NULL)`, ...momentArgs(c, false), c.user, c.user, id, read);
  if (!root) throw unavailableMoment();
  return response({ ...await replyPageOf(c, id, read, c.url.searchParams.get("after")), replyCount: root.replyCount });
}

// Authors revise their words only; kind, checkpoint, gate and a passage with its quote never move, and a prediction stays exactly as it was made.
async function editMoment(c, club, read, id) {
  await c.requireMembership(club, "member");
  await openRead(c, club, read);
  const input = await c.body();
  const body = text(input.body, 1000);
  const quote = text(input.quote, 600, false);
  passFilter(c.env, body, quote);
  const moment = await c.first(`SELECT moments.author_id AS authorID, moments.kind ${momentScope} WHERE moments.id = ? AND moments.read_id = ? AND ${momentVisible}`,
    id, read, c.user, c.user);
  if (!moment) throw unavailableMoment();
  if (moment.authorID !== c.user) throw new HTTPError(403, "Only the author can edit this moment.", "author_required");
  if (moment.kind === "prediction") throw new HTTPError(409, "Predictions stay as they were made. Delete it and make a new one.", "prediction_locked");
  const authority = asMember(c, club);
  const result = await c.run(`UPDATE moments SET body = ?, quote = CASE WHEN kind = 'reply' THEN NULL WHEN passage_copy_id IS NOT NULL THEN quote ELSE ? END, edited_at = ?
    WHERE id = ? AND read_id = ? AND author_id = ? AND kind <> 'prediction' AND ${authority.sql} AND ${visibleTarget()}
    AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND closed_at IS NULL)`, body, quote, c.now, id, read, c.user, ...authority.args, id, read, c.user, c.user, read);
  if (!result.meta.changes) throw changed();
  return response({ ok: true });
}

// Managers moderate every moment in their club; blocks only shape what ordinary members see.
async function removeMoment(c, club, read, id) {
  const { manager } = await c.requireMembership(club);
  await c.requireRead(club, read);
  const moment = await c.first(`SELECT moments.author_id AS authorID ${momentScope} WHERE moments.id = ? AND moments.read_id = ? AND (? OR ${momentVisible})`,
    id, read, Number(manager), c.user, c.user);
  if (!moment) throw unavailableMoment();
  if (moment.authorID !== c.user && !manager) throw new HTTPError(403, "Only the author or host can remove this moment.", "host_required");
  const result = await c.run(`DELETE FROM moments WHERE id = ? AND read_id = ? AND ${liveSession} AND ((author_id = ? AND ${activeMember}) OR ${manages})`,
    id, read, c.tokenHash, c.now, c.user, c.user, club, c.user, club, c.user, c.user);
  if (!result.meta.changes) throw changed();
  return response({ ok: true });
}

async function react(c, club, read, id) {
  await c.requireMembership(club, "member");
  await c.requireRead(club, read);
  const { emoji, enabled } = await c.body();
  if (!emojis.has(emoji) || typeof enabled !== "boolean") throw new HTTPError(400, "Choose a supported reaction.");
  const authority = asMember(c, club);
  if (!enabled) {
    const removed = await c.run(`DELETE FROM moment_reactions WHERE moment_id = ? AND account_id = ? AND emoji = ? AND ${authority.sql}
      AND EXISTS (SELECT 1 FROM moments WHERE id = ? AND read_id = ?)`, id, c.user, emoji, ...authority.args, id, read);
    await confirm(c, removed, authority);
    return response({ ok: true });
  }
  if (!await c.first(`SELECT 1 WHERE ${engageableTarget(false)}`, ...targetArgs(c, id, read))) throw unavailableMoment();
  const result = await c.run(`INSERT INTO moment_reactions (moment_id, account_id, emoji) SELECT ?, ?, ? WHERE ${authority.sql} AND ${engageableTarget(false)}
    ON CONFLICT(moment_id, account_id, emoji) DO UPDATE SET emoji = excluded.emoji`, id, c.user, emoji, ...authority.args, ...targetArgs(c, id, read));
  if (!result.meta.changes) throw changed();
  return response({ ok: true });
}

// Reporting needs a moment the reporter can currently see exists; concealed text is fine, blocked or disabled authors are not.
async function report(c, club, read, id) {
  await c.requireMembership(club, "member");
  await c.requireRead(club, read);
  const reason = text((await c.body()).reason, 400);
  if (!await c.first(`SELECT 1 WHERE ${visibleTarget()}`, id, read, c.user, c.user)) throw unavailableMoment();
  await c.rateLimit("report", c.user, 20, 3_600_000);
  const authority = asMember(c, club);
  const result = await c.run(`INSERT INTO moment_reports (id, club_id, reporter_id, moment_id, reason, created_at) SELECT ?, ?, ?, ?, ?, ? WHERE ${authority.sql} AND ${visibleTarget()}
    AND NOT EXISTS (SELECT 1 FROM moment_reports WHERE moment_id = ? AND reporter_id = ? AND resolved_at IS NULL)`,
  crypto.randomUUID(), club, c.user, id, reason, c.now, ...authority.args, id, read, c.user, c.user, id, c.user);
  await confirm(c, result, authority);
  return response({ ok: true });
}

// Review is an explicit moderation step, so managers see the reported text here even when a gate conceals it elsewhere.
async function momentReports(c, club, id) {
  await c.requireMembership(club, true);
  if (!id && c.method === "GET") {
    const rows = await c.all(`SELECT moment_reports.id, moment_reports.moment_id AS momentID, moment_reports.reason, moment_reports.created_at AS createdAt,
      COALESCE(reporterMembership.display_name, reporters.name) AS reporterName,
      moments.kind, moments.body, moments.quote, moments.gate, moments.author_id AS authorID,
      COALESCE(authorMembership.display_name, authors.name) AS authorName, moments.read_id AS readID, reads.title AS readTitle
      FROM moment_reports LEFT JOIN moments ON moments.id = moment_reports.moment_id LEFT JOIN reads ON reads.id = moments.read_id
      LEFT JOIN accounts AS reporters ON reporters.id = moment_reports.reporter_id
      LEFT JOIN memberships AS reporterMembership ON reporterMembership.club_id = moment_reports.club_id AND reporterMembership.account_id = moment_reports.reporter_id
      LEFT JOIN accounts AS authors ON authors.id = moments.author_id
      LEFT JOIN memberships AS authorMembership ON authorMembership.club_id = moment_reports.club_id AND authorMembership.account_id = moments.author_id
      WHERE moment_reports.club_id = ? AND moment_reports.resolved_at IS NULL ORDER BY moment_reports.created_at LIMIT 100`, club);
    return response(rows.map(({ id: reportID, momentID, reason, createdAt, reporterName, kind, ...moment }) =>
      ({ id: reportID, momentID, reason, createdAt, reporterName, moment: kind ? { kind, ...moment } : null })));
  }
  if (id && c.path.length === 4 && c.method === "POST") {
    const input = await c.body();
    if (typeof input.removeMoment !== "boolean") throw new HTTPError(400, "Choose a resolution.");
    const authority = asManager(c, club);
    const results = await c.batch([
      c.sql(`DELETE FROM moments WHERE ? AND id = (SELECT moment_id FROM moment_reports WHERE id = ? AND club_id = ? AND resolved_at IS NULL) AND ${authority.sql}`,
        Number(input.removeMoment), id, club, ...authority.args),
      c.sql(`UPDATE moment_reports SET resolved_at = ?, resolved_by = ?, resolution = ? WHERE id = ? AND club_id = ? AND resolved_at IS NULL AND ${authority.sql}`,
        c.now, c.user, input.removeMoment ? "removed" : "kept", id, club, ...authority.args),
    ]);
    if (!results[1].meta.changes) throw new HTTPError(404, "This report is unavailable.");
    return response({ ok: true });
  }
  return null;
}

async function showScrapbook(c, club, read) {
  const { manager } = await c.requireMembership(club);
  const state = await c.requireRead(club, read);
  if (state.closedAt == null) throw new HTTPError(409, "The scrapbook opens once this read is finished.", "read_in_progress");
  const reveal = reveals(c);
  // Group reviews are club members' social review posts about the linked book's page, under the social visibility rules.
  const reviewJoins = "FROM social_posts p JOIN social_posts r ON r.id = p.id JOIN books ON books.id = p.book_id";
  const reviewWhere = `WHERE p.root_id IS NULL AND p.kind = 'review' AND COALESCE(books.page_id, books.id) =
      (SELECT COALESCE(books.page_id, books.id) FROM read_books JOIN books ON books.id = read_books.book_id WHERE read_id = ?)
    AND EXISTS (SELECT 1 FROM memberships WHERE club_id = ? AND account_id = p.author_id AND state = 'active') AND ${visible("p", "r")}`;
  const reacted = (condition, limit) => c.sql(`SELECT * FROM (SELECT ${momentFields}, (SELECT count(*) FROM moment_reactions WHERE moment_id = moments.id
      AND ${visibleAccount("moment_reactions.account_id")}) AS reactionCount ${momentJoins}
    WHERE ${momentVisible} AND moments.read_id = ? AND moments.parent_id IS NULL)
    WHERE ${condition} ORDER BY reactionCount DESC, createdAt, id LIMIT ${limit}`, ...momentArgs(c, reveal), c.user, c.user, c.user, c.user, read);
  const [readRows, members, finished, polls, featured, favorites, predictions, timeline, books, reviewRows, reviewTotals, quotes, stats] = await c.batch([
    c.sql("SELECT id, title, author, series, created_at AS createdAt, closed_at AS closedAt FROM reads WHERE id = ?", read),
    c.sql("SELECT count(*) AS n FROM memberships JOIN accounts ON accounts.id = account_id AND disabled_at IS NULL WHERE club_id = ? AND state = 'active'", club),
    c.sql(`SELECT (SELECT count(*) FROM completions JOIN memberships ON memberships.account_id = completions.account_id
      AND memberships.club_id = ? AND memberships.state = 'active' JOIN accounts ON accounts.id = completions.account_id AND accounts.disabled_at IS NULL
      WHERE completions.checkpoint_id = final.id) AS n
      FROM (SELECT id FROM checkpoints WHERE read_id = ? ORDER BY sort_order DESC LIMIT 1) AS final`, club, read),
    c.sql(`SELECT polls.id, polls.name, polls.closed_at AS closedAt, nominations.name AS winnerName, nominations.author AS winnerAuthor,
      CASE WHEN ${visibleAccount("nominations.account_id")} THEN nominations.reason END AS winnerReason,
      (SELECT count(*) FROM votes WHERE poll_id = polls.id) AS votes FROM polls LEFT JOIN nominations ON nominations.id = polls.winner_id
      WHERE polls.started_read_id = ? AND polls.club_id = ?`, c.user, c.user, read, club),
    selectMoments(c, reveal, `moments.id IN (SELECT moment_id FROM featured_moments WHERE read_id = ?) AND moments.parent_id IS NULL
      ORDER BY (SELECT created_at FROM featured_moments WHERE moment_id = moments.id), moments.id`, read),
    reacted("reactionCount > 0", 8),
    selectMoments(c, reveal, "moments.read_id = ? AND moments.kind = 'prediction' ORDER BY moments.created_at, moments.id LIMIT 101", read),
    selectMoments(c, reveal, "moments.read_id = ? AND moments.parent_id IS NULL ORDER BY moments.created_at, moments.id LIMIT 41", read),
    c.sql("SELECT books.id, books.title, books.author, books.isbn FROM read_books JOIN books ON books.id = read_books.book_id WHERE read_id = ?", read),
    c.sql(`SELECT p.id, p.body, p.rating, p.is_spoiler AS isSpoiler, p.created_at AS createdAt, ${personFields("authors", "authorProfiles", "author")}
      ${reviewJoins} JOIN accounts authors ON authors.id = p.author_id LEFT JOIN profiles authorProfiles ON authorProfiles.account_id = p.author_id
      ${reviewWhere} ORDER BY p.created_at DESC, p.id DESC LIMIT 20`, read, club, ...visibleArgs(c.user)),
    c.sql(`SELECT count(*) AS count, avg(p.rating) AS average ${reviewJoins} ${reviewWhere}`, read, club, ...visibleArgs(c.user)),
    reacted("quote IS NOT NULL", 12),
    c.sql(`SELECT COALESCE(sum(moments.parent_id IS NULL), 0) AS moments, COALESCE(sum(moments.parent_id IS NULL AND moments.quote IS NOT NULL), 0) AS quotes,
      COALESCE(sum(moments.passage_copy_id IS NOT NULL), 0) AS passages, COALESCE(sum(moments.parent_id IS NOT NULL), 0) AS replies,
      (SELECT count(*) FROM club_events JOIN reads AS span ON span.id = ? WHERE club_events.club_id = ?
        AND club_events.starts_at BETWEEN span.created_at AND span.closed_at) AS sessions
      ${momentScope} WHERE moments.read_id = ? AND ${momentVisible}`, read, club, read, c.user, c.user),
  ]);
  const poll = polls.results[0];
  const present = (rows, limit = rows.results.length) => rows.results.slice(0, limit).map((row) => presentMoment(row, c.user));
  const reviews = reviewRows.results.map(({ authorID, authorName, authorUsername, authorIcon, authorPalette, isSpoiler, body, ...review }) => {
    const concealed = Boolean(isSpoiler) && authorID !== c.user && !reveal;
    return { ...review, author: personFrom({ authorID, authorName, authorUsername, authorIcon, authorPalette }, "author"),
      isSpoiler: Boolean(isSpoiler), concealed, body: concealed ? "" : body };
  });
  return response({ read: readRows.results[0], memberCount: members.results[0].n, completionCount: finished.results[0]?.n ?? null,
    poll: poll ? { id: poll.id, name: poll.name, closedAt: poll.closedAt, votes: poll.votes,
      winner: poll.winnerName == null ? null : { name: poll.winnerName, author: poll.winnerAuthor, ...(poll.winnerReason == null ? {} : { reason: poll.winnerReason }) } } : null,
    book: books.results[0] ?? null, reviews, reviewSummary: { count: reviewTotals.results[0].count, average: reviewTotals.results[0].average ?? null },
    featured: present(featured), favorites: present(favorites), predictions: present(predictions, 100), timeline: present(timeline, 40),
    quotes: present(quotes), stats: stats.results[0],
    truncated: { predictions: predictions.results.length > 100, timeline: timeline.results.length > 40 }, canCurate: manager });
}

async function feature(c, club, read) {
  await c.requireMembership(club, true);
  await c.requireRead(club, read);
  const momentID = text((await c.body()).momentID, 36);
  const authority = asManager(c, club);
  const result = await c.run(`INSERT OR IGNORE INTO featured_moments (read_id, moment_id, featured_by, created_at) SELECT ?, ?, ?, ? WHERE ${authority.sql}
    AND EXISTS (SELECT 1 FROM moments WHERE id = ? AND read_id = ? AND parent_id IS NULL)
    AND (SELECT count(*) FROM featured_moments WHERE read_id = ?) < ?`, read, momentID, c.user, c.now, ...authority.args, momentID, read, read, featuredLimit);
  if (!result.meta.changes) {
    if (await c.first("SELECT 1 FROM featured_moments WHERE read_id = ? AND moment_id = ?", read, momentID)) return response({ ok: true });
    const moment = await c.first("SELECT parent_id AS parentID FROM moments WHERE id = ? AND read_id = ?", momentID, read);
    if (!moment) throw unavailableMoment();
    if (moment.parentID) throw new HTTPError(400, "Feature a moment, not a reply.");
    if ((await c.first("SELECT count(*) AS n FROM featured_moments WHERE read_id = ?", read)).n >= featuredLimit) {
      throw new HTTPError(409, `A scrapbook features up to ${featuredLimit} moments.`, "featured_limit");
    }
    throw hostRequired();
  }
  return response({ ok: true }, 201);
}

async function unfeature(c, club, read, momentID) {
  await c.requireMembership(club, true);
  await c.requireRead(club, read);
  const authority = asManager(c, club);
  const result = await c.run(`DELETE FROM featured_moments WHERE read_id = ? AND moment_id = ? AND ${authority.sql}`, read, momentID, ...authority.args);
  if (!result.meta.changes && !await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw hostRequired();
  return response({ ok: true });
}

async function eventSummaries(c, club, clause, args, limit) {
  const scope = `SELECT id FROM club_events WHERE club_id = ? AND ${clause} ORDER BY starts_at, id LIMIT ${limit}`;
  const activeMembers = "JOIN memberships ON memberships.account_id = participants.account_id AND memberships.club_id = ? AND memberships.state = 'active'";
  const [events, rsvps, mine, presence, current] = await c.batch([
    c.sql(`SELECT id, club_id AS clubID, title, description, starts_at AS startsAt, duration_minutes AS durationMinutes, created_by AS createdBy,
      created_at AS createdAt, updated_at AS updatedAt FROM club_events WHERE club_id = ? AND ${clause} ORDER BY starts_at, id LIMIT ${limit}`, club, ...args),
    c.sql(`SELECT event_id AS eventID, status, count(*) AS count FROM event_rsvps AS participants ${activeMembers}
      WHERE event_id IN (${scope}) AND ${visibleAccount("participants.account_id")} GROUP BY event_id, status`, club, club, ...args, c.user, c.user),
    c.sql(`SELECT event_id AS eventID, status FROM event_rsvps WHERE account_id = ? AND event_id IN (${scope})`, c.user, club, ...args),
    c.sql(`SELECT event_id AS eventID, count(*) AS count FROM event_presence AS participants ${activeMembers}
      WHERE event_id IN (${scope}) AND expires_at > ? AND ${visibleAccount("participants.account_id")} GROUP BY event_id`, club, club, ...args, c.now, c.user, c.user),
    c.sql("SELECT id FROM reads WHERE club_id = ? AND closed_at IS NULL", club),
  ]);
  const counts = new Map();
  for (const { eventID, status, count } of rsvps.results) counts.set(eventID, { ...counts.get(eventID), [status]: count });
  const own = new Map(mine.results.map(({ eventID, status }) => [eventID, status]));
  const present = new Map(presence.results.map(({ eventID, count }) => [eventID, count]));
  const readID = current.results[0]?.id ?? null;
  return { serverTime: c.now, events: events.results.map((event) => {
    const endsAt = event.startsAt + event.durationMinutes * 60_000;
    return { ...event, endsAt, status: c.now >= endsAt ? "ended" : c.now >= event.startsAt - earlyJoin ? "live" : "scheduled",
      rsvp: { going: 0, maybe: 0, declined: 0, ...counts.get(event.id) }, myRSVP: own.get(event.id) ?? null, presenceCount: present.get(event.id) ?? 0,
      discussion: readID ? { clubID: club, readID, threadID: "general" } : null };
  }) };
}

function eventInput(c, input, partial) {
  const fields = {};
  if (!partial || input.title !== undefined) fields.title = text(input.title, 120);
  if (!partial || input.description !== undefined) fields.description = text(input.description, 2000, false);
  if (!partial || input.startsAt !== undefined) {
    const startsAt = date(input.startsAt);
    if (startsAt == null || startsAt < c.now - 3_600_000 || startsAt > c.now + twoYears) throw new HTTPError(400, "Choose a start time between now and two years ahead.");
    fields.startsAt = startsAt;
  }
  if (!partial || input.durationMinutes !== undefined) {
    const duration = partial ? input.durationMinutes : input.durationMinutes ?? 60;
    if (!Number.isInteger(duration) || duration < 15 || duration > 600) throw new HTTPError(400, "Sessions last 15 minutes to 10 hours.");
    fields.durationMinutes = duration;
  }
  if (!Object.keys(fields).length) throw new HTTPError(400, "Choose a change to make.");
  passFilter(c.env, fields.title, fields.description);
  return fields;
}

// Notifications ride in the same transaction, guarded by the manager's authority and by the row the write was meant to leave behind.
const notifyGuard = (club, id, c, updated = null) => ({
  sql: `${manages} AND EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ?${updated == null ? "" : " AND updated_at = ?"})`,
  args: [club, c.user, c.user, id, club, ...(updated == null ? [] : [updated])],
});

async function createEvent(c, club) {
  await c.requireMembership(club, true);
  const fields = eventInput(c, await c.body(), false);
  const id = crypto.randomUUID();
  const authority = asManager(c, club);
  const results = await c.batch([
    c.sql(`INSERT INTO club_events (id, club_id, title, description, starts_at, duration_minutes, created_by, created_at, updated_at)
      SELECT ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${authority.sql}`,
    id, club, fields.title, fields.description, fields.startsAt, fields.durationMinutes, c.user, c.now, c.now, ...authority.args),
    c.sql("INSERT INTO activity SELECT ?, ?, ?, 'sessionScheduled', ?, ? WHERE EXISTS (SELECT 1 FROM club_events WHERE id = ?)",
      crypto.randomUUID(), club, c.user, fields.title, c.now, id),
    notifyClub(c, { kind: "club_event", clubID: club, targetID: id, subjectKey: "event:" + id, guard: notifyGuard(club, id, c) }),
  ]);
  if (!results[0].meta.changes) throw hostRequired();
  return response({ id }, 201);
}

const missingEvent = async (c, club, id) => await c.first("SELECT 1 FROM club_events WHERE id = ? AND club_id = ?", id, club) ? hostRequired() : unavailableSession();

async function updateEvent(c, club, id) {
  await c.requireMembership(club, true);
  const fields = eventInput(c, await c.body(), true);
  const columns = { title: "title", description: "description", startsAt: "starts_at", durationMinutes: "duration_minutes" };
  const keys = Object.keys(fields);
  const authority = asManager(c, club);
  const timing = keys.filter((key) => key === "startsAt" || key === "durationMinutes");
  // Runs first so it compares against the stored times; resending unchanged times keeps a live room.
  const reopen = timing.length ? [c.sql(`UPDATE event_rooms SET phase = 'open', phase_started_at = ?, phase_ends_at = NULL, version = version + 1,
      updated_by = ?, updated_at = ? WHERE event_id = ? AND ${authority.sql}
      AND EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ? AND (${timing.map((key) => `${columns[key]} <> ?`).join(" OR ")}))`,
  c.now, c.user, c.now, id, ...authority.args, id, club, ...timing.map((key) => fields[key]))] : [];
  const results = await c.batch([
    ...reopen,
    c.sql(`UPDATE club_events SET ${keys.map((key) => `${columns[key]} = ?`).join(", ")}, updated_at = ?
      WHERE id = ? AND club_id = ? AND ${authority.sql}`, ...keys.map((key) => fields[key]), c.now, id, club, ...authority.args),
    notifyClub(c, { kind: "club_event_changed", clubID: club, targetID: id, subjectKey: `event:${id}:${c.now}`, guard: notifyGuard(club, id, c, c.now) }),
  ]);
  if (!results[reopen.length].meta.changes) throw await missingEvent(c, club, id);
  return response({ ok: true });
}

// Cancelling removes the session's own notifications so nobody is pointed at a session that no longer exists.
async function deleteEvent(c, club, id) {
  await c.requireMembership(club, true);
  const authority = asManager(c, club);
  const exists = "EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ?)";
  const results = await c.batch([
    c.sql(`DELETE FROM notifications WHERE club_id = ? AND kind IN ('club_event', 'club_event_changed') AND (subject_key = ? OR subject_key LIKE ?)
      AND ${exists} AND ${authority.sql}`, club, "event:" + id, `event:${id}:%`, id, club, ...authority.args),
    c.sql(`DELETE FROM club_events WHERE id = ? AND club_id = ? AND ${authority.sql}`, id, club, ...authority.args),
  ]);
  if (!results[1].meta.changes) throw await missingEvent(c, club, id);
  return response({ ok: true });
}

async function eventDetail(c, club, id) {
  await c.requireMembership(club);
  const { serverTime, events } = await eventSummaries(c, club, "id = ?", [id], 1);
  if (!events.length) throw unavailableSession();
  const people = (table, columns, condition, ...args) => c.sql(`SELECT participants.account_id AS accountID, COALESCE(memberships.display_name, accounts.name) AS name, ${columns}
    FROM ${table} AS participants JOIN memberships ON memberships.account_id = participants.account_id AND memberships.club_id = ? AND memberships.state = 'active'
    JOIN accounts ON accounts.id = participants.account_id WHERE participants.event_id = ? AND ${condition} AND ${visibleAccount("participants.account_id")}
    ORDER BY name, participants.account_id`, club, id, ...args, c.user, c.user);
  const [participants, present, room] = await c.batch([
    people("event_rsvps", "participants.status", "1"),
    people("event_presence", "participants.expires_at AS expiresAt", "participants.expires_at > ?", c.now),
    roomQuery(c, id),
  ]);
  return response({ ...events[0], serverTime, participants: participants.results, present: present.results,
    room: roomState(room.results[0], events[0], serverTime) });
}

const roomPhases = new Set(["open", "reading", "discussion"]);
const roomQuery = (c, id) => c.sql(`SELECT phase, phase_started_at AS startedAt, phase_ends_at AS endsAt, version, updated_at AS updatedAt
  FROM event_rooms WHERE event_id = ?`, id);

// Resolved on every read, without a background job: an elapsed reading timer becomes discussion, an elapsed discussion reopens.
function roomState(row, event, now) {
  const version = row?.version ?? 0;
  const updatedAt = row?.updatedAt ?? null;
  if (now >= event.endsAt) return { phase: "ended", phaseStartedAt: event.endsAt, phaseEndsAt: null, nextPhase: null, version, updatedAt };
  if (!row || now < event.startsAt - earlyJoin) return { phase: "open", phaseStartedAt: null, phaseEndsAt: null, nextPhase: null, version, updatedAt };
  let { phase, startedAt, endsAt } = row;
  if (endsAt != null) endsAt = Math.min(endsAt, event.endsAt);
  if (endsAt != null && now >= endsAt) {
    [phase, startedAt, endsAt] = [phase === "reading" ? "discussion" : "open", endsAt, null];
  }
  const nextPhase = endsAt == null ? null : phase === "reading" ? "discussion" : "open";
  return { phase, phaseStartedAt: startedAt, phaseEndsAt: endsAt, nextPhase, version, updatedAt };
}

async function setRoom(c, club, id) {
  await c.requireMembership(club, true);
  const input = await c.body();
  if (!roomPhases.has(input.phase)) throw new HTTPError(400, "Choose open, reading or discussion.");
  if (!Number.isSafeInteger(input.version) || input.version < 0) throw new HTTPError(400, "Send the room version you last saw.");
  const minutes = input.minutes ?? null;
  if (minutes !== null && (!Number.isInteger(minutes) || minutes < 1 || minutes > 180 || input.phase === "open")) {
    throw new HTTPError(400, "Timers run from 1 to 180 minutes, and an open room has none.");
  }
  if (input.phase === "reading" && minutes === null) throw new HTTPError(400, "Choose how long the quiet reading lasts.");
  const authority = asManager(c, club);
  const live = "EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ? AND starts_at - ? <= ? AND starts_at + duration_minutes * 60000 > ?)";
  const liveArgs = [id, club, earlyJoin, c.now, c.now];
  // Clamped inside the write so a concurrent reschedule cannot leave the timer past the session.
  const result = await c.run(`INSERT INTO event_rooms (event_id, phase, phase_started_at, phase_ends_at, version, updated_by, updated_at)
    SELECT ?, ?, ?, CASE WHEN ? IS NULL THEN NULL ELSE min(?, (SELECT starts_at + duration_minutes * 60000 FROM club_events WHERE id = ?)) END, 1, ?, ?
    WHERE ${authority.sql} AND ${live} AND COALESCE((SELECT version FROM event_rooms WHERE event_id = ?), 0) = ?
    ON CONFLICT(event_id) DO UPDATE SET phase = excluded.phase, phase_started_at = excluded.phase_started_at, phase_ends_at = excluded.phase_ends_at,
      version = event_rooms.version + 1, updated_by = excluded.updated_by, updated_at = excluded.updated_at WHERE event_rooms.version = ?`,
  id, input.phase, c.now, minutes, c.now + (minutes ?? 0) * 60_000, id, c.user, c.now, ...authority.args, ...liveArgs, id, input.version, input.version);
  if (!result.meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw hostRequired();
    if (!await c.first("SELECT 1 FROM club_events WHERE id = ? AND club_id = ?", id, club)) throw unavailableSession();
    if (!await c.first(`SELECT 1 WHERE ${live}`, ...liveArgs)) throw new HTTPError(409, "This session is not live right now.", "session_not_live");
    throw new HTTPError(409, "Someone else changed the room. Refresh and try again.", "room_changed");
  }
  const [event, room] = await c.batch([
    c.sql("SELECT starts_at AS startsAt, starts_at + duration_minutes * 60000 AS endsAt FROM club_events WHERE id = ?", id),
    roomQuery(c, id),
  ]);
  if (!event.results[0]) throw unavailableSession();
  return response({ room: roomState(room.results[0], event.results[0], c.now), serverTime: c.now });
}

const eventInClub = "EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ?)";

async function rsvp(c, club, id) {
  await c.requireMembership(club, "member");
  const authority = asMember(c, club);
  if (c.method === "DELETE") {
    const removed = await c.run(`DELETE FROM event_rsvps WHERE event_id = ? AND account_id = ? AND ${eventInClub} AND ${authority.sql}`, id, c.user, id, club, ...authority.args);
    await confirm(c, removed, authority);
    return response({ ok: true });
  }
  const { status } = await c.body();
  if (!rsvpStates.has(status)) throw new HTTPError(400, "Choose going, maybe or declined.");
  const result = await c.run(`INSERT INTO event_rsvps (event_id, account_id, status, updated_at) SELECT ?, ?, ?, ? WHERE ${authority.sql} AND ${eventInClub}
    ON CONFLICT(event_id, account_id) DO UPDATE SET status = excluded.status, updated_at = excluded.updated_at`, id, c.user, status, c.now, ...authority.args, id, club);
  if (!result.meta.changes) throw await c.first(`SELECT 1 WHERE ${eventInClub}`, id, club) ? changed() : unavailableSession();
  return response({ ok: true });
}

// Presence exists only while a member keeps sending this heartbeat during the live window; nothing infers it from reading progress.
async function presence(c, club, id) {
  await c.requireMembership(club, "member");
  const authority = asMember(c, club);
  if (c.method === "DELETE") {
    const removed = await c.run(`DELETE FROM event_presence WHERE event_id = ? AND account_id = ? AND ${eventInClub} AND ${authority.sql}`, id, c.user, id, club, ...authority.args);
    await confirm(c, removed, authority);
    return response({ ok: true });
  }
  const event = await c.first("SELECT starts_at AS startsAt, starts_at + duration_minutes * 60000 AS endsAt FROM club_events WHERE id = ? AND club_id = ?", id, club);
  if (!event) throw unavailableSession();
  if (c.now < event.startsAt - earlyJoin || c.now >= event.endsAt) throw new HTTPError(409, "This session is not live right now.", "session_not_live");
  const expiresAt = c.now + presenceLifetime;
  const results = await c.batch([
    c.sql(`INSERT INTO event_presence (event_id, account_id, expires_at) SELECT ?, ?, ? WHERE ${authority.sql}
      AND EXISTS (SELECT 1 FROM club_events WHERE id = ? AND club_id = ? AND starts_at - ? <= ? AND starts_at + duration_minutes * 60000 > ?)
      ON CONFLICT(event_id, account_id) DO UPDATE SET expires_at = excluded.expires_at`,
    id, c.user, expiresAt, ...authority.args, id, club, earlyJoin, c.now, c.now),
    c.sql("DELETE FROM event_presence WHERE expires_at <= ?", c.now),
  ]);
  if (!results[0].meta.changes) throw changed();
  return response({ expiresAt, serverTime: c.now });
}

const escapeICS = (value) => value.replace(/\\/gu, "\\\\").replace(/;/gu, "\\;").replace(/,/gu, "\\,").replace(/\r\n|\r|\n/gu, "\\n");
const stamp = (ms) => new Date(ms).toISOString().replace(/[-:]/gu, "").replace(/\.\d{3}/u, "");
const encoder = new TextEncoder();

// RFC 5545 folds content lines at 75 octets; a continuation line starts with one space that counts toward its length.
function fold(line) {
  const parts = [];
  let current = "";
  let size = 0;
  for (const character of line) {
    const width = encoder.encode(character).length;
    if (size + width > 75) {
      parts.push(current);
      current = " ";
      size = 1;
    }
    current += character;
    size += width;
  }
  parts.push(current);
  return parts.join("\r\n");
}

async function calendar(c, club, clause, args, single) {
  await c.requireMembership(club);
  const [clubRows, events] = await c.batch([
    c.sql("SELECT name FROM clubs WHERE id = ?", club),
    c.sql(`SELECT id, title, description, starts_at AS startsAt, duration_minutes AS durationMinutes, updated_at AS updatedAt
      FROM club_events WHERE club_id = ? AND ${clause} ORDER BY starts_at, id LIMIT 100`, club, ...args),
  ]);
  if (!clubRows.results[0]) throw new HTTPError(404, "This club is unavailable.");
  if (single && !events.results.length) throw unavailableSession();
  const lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//book club by Enve//Reading sessions//EN", "CALSCALE:GREGORIAN", "METHOD:PUBLISH",
    `X-WR-CALNAME:${escapeICS(clubRows.results[0].name)}`];
  for (const event of events.results) {
    lines.push("BEGIN:VEVENT", `UID:${event.id}@book-club.enve`, `DTSTAMP:${stamp(event.updatedAt)}`, `DTSTART:${stamp(event.startsAt)}`,
      `DTEND:${stamp(event.startsAt + event.durationMinutes * 60_000)}`, `SUMMARY:${escapeICS(event.title)}`,
      ...(event.description ? [`DESCRIPTION:${escapeICS(event.description)}`] : []), "END:VEVENT");
  }
  lines.push("END:VCALENDAR");
  return new Response(lines.map(fold).join("\r\n") + "\r\n", { status: 200, headers: {
    "Content-Type": "text/calendar; charset=utf-8", "Content-Disposition": `attachment; filename="${single ? "session" : "sessions"}.ics"`,
    "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
  } });
}

async function eventRoutes(c, club, id, action) {
  if (c.path.length === 3) {
    if (c.method === "POST") return createEvent(c, club);
    if (c.method !== "GET") return null;
    await c.requireMembership(club);
    const past = c.url.searchParams.get("past") === "true";
    return response(await eventSummaries(c, club, "starts_at + duration_minutes * 60000 > ?", [past ? c.now - 90 * 86_400_000 : c.now], 100));
  }
  if (c.path.length === 4) {
    if (id === "calendar.ics") return c.method === "GET" ? calendar(c, club, "starts_at + duration_minutes * 60000 > ?", [c.now], false) : null;
    if (c.method === "GET") return eventDetail(c, club, id);
    if (c.method === "PATCH") return updateEvent(c, club, id);
    if (c.method === "DELETE") return deleteEvent(c, club, id);
    return null;
  }
  if (c.path.length !== 5) return null;
  if (action === "calendar.ics" && c.method === "GET") return calendar(c, club, "id = ?", [id], true);
  if (action === "rsvp" && ["PUT", "DELETE"].includes(c.method)) return rsvp(c, club, id);
  if (action === "presence" && ["PUT", "DELETE"].includes(c.method)) return presence(c, club, id);
  if (action === "room" && c.method === "PUT") return setRoom(c, club, id);
  return null;
}

async function momentRoutes(c, club, read, id, sub) {
  if (c.path.length === 5) {
    if (c.method === "GET") return listMoments(c, club, read);
    if (c.method === "POST") return createMoment(c, club, read);
    return null;
  }
  if (c.path.length === 6) {
    if (c.method === "GET") return momentDetail(c, club, read, id);
    if (c.method === "PATCH") return editMoment(c, club, read, id);
    if (c.method === "DELETE") return removeMoment(c, club, read, id);
    return null;
  }
  if (c.path.length !== 7) return null;
  if (sub === "replies" && c.method === "GET") return momentReplies(c, club, read, id);
  if (sub === "reactions" && c.method === "PUT") return react(c, club, read, id);
  if (sub === "report" && c.method === "POST") return report(c, club, read, id);
  return null;
}

async function editionRoutes(c, club, read) {
  if (!["GET", "PUT", "DELETE"].includes(c.method)) return null;
  await c.requireMembership(club, "member");
  await c.requireRead(club, read);
  if (c.method === "GET") {
    const [labels, mapped] = await c.batch(editionStatements(c, read));
    return response(editionFrom(labels, mapped));
  }
  const authority = asMember(c, club);
  if (c.method === "DELETE") {
    const removed = await c.run(`DELETE FROM read_editions WHERE read_id = ? AND account_id = ? AND ${authority.sql}`, read, c.user, ...authority.args);
    await confirm(c, removed, authority);
    return response({ ok: true });
  }
  const input = await c.body();
  const label = text(input.label, 80);
  if (!Array.isArray(input.checkpoints) || input.checkpoints.length > 24) throw new HTTPError(400, "Map up to 24 checkpoints.");
  const entries = input.checkpoints.map((entry) => {
    if (!entry || typeof entry !== "object") throw new HTTPError(400, "Describe each checkpoint as an object.");
    const page = entry.page ?? null;
    const audioSeconds = entry.audioSeconds ?? null;
    if (page !== null && (!Number.isInteger(page) || page < 1 || page > 100_000)) throw new HTTPError(400, "Pages are whole numbers up to 100,000.");
    if (audioSeconds !== null && (!Number.isInteger(audioSeconds) || audioSeconds < 0 || audioSeconds > 1_000_000)) {
      throw new HTTPError(400, "Audio positions are whole seconds up to 1,000,000.");
    }
    return [text(entry.checkpointID, 36), text(entry.chapter, 80, false), page, audioSeconds];
  });
  if (new Set(entries.map(([id]) => id)).size !== entries.length) throw new HTTPError(400, "Map each checkpoint once.");
  const ids = entries.map(([id]) => id);
  const placeholders = ids.map(() => "?").join(",");
  if (ids.length && (await c.first(`SELECT count(*) AS n FROM checkpoints WHERE read_id = ? AND id IN (${placeholders})`, read, ...ids)).n !== ids.length) {
    throw new HTTPError(400, "Choose checkpoints from this read.");
  }
  // Every statement carries the same authority and the same checkpoint check, so a rejected save leaves the old mapping untouched.
  const allowed = `${authority.sql} AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ?)` +
    (ids.length ? ` AND (SELECT count(*) FROM checkpoints WHERE read_id = ? AND id IN (${placeholders})) = ?` : "");
  const allowedArgs = [...authority.args, read, club, ...(ids.length ? [read, ...ids, ids.length] : [])];
  const results = await c.batch([
    c.sql(`INSERT INTO read_editions (read_id, account_id, label, updated_at) SELECT ?, ?, ?, ? WHERE ${allowed}
      ON CONFLICT(read_id, account_id) DO UPDATE SET label = excluded.label, updated_at = excluded.updated_at`, read, c.user, label, c.now, ...allowedArgs),
    c.sql(`DELETE FROM edition_checkpoints WHERE read_id = ? AND account_id = ? AND ${allowed}`, read, c.user, ...allowedArgs),
    ...entries.map(([checkpointID, chapter, page, audioSeconds]) => c.sql(`INSERT INTO edition_checkpoints (read_id, account_id, checkpoint_id, chapter, page, audio_seconds)
      SELECT ?, ?, ?, ?, ?, ? WHERE ${allowed}`, read, c.user, checkpointID, chapter, page, audioSeconds, ...allowedArgs)),
    ...editionStatements(c, read),
  ]);
  if (!results[0].meta.changes) throw changed();
  return response(editionFrom(results.at(-2), results.at(-1)));
}

export async function communityRoutes(c) {
  const [root, club, section, id, action, target, operation] = c.path;
  if (root !== "clubs" || !club || !section) return null;
  if (section === "community" && c.path.length === 3) {
    if (c.method === "GET") return clubHome(c, club, (await c.requireMembership(club)).manager);
    if (c.method === "PATCH") {
      await c.requireMembership(club, true);
      return updateHome(c, club);
    }
    return null;
  }
  if (section === "moment-reports" && c.path.length <= 4) return momentReports(c, club, id);
  if (section === "events") return eventRoutes(c, club, id, action);
  if (section !== "reads" || !id || !action) return null;
  if (action === "moments") return momentRoutes(c, club, id, target, operation);
  if (action === "edition" && c.path.length === 5) return editionRoutes(c, club, id);
  if (action !== "scrapbook") return null;
  if (c.path.length === 5 && c.method === "GET") return showScrapbook(c, club, id);
  if (c.path.length === 6 && target === "featured" && c.method === "POST") return feature(c, club, id);
  if (c.path.length === 7 && target === "featured" && c.method === "DELETE") return unfeature(c, club, id, operation);
  return null;
}
