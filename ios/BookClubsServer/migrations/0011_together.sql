ALTER TABLE moments ADD COLUMN passage_copy_id TEXT;
ALTER TABLE moments ADD COLUMN passage_file_index INTEGER CHECK (passage_file_index BETWEEN 0 AND 249);
ALTER TABLE moments ADD COLUMN passage_locator TEXT CHECK (length(passage_locator) <= 2048);
CREATE INDEX moments_passages ON moments(read_id, passage_copy_id, passage_file_index, created_at DESC, id DESC) WHERE passage_copy_id IS NOT NULL;

ALTER TABLE nominations ADD COLUMN reason TEXT CHECK (length(reason) <= 500);
ALTER TABLE nominations ADD COLUMN edited_at INTEGER;

CREATE TABLE event_rooms (
  event_id TEXT PRIMARY KEY REFERENCES club_events(id) ON DELETE CASCADE,
  phase TEXT NOT NULL CHECK (phase IN ('open', 'reading', 'discussion')),
  phase_started_at INTEGER NOT NULL,
  phase_ends_at INTEGER,
  version INTEGER NOT NULL CHECK (version >= 1),
  updated_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  updated_at INTEGER NOT NULL,
  CHECK (phase_ends_at IS NULL OR phase_ends_at > phase_started_at),
  CHECK (phase <> 'open' OR phase_ends_at IS NULL)
);

CREATE TABLE read_queue (
  id TEXT PRIMARY KEY,
  club_id TEXT NOT NULL REFERENCES clubs(id) ON DELETE CASCADE,
  nomination_id TEXT NOT NULL,
  poll_id TEXT REFERENCES polls(id) ON DELETE SET NULL,
  position INTEGER NOT NULL,
  intended_start_at INTEGER,
  added_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  started_at INTEGER,
  started_read_id TEXT REFERENCES reads(id) ON DELETE SET NULL,
  UNIQUE (club_id, nomination_id),
  FOREIGN KEY (club_id, nomination_id) REFERENCES nominations(club_id, id) ON DELETE CASCADE
);
CREATE INDEX read_queue_order ON read_queue(club_id, started_at, position);
CREATE INDEX read_queue_poll ON read_queue(poll_id);
