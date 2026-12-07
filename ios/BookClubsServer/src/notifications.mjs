import { HTTPError, response } from "./http.mjs";
import { activeMember, enabledAdmin } from "./permissions.mjs";
import { cursor, live, personFields, personFrom, visible, visibleArgs } from "./social.mjs";
import { accountReminders } from "./reminders.mjs";

const day = 86_400_000;
const categories = ["replies", "mentions", "follows", "clubs"];
const reminderSwitches = { sessionReminders: "session_reminders", checkpointReminders: "checkpoint_reminders" };
const reminderLeads = { reminderLeadMinutes: ["reminder_lead_minutes", 15, 1440], checkpointLeadHours: ["checkpoint_lead_hours", 1, 168] };
export const randomID = "lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-' || hex(randomblob(2)) || '-' || hex(randomblob(2)) || '-' || hex(randomblob(6)))";
const titles = {
  reply: "Someone replied to your post",
  mention: "You were mentioned",
  follow: "You have a new follower",
  follow_request: "Someone asked to follow you",
  follow_accepted: "Your follow request was accepted",
  club_poll: "A new poll is open in your club",
  club_read: "Your club started a new read",
  club_event: "A reading session was scheduled",
  club_event_changed: "A reading session changed",
  club_moment: "A new reading moment was shared",
  club_meeting_poll: "Your club is choosing a meeting time",
  reminder_session: "A reading session starts soon",
  reminder_checkpoint: "A checkpoint is due soon",
};

function category(kind) {
  if (kind === "reply") return "replies";
  if (kind === "mention") return "mentions";
  if (kind.startsWith("follow")) return "follows";
  return "clubs";
}

const title = (kind) => titles[kind] ?? "New activity in your club";

// Recipient-side guard shared by every insert: enabled, opted in for the category, no block either way, club not muted.
function allowed(kind, recipient, actor, club) {
  return `EXISTS (SELECT 1 FROM accounts WHERE id = ${recipient} AND disabled_at IS NULL)
    AND COALESCE((SELECT ${category(kind)} FROM notification_settings WHERE account_id = ${recipient}), 1) = 1
    AND NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ${recipient} AND blocked_id = ${actor}) OR (account_id = ${actor} AND blocked_id = ${recipient}))
    AND (${club} IS NULL OR NOT EXISTS (SELECT 1 FROM club_mutes WHERE account_id = ${recipient} AND club_id = ${club}))`;
}

// Actor-side guard: the caller's session is still live and the optional `guard` (e.g. "the row this notifies about exists") holds,
// so a notification is never left behind by a mutation that did not land.
function actorAllowed(c, guard) {
  const session = live(c);
  return { sql: `${session.sql}${guard ? ` AND ${guard.sql}` : ""}`, args: [...session.args, ...(guard?.args ?? [])] };
}

// Statements for a bounded, explicit recipient list. The actor never notifies themself; postVisible also requires each
// recipient to currently see the post so a mention in a private or club post reaches nobody outside its audience.
export function notify(c, { kind, recipientIDs, actorID = c.user, clubID = null, postID = null, subjectKey, postVisible = false, guard = null }) {
  const recipients = [...new Set(recipientIDs)].filter((id) => id && id !== actorID).slice(0, 50);
  const actor = actorAllowed(c, guard);
  return recipients.map((recipient) => c.sql(`INSERT OR IGNORE INTO notifications (id, recipient_id, actor_id, kind, club_id, post_id, subject_key, created_at)
    SELECT ?, ?, ?, ?, ?, ?, ?, ? WHERE ${actor.sql} AND ${allowed(kind, "?", "?", "?")}
    ${postVisible ? `AND EXISTS (SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ? AND ${visible("p", "r")})` : ""}`,
  crypto.randomUUID(), recipient, actorID, kind, clubID, postID, subjectKey, c.now, ...actor.args,
  recipient, recipient, recipient, actorID, actorID, recipient, clubID, recipient, clubID,
  ...(postVisible ? [postID, ...visibleArgs(recipient)] : [])));
}

