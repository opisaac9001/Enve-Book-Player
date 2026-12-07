ALTER TABLE signup_invitations ADD COLUMN club_id TEXT REFERENCES clubs(id) ON DELETE CASCADE;

ALTER TABLE notifications ADD COLUMN target_id TEXT;
ALTER TABLE notification_settings ADD COLUMN session_reminders INTEGER NOT NULL DEFAULT 0 CHECK (session_reminders IN (0, 1));
ALTER TABLE notification_settings ADD COLUMN checkpoint_reminders INTEGER NOT NULL DEFAULT 0 CHECK (checkpoint_reminders IN (0, 1));
ALTER TABLE notification_settings ADD COLUMN reminder_lead_minutes INTEGER NOT NULL DEFAULT 60 CHECK (reminder_lead_minutes BETWEEN 15 AND 1440);
ALTER TABLE notification_settings ADD COLUMN checkpoint_lead_hours INTEGER NOT NULL DEFAULT 24 CHECK (checkpoint_lead_hours BETWEEN 1 AND 168);

CREATE TABLE meeting_polls (
  id TEXT PRIMARY KEY,
  club_id TEXT NOT NULL REFERENCES clubs(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  description TEXT,
  time_zone TEXT NOT NULL,
  duration_minutes INTEGER NOT NULL CHECK (duration_minutes BETWEEN 15 AND 600),
  created_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  closes_at INTEGER,
  closed_at INTEGER,
  chosen_option_id TEXT,
  event_id TEXT REFERENCES club_events(id) ON DELETE SET NULL
);
CREATE INDEX meeting_polls_club ON meeting_polls(club_id, created_at DESC, id DESC);

CREATE TABLE meeting_poll_options (
  id TEXT PRIMARY KEY,
  poll_id TEXT NOT NULL REFERENCES meeting_polls(id) ON DELETE CASCADE,
  starts_at INTEGER NOT NULL,
  UNIQUE (poll_id, starts_at)
);

CREATE TABLE meeting_poll_votes (
  option_id TEXT NOT NULL REFERENCES meeting_poll_options(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  availability TEXT NOT NULL CHECK (availability IN ('yes', 'maybe', 'no')),
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (option_id, account_id)
);
CREATE INDEX meeting_poll_votes_account ON meeting_poll_votes(account_id);

CREATE TABLE plan_templates (
  id TEXT PRIMARY KEY,
  owner_id TEXT REFERENCES accounts(id) ON DELETE CASCADE,
  club_id TEXT REFERENCES clubs(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  description TEXT,
  interval_days INTEGER NOT NULL CHECK (interval_days BETWEEN 1 AND 90),
  checkpoints TEXT NOT NULL,
  created_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK ((owner_id IS NULL) <> (club_id IS NULL))
);
CREATE INDEX plan_templates_owner ON plan_templates(owner_id, updated_at DESC);
CREATE INDEX plan_templates_club ON plan_templates(club_id, updated_at DESC);

CREATE TABLE journal_entries (
  id TEXT PRIMARY KEY,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  entry_date TEXT NOT NULL,
  title TEXT,
  body TEXT,
  quote TEXT,
  quote_location TEXT,
  is_favorite INTEGER NOT NULL DEFAULT 0 CHECK (is_favorite IN (0, 1)),
  book_id TEXT REFERENCES books(id) ON DELETE SET NULL,
  read_id TEXT REFERENCES reads(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  CHECK (body IS NOT NULL OR quote IS NOT NULL)
);
CREATE INDEX journal_owner_page ON journal_entries(account_id, entry_date DESC, created_at DESC, id DESC);

CREATE TABLE reading_goals (
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  year INTEGER NOT NULL CHECK (year BETWEEN 1970 AND 9999),
  target_books INTEGER NOT NULL CHECK (target_books BETWEEN 1 AND 1000),
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, year)
);
