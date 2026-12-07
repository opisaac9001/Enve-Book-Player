ALTER TABLE accounts ADD COLUMN username TEXT;
ALTER TABLE accounts ADD COLUMN password_hash TEXT;
ALTER TABLE accounts ADD COLUMN role TEXT NOT NULL DEFAULT 'member' CHECK (role IN ('member', 'host', 'admin'));
ALTER TABLE accounts ADD COLUMN can_host INTEGER NOT NULL DEFAULT 0 CHECK (can_host IN (0, 1));
ALTER TABLE accounts ADD COLUMN disabled_at INTEGER;
ALTER TABLE accounts ADD COLUMN created_at INTEGER;
CREATE UNIQUE INDEX accounts_username ON accounts(username);
UPDATE accounts SET role = 'host', can_host = 1 WHERE id IN (SELECT owner_id FROM clubs);

ALTER TABLE sessions ADD COLUMN kind TEXT NOT NULL DEFAULT 'bearer' CHECK (kind IN ('bearer', 'browser'));
ALTER TABLE sessions ADD COLUMN created_at INTEGER;
ALTER TABLE sessions ADD COLUMN recovered INTEGER NOT NULL DEFAULT 0 CHECK (recovered IN (0, 1));

ALTER TABLE posts ADD COLUMN edited_at INTEGER;
ALTER TABLE reports ADD COLUMN resolved_by TEXT REFERENCES accounts(id) ON DELETE SET NULL;
ALTER TABLE reports ADD COLUMN resolution TEXT CHECK (resolution IN ('removed', 'kept'));

CREATE TABLE instance_settings (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);
CREATE TABLE catalog_grants (
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  catalog_id TEXT NOT NULL,
  granted_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, catalog_id)
);
CREATE TABLE signup_invitations (
  id TEXT PRIMARY KEY,
  code_hash TEXT NOT NULL UNIQUE,
  created_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  max_uses INTEGER NOT NULL CHECK (max_uses BETWEEN 1 AND 100),
  used INTEGER NOT NULL DEFAULT 0
);