// One transactional statement fanning out to every active member of the club except the actor.
export function notifyClub(c, { kind, clubID, actorID = c.user, postID = null, targetID = null, subjectKey, guard = null }) {
  const recipient = "memberships.account_id";
  const actor = actorAllowed(c, guard);
  return c.sql(`INSERT OR IGNORE INTO notifications (id, recipient_id, actor_id, kind, club_id, post_id, subject_key, created_at, target_id)
    SELECT ${randomID}, ${recipient}, ?, ?, ?, ?, ?, ?, ? FROM memberships
    WHERE memberships.club_id = ? AND memberships.state = 'active' AND ${recipient} <> ? AND ${actor.sql}
      AND ${allowed(kind, recipient, "?", "?")}`,
  actorID, kind, clubID, postID, subjectKey, c.now, targetID, clubID, actorID, ...actor.args, actorID, actorID, clubID, clubID);
}

const inboxFields = () => `n.id, n.kind, n.post_id AS postID, p.root_id AS rootID, n.created_at AS createdAt, n.read_at AS readAt,
  COALESCE(n.club_id, r.club_id) AS clubID, clubs.name AS clubName, n.target_id AS targetID, targetCheckpoints.read_id AS targetReadID,
  ${personFields("actors", "actorProfiles", "actor")}`;
const inboxJoins = `FROM notifications n
  LEFT JOIN accounts actors ON actors.id = n.actor_id LEFT JOIN profiles actorProfiles ON actorProfiles.account_id = n.actor_id
  LEFT JOIN social_posts p ON p.id = n.post_id LEFT JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id)
  LEFT JOIN clubs ON clubs.id = COALESCE(n.club_id, r.club_id)
  LEFT JOIN checkpoints targetCheckpoints ON n.kind = 'reminder_checkpoint' AND targetCheckpoints.id = n.target_id`;
// A notification is shown only while its recipient could still see the thing it points at.
const inboxVisible = () => `n.recipient_id = ?
  AND (n.actor_id IS NULL OR (actors.disabled_at IS NULL
    AND NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_id = n.actor_id) OR (blocked_id = ? AND account_id = n.actor_id))))
  AND (n.post_id IS NULL OR (p.id IS NOT NULL AND ${visible("p", "r")}))
  AND (n.club_id IS NULL OR EXISTS (SELECT 1 FROM memberships WHERE club_id = n.club_id AND account_id = ? AND state = 'active') OR ${enabledAdmin})
  AND (n.kind <> 'follow_request' OR EXISTS (SELECT 1 FROM follows WHERE follower_id = n.actor_id AND followee_id = n.recipient_id AND state = 'pending'))
  AND (n.kind <> 'follow' OR EXISTS (SELECT 1 FROM follows WHERE follower_id = n.actor_id AND followee_id = n.recipient_id AND state = 'accepted'))
  AND (n.kind <> 'follow_accepted' OR EXISTS (SELECT 1 FROM follows WHERE follower_id = n.recipient_id AND followee_id = n.actor_id AND state = 'accepted'))
  AND (n.kind <> 'club_meeting_poll' OR EXISTS (SELECT 1 FROM meeting_polls WHERE id = n.target_id AND club_id = n.club_id))
  AND (n.kind <> 'reminder_session' OR EXISTS (SELECT 1 FROM club_events WHERE id = n.target_id AND club_id = n.club_id
    AND n.subject_key = 'reminder:event:' || id || ':' || starts_at))
  AND (n.kind <> 'reminder_checkpoint' OR EXISTS (SELECT 1 FROM reads WHERE id = targetCheckpoints.read_id AND club_id = n.club_id AND closed_at IS NULL
    AND n.subject_key = 'reminder:checkpoint:' || targetCheckpoints.id || ':' || targetCheckpoints.due_at
    AND NOT EXISTS (SELECT 1 FROM completions WHERE checkpoint_id = targetCheckpoints.id AND account_id = n.recipient_id)))`;
const inboxArgs = (viewer) => [viewer, viewer, viewer, ...visibleArgs(viewer), viewer, viewer];

function target({ kind, targetID: id, targetReadID: readID }) {
  if (id == null) return null;
  if (kind === "club_meeting_poll") return { kind: "meeting_poll", id };
  if (kind === "reminder_checkpoint") return { kind: "checkpoint", id, readID };
  return { kind: "event", id };
}

function presented(row) {
  const { actorID, actorName, actorUsername, actorIcon, actorPalette, targetID, targetReadID, ...rest } = row;
  return { ...rest, title: title(row.kind), actor: actorID ? personFrom(row, "actor") : null, target: target(row) };
}

const unread = (c) => c.sql(`SELECT count(*) AS count ${inboxJoins} WHERE ${inboxVisible()} AND n.read_at IS NULL`, ...inboxArgs(c.user));

