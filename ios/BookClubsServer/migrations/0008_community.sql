CREATE TABLE club_pages (
  club_id TEXT PRIMARY KEY REFERENCES clubs(id) ON DELETE CASCADE,
  description TEXT,
  welcome TEXT,
  rules TEXT,
  banner_palette TEXT NOT NULL DEFAULT 'ember',
  banner_icon TEXT NOT NULL DEFAULT 'book',
  updated_at INTEGER NOT NULL,
  updated_by TEXT REFERENCES accounts(id) ON DELETE SET NULL
);

CREATE TABLE moments (
  id TEXT PRIMARY KEY,
  read_id TEXT NOT NULL REFERENCES reads(id) ON DELETE CASCADE,
  author_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  parent_id TEXT REFERENCES moments(id) ON DELETE CASCADE,
  kind TEXT NOT NULL CHECK (kind IN ('thought', 'quote', 'reaction', 'prediction', 'reply')),
  body TEXT NOT NULL,
  quote TEXT,
  checkpoint_id TEXT REFERENCES checkpoints(id) ON DELETE CASCADE,
  gate TEXT NOT NULL CHECK (gate IN ('none', 'spoiler', 'prediction')),
  created_at INTEGER NOT NULL,
  edited_at INTEGER
);
CREATE INDEX moments_read_page ON moments(read_id, parent_id, created_at DESC, id DESC);
CREATE INDEX moments_parent ON moments(parent_id, created_at, id);

CREATE TABLE moment_reactions (
  moment_id TEXT NOT NULL REFERENCES moments(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  emoji TEXT NOT NULL,
  PRIMARY KEY (moment_id, account_id, emoji)
);

CREATE TABLE moment_reports (
  id TEXT PRIMARY KEY,
  club_id TEXT REFERENCES clubs(id) ON DELETE SET NULL,
  reporter_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  moment_id TEXT REFERENCES moments(id) ON DELETE SET NULL,
  reason TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  resolved_at INTEGER,
  resolved_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  resolution TEXT CHECK (resolution IN ('removed', 'kept'))
);
CREATE INDEX moment_reports_open ON moment_reports(club_id, resolved_at, created_at);

CREATE TABLE featured_moments (
  read_id TEXT NOT NULL REFERENCES reads(id) ON DELETE CASCADE,
  moment_id TEXT NOT NULL REFERENCES moments(id) ON DELETE CASCADE,
  featured_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (read_id, moment_id)
);

CREATE TABLE club_events (
  id TEXT PRIMARY KEY,
  club_id TEXT NOT NULL REFERENCES clubs(id) ON DELETE CASCADE,
  title TEXT NOT NULL,
  description TEXT,
  starts_at INTEGER NOT NULL,
  duration_minutes INTEGER NOT NULL CHECK (duration_minutes BETWEEN 15 AND 600),
  created_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX club_events_schedule ON club_events(club_id, starts_at);

CREATE TABLE event_rsvps (
  event_id TEXT NOT NULL REFERENCES club_events(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN ('going', 'maybe', 'declined')),
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (event_id, account_id)
);

CREATE TABLE event_presence (
  event_id TEXT NOT NULL REFERENCES club_events(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  expires_at INTEGER NOT NULL,
  PRIMARY KEY (event_id, account_id)
);

CREATE TABLE read_editions (
  read_id TEXT NOT NULL REFERENCES reads(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  label TEXT NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (read_id, account_id)
);

CREATE TABLE edition_checkpoints (
  read_id TEXT NOT NULL,
  account_id TEXT NOT NULL,
  checkpoint_id TEXT NOT NULL REFERENCES checkpoints(id) ON DELETE CASCADE,
  chapter TEXT,
  page INTEGER,
  audio_seconds INTEGER,
  PRIMARY KEY (read_id, account_id, checkpoint_id),
  FOREIGN KEY (read_id, account_id) REFERENCES read_editions(read_id, account_id) ON DELETE CASCADE
);
