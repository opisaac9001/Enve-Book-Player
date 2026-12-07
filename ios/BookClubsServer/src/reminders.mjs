import { randomID } from "./notifications.mjs";

const minute = 60_000;
const hour = 3_600_000;
const longestSession = 600 * minute;
const longestSessionLead = 1440 * minute;
const longestCheckpointLead = 168 * hour;

const eligible = `JOIN accounts ON accounts.id = memberships.account_id AND accounts.disabled_at IS NULL
  WHERE memberships.state = 'active' AND NOT EXISTS (SELECT 1 FROM club_mutes WHERE club_mutes.account_id = memberships.account_id AND club_mutes.club_id = memberships.club_id)`;

// Reminders are derived rows: the unique (recipient, kind, subject) key makes every evaluation idempotent, and the subject
// carries the scheduled time so a rescheduled session or checkpoint earns one fresh reminder.
function statements(DB, now, account, guard) {
  const scope = account ? " AND memberships.account_id = ?" : "";
  const scopeArgs = account ? [account] : [];
  const sessions = DB.prepare(`INSERT OR IGNORE INTO notifications (id, recipient_id, actor_id, kind, club_id, post_id, subject_key, created_at, target_id)
    SELECT ${randomID}, memberships.account_id, NULL, 'reminder_session', club_events.club_id, NULL,
      'reminder:event:' || club_events.id || ':' || club_events.starts_at, ?, club_events.id
    FROM club_events JOIN memberships ON memberships.club_id = club_events.club_id
    JOIN notification_settings ON notification_settings.account_id = memberships.account_id AND notification_settings.session_reminders = 1
    ${eligible}${scope}
      AND club_events.starts_at > ? AND club_events.starts_at <= ?
      AND club_events.starts_at - notification_settings.reminder_lead_minutes * ${minute} <= ?
      AND club_events.starts_at + club_events.duration_minutes * ${minute} > ?
      AND NOT EXISTS (SELECT 1 FROM event_rsvps WHERE event_id = club_events.id AND event_rsvps.account_id = memberships.account_id AND status = 'declined')
      ${guard.sql}`).bind(now, ...scopeArgs, now - longestSession, now + longestSessionLead, now, now, ...guard.args);
  const checkpoints = DB.prepare(`INSERT OR IGNORE INTO notifications (id, recipient_id, actor_id, kind, club_id, post_id, subject_key, created_at, target_id)
    SELECT ${randomID}, memberships.account_id, NULL, 'reminder_checkpoint', reads.club_id, NULL,
      'reminder:checkpoint:' || checkpoints.id || ':' || checkpoints.due_at, ?, checkpoints.id
    FROM checkpoints JOIN reads ON reads.id = checkpoints.read_id AND reads.closed_at IS NULL
    JOIN memberships ON memberships.club_id = reads.club_id
    JOIN notification_settings ON notification_settings.account_id = memberships.account_id AND notification_settings.checkpoint_reminders = 1
    ${eligible}${scope}
      AND checkpoints.due_at > ? AND checkpoints.due_at <= ?
      AND checkpoints.due_at - notification_settings.checkpoint_lead_hours * ${hour} <= ?
      AND NOT EXISTS (SELECT 1 FROM completions WHERE checkpoint_id = checkpoints.id AND completions.account_id = memberships.account_id)
      ${guard.sql}`).bind(now, ...scopeArgs, now, now + longestCheckpointLead, now, ...guard.args);
  return [sessions, checkpoints];
}

export function accountReminders(c) {
  const guard = { sql: "AND EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?)", args: [c.tokenHash, c.now] };
  return c.batch(statements(c.env.DB, c.now, c.user, guard));
}

export const scheduledReminders = (DB, now) => statements(DB, now, null, { sql: "", args: [] });