async function inbox(c) {
  const [at, id] = cursor(c, "before");
  await accountReminders(c);
  const onlyUnread = c.url.searchParams.get("unread") === "true";
  const [page, count] = await c.batch([
    c.sql(`SELECT ${inboxFields()} ${inboxJoins} WHERE ${inboxVisible()} AND (? = 0 OR n.read_at IS NULL) AND (n.created_at, n.id) < (?, ?)
      ORDER BY n.created_at DESC, n.id DESC LIMIT 51`, ...inboxArgs(c.user), Number(onlyUnread), at, id),
    unread(c),
  ]);
  const rows = page.results;
  const more = rows.length > 50;
  if (more) rows.pop();
  return response({ notifications: rows.map(presented), before: more ? `${rows.at(-1).createdAt}.${rows.at(-1).id}` : null, unreadCount: count.results[0].count });
}

// Counts cover every eligible notification in the window; only the three newest per kind are returned in full.
async function digest(c) {
  const days = c.url.searchParams.get("days") == null ? 7 : Number(c.url.searchParams.get("days"));
  if (!Number.isInteger(days) || days < 1 || days > 30) throw new HTTPError(400, "Choose a digest window of 1 to 30 days.");
  const since = c.now - days * day;
  await accountReminders(c);
  const [totals, latest, count] = await c.batch([
    c.sql(`SELECT n.kind, count(*) AS count, sum(n.read_at IS NULL) AS unreadCount ${inboxJoins} WHERE ${inboxVisible()} AND n.created_at >= ?
      GROUP BY n.kind ORDER BY max(n.created_at) DESC, n.kind`, ...inboxArgs(c.user), since),
    c.sql(`WITH eligible AS (SELECT ${inboxFields()}, row_number() OVER (PARTITION BY n.kind ORDER BY n.created_at DESC, n.id DESC) AS rank
      ${inboxJoins} WHERE ${inboxVisible()} AND n.created_at >= ?)
      SELECT * FROM eligible WHERE rank <= 3 ORDER BY createdAt DESC, id DESC`, ...inboxArgs(c.user), since),
    unread(c),
  ]);
  const groups = totals.results.map(({ kind, count: total, unreadCount }) => ({ kind, title: title(kind), count: total, unreadCount,
    latest: latest.results.filter((row) => row.kind === kind).map(({ rank, ...row }) => presented(row)) }));
  return response({ since, unreadCount: count.results[0].count, groups });
}

async function settings(c) {
  const [row, mutes] = await c.batch([
    c.sql("SELECT replies, mentions, follows, clubs FROM notification_settings WHERE account_id = ?", c.user),
    c.sql(`SELECT clubs.id, clubs.name FROM club_mutes JOIN clubs ON clubs.id = club_mutes.club_id
      WHERE club_mutes.account_id = ? AND EXISTS (SELECT 1 FROM memberships WHERE club_id = clubs.id AND account_id = ? AND state = 'active')
      ORDER BY clubs.name, clubs.id`, c.user, c.user),
  ]);
  const current = row.results[0] ?? { replies: 1, mentions: 1, follows: 1, clubs: 1 };
  return { ...Object.fromEntries(categories.map((key) => [key, Boolean(current[key])])), mutedClubs: mutes.results };
}

async function reminderSettings(c) {
  const row = await c.first(`SELECT session_reminders AS sessionReminders, checkpoint_reminders AS checkpointReminders,
    reminder_lead_minutes AS reminderLeadMinutes, checkpoint_lead_hours AS checkpointLeadHours FROM notification_settings WHERE account_id = ?`, c.user);
  const current = row ?? { sessionReminders: 0, checkpointReminders: 0, reminderLeadMinutes: 60, checkpointLeadHours: 24 };
  return { sessionReminders: Boolean(current.sessionReminders), checkpointReminders: Boolean(current.checkpointReminders),
    reminderLeadMinutes: current.reminderLeadMinutes, checkpointLeadHours: current.checkpointLeadHours };
}

// Category switches and reminder preferences share one row; each update writes only its own columns.
async function saveSettings(c, values) {
  const columns = Object.keys(values);
  const session = live(c);
  const result = await c.run(`INSERT INTO notification_settings (account_id, ${columns.join(", ")}) SELECT ?, ${columns.map(() => "?").join(", ")} WHERE ${session.sql}
    ON CONFLICT(account_id) DO UPDATE SET ${columns.map((column) => `${column} = excluded.${column}`).join(", ")}`,
  c.user, ...Object.values(values), ...session.args);
  if (!result.meta.changes) throw new HTTPError(409, "Your sign-in changed while this request was running. Sign in again.", "credentials_changed");
}

