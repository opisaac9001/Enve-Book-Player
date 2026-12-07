CREATE TABLE reader_positions (
  read_id TEXT NOT NULL REFERENCES reads(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  copy_id TEXT NOT NULL,
  file_index INTEGER NOT NULL CHECK (file_index BETWEEN 0 AND 249),
  kind TEXT NOT NULL CHECK (kind IN ('epub', 'pdf', 'audio')),
  fraction REAL CHECK (fraction BETWEEN 0 AND 1),
  page INTEGER CHECK (page BETWEEN 1 AND 100000),
  locator TEXT CHECK (length(locator) <= 2048),
  audio_seconds REAL CHECK (audio_seconds BETWEEN 0 AND 4000000),
  observed_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (read_id, account_id),
  CHECK ((kind = 'epub') = (locator IS NOT NULL)),
  CHECK ((kind = 'pdf') = (page IS NOT NULL)),
  CHECK ((kind = 'audio') = (audio_seconds IS NOT NULL)),
  CHECK (fraction IS NOT NULL OR kind = 'audio')
);
CREATE INDEX reader_positions_account ON reader_positions(account_id);

CREATE TRIGGER reader_positions_after_copy_replaced
AFTER UPDATE OF id ON hosted_copies
WHEN OLD.id <> NEW.id
BEGIN
  DELETE FROM reader_positions WHERE read_id = OLD.read_id;
END;

CREATE TRIGGER reader_positions_after_copy_removed
AFTER DELETE ON hosted_copies
BEGIN
  DELETE FROM reader_positions WHERE read_id = OLD.read_id;
END;

CREATE TRIGGER reader_positions_after_membership_ended
AFTER UPDATE OF state ON memberships
WHEN NEW.state <> 'active'
BEGIN
  DELETE FROM reader_positions WHERE account_id = NEW.account_id
    AND read_id IN (SELECT id FROM reads WHERE club_id = NEW.club_id);
END;