async function updateSettings(c) {
  const input = await c.body();
  const current = await settings(c);
  if (!categories.some((key) => input[key] !== undefined)) throw new HTTPError(400, "Choose a notification setting to change.");
  for (const key of categories) {
    if (input[key] !== undefined && typeof input[key] !== "boolean") throw new HTTPError(400, "Notification settings are on or off.");
    if (input[key] !== undefined) current[key] = input[key];
  }
  await saveSettings(c, Object.fromEntries(categories.map((key) => [key, Number(current[key])])));
  return response(await settings(c));
}

async function updateReminders(c) {
  const input = await c.body();
  const current = await reminderSettings(c);
  if (![...Object.keys(reminderSwitches), ...Object.keys(reminderLeads)].some((key) => input[key] !== undefined)) throw new HTTPError(400, "Choose a reminder setting to change.");
  for (const key of Object.keys(reminderSwitches)) {
    if (input[key] !== undefined && typeof input[key] !== "boolean") throw new HTTPError(400, "Reminders are on or off.");
    if (input[key] !== undefined) current[key] = input[key];
  }
  for (const [key, [, min, max]] of Object.entries(reminderLeads)) {
    if (input[key] === undefined) continue;
    if (!Number.isInteger(input[key]) || input[key] < min || input[key] > max) throw new HTTPError(400, `Choose a reminder lead time from ${min} to ${max}.`);
    current[key] = input[key];
  }
  await saveSettings(c, { ...Object.fromEntries(Object.entries(reminderSwitches).map(([key, column]) => [column, Number(current[key])])),
    ...Object.fromEntries(Object.entries(reminderLeads).map(([key, [column]]) => [column, current[key]])) });
  return response(await reminderSettings(c));
}

export async function notificationRoutes(c) {
  const [root, section, id, action] = c.path;
  if (root === "me" && section === "notifications") {
    if (id === "settings" && c.path.length === 3 && c.method === "GET") return response(await settings(c));
    if (id === "settings" && c.path.length === 3 && c.method === "PATCH") return updateSettings(c);
    if (id === "reminders" && c.path.length === 3 && c.method === "GET") return response(await reminderSettings(c));
    if (id === "reminders" && c.path.length === 3 && c.method === "PATCH") return updateReminders(c);
    if (id === "mutes" && action && c.path.length === 4 && ["PUT", "DELETE"].includes(c.method)) {
      const session = live(c);
      if (c.method === "DELETE") {
        await c.run(`DELETE FROM club_mutes WHERE account_id = ? AND club_id = ? AND ${session.sql}`, c.user, action, ...session.args);
        return response({ ok: true });
      }
      const result = await c.run(`INSERT OR IGNORE INTO club_mutes (account_id, club_id) SELECT ?, ? WHERE ${activeMember} AND ${session.sql}`,
        c.user, action, action, c.user, ...session.args);
      if (!result.meta.changes && !await c.first("SELECT 1 FROM club_mutes WHERE account_id = ? AND club_id = ?", c.user, action)) {
        throw new HTTPError(404, "This club is unavailable.");
      }
      return response({ ok: true });
    }
    return null;
  }
  if (root !== "notifications") return null;
  if (!section && c.method === "GET") return inbox(c);
  if (section === "unread" && c.path.length === 2 && c.method === "GET") {
    await accountReminders(c);
    return response({ unreadCount: (await unread(c).first()).count });
  }
  if (section === "digest" && c.path.length === 2 && c.method === "GET") return digest(c);
  const session = live(c);
  if (section === "read-all" && c.path.length === 2 && c.method === "POST") {
    const result = await c.run(`UPDATE notifications SET read_at = ? WHERE recipient_id = ? AND read_at IS NULL AND ${session.sql}`, c.now, c.user, ...session.args);
    return response({ ok: true, marked: result.meta.changes });
  }
  if (section && id === "read" && c.path.length === 3 && c.method === "PUT") {
    const result = await c.run(`UPDATE notifications SET read_at = COALESCE(read_at, ?) WHERE id = ? AND recipient_id = ? AND ${session.sql}`, c.now, section, c.user, ...session.args);
    if (!result.meta.changes) throw new HTTPError(404, "This notification is unavailable.");
    return response({ ok: true });
  }
  return null;
}
