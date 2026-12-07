CREATE TABLE profiles (
  account_id TEXT PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
  bio TEXT,
  avatar_icon TEXT NOT NULL DEFAULT 'initials',
  avatar_palette TEXT NOT NULL DEFAULT 'ember',
  genres TEXT NOT NULL DEFAULT '[]',
  discoverable INTEGER NOT NULL DEFAULT 0 CHECK (discoverable IN (0, 1)),
  approve_follows INTEGER NOT NULL DEFAULT 1 CHECK (approve_follows IN (0, 1)),
  updated_at INTEGER NOT NULL
);

CREATE TABLE follows (
  follower_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  followee_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  state TEXT NOT NULL CHECK (state IN ('pending', 'accepted')),
  created_at INTEGER NOT NULL,
  accepted_at INTEGER,
  PRIMARY KEY (follower_id, followee_id),
  CHECK (follower_id <> followee_id)
);
CREATE INDEX follows_followee ON follows(followee_id, state, created_at DESC);

CREATE TABLE books (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL,
  author TEXT,
  isbn TEXT,
  title_key TEXT NOT NULL,
  author_key TEXT,
  page_id TEXT REFERENCES books(id) ON DELETE SET NULL,
  created_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX books_match ON books(title_key, COALESCE(author_key, ''));
CREATE UNIQUE INDEX books_isbn ON books(isbn) WHERE isbn IS NOT NULL;
CREATE INDEX books_page ON books(page_id);
CREATE INDEX books_recent ON books(created_at DESC, id DESC);

CREATE TABLE read_books (
  read_id TEXT PRIMARY KEY REFERENCES reads(id) ON DELETE CASCADE,
  book_id TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
  linked_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  linked_at INTEGER NOT NULL
);
CREATE INDEX read_books_book ON read_books(book_id);

CREATE TABLE shelves (
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  book_id TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN ('want', 'current', 'finished', 'stopped')),
  audience TEXT NOT NULL CHECK (audience IN ('private', 'followers', 'instance')),
  started_at INTEGER,
  finished_at INTEGER,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, book_id)
);
CREATE INDEX shelves_owner_page ON shelves(account_id, updated_at DESC, book_id DESC);
CREATE INDEX shelves_book ON shelves(book_id, audience);

CREATE TABLE social_posts (
  id TEXT PRIMARY KEY,
  author_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  root_id TEXT REFERENCES social_posts(id) ON DELETE CASCADE,
  parent_id TEXT REFERENCES social_posts(id) ON DELETE CASCADE,
  kind TEXT NOT NULL CHECK (kind IN ('update', 'question', 'review', 'recommendation', 'comment')),
  audience TEXT NOT NULL CHECK (audience IN ('private', 'followers', 'club', 'instance')),
  club_id TEXT REFERENCES clubs(id) ON DELETE CASCADE,
  book_id TEXT REFERENCES books(id) ON DELETE SET NULL,
  body TEXT NOT NULL,
  rating INTEGER CHECK (rating BETWEEN 1 AND 5),
  is_spoiler INTEGER NOT NULL DEFAULT 0 CHECK (is_spoiler IN (0, 1)),
  created_at INTEGER NOT NULL,
  edited_at INTEGER,
  CHECK ((audience = 'club') = (club_id IS NOT NULL)),
  CHECK ((kind = 'comment') = (root_id IS NOT NULL))
);
CREATE INDEX social_posts_feed ON social_posts(root_id, created_at DESC, id DESC);
CREATE INDEX social_posts_author ON social_posts(author_id, root_id, created_at DESC, id DESC);
CREATE INDEX social_posts_book ON social_posts(book_id, created_at DESC, id DESC);
CREATE INDEX social_posts_club ON social_posts(club_id, created_at DESC, id DESC);
CREATE INDEX social_posts_parent ON social_posts(parent_id);

CREATE TABLE social_reactions (
  post_id TEXT NOT NULL REFERENCES social_posts(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  emoji TEXT NOT NULL,
  PRIMARY KEY (post_id, account_id, emoji)
);

CREATE TABLE social_reports (
  id TEXT PRIMARY KEY,
  post_id TEXT REFERENCES social_posts(id) ON DELETE SET NULL,
  reporter_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  reason TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  resolved_at INTEGER,
  resolved_by TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  resolution TEXT CHECK (resolution IN ('removed', 'kept'))
);
CREATE INDEX social_reports_open ON social_reports(resolved_at, created_at);

CREATE TABLE notifications (
  id TEXT PRIMARY KEY,
  recipient_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  actor_id TEXT REFERENCES accounts(id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  club_id TEXT REFERENCES clubs(id) ON DELETE CASCADE,
  post_id TEXT REFERENCES social_posts(id) ON DELETE CASCADE,
  subject_key TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  read_at INTEGER,
  UNIQUE (recipient_id, kind, subject_key)
);
CREATE INDEX notifications_inbox ON notifications(recipient_id, created_at DESC, id DESC);

CREATE TABLE notification_settings (
  account_id TEXT PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
  replies INTEGER NOT NULL DEFAULT 1 CHECK (replies IN (0, 1)),
  mentions INTEGER NOT NULL DEFAULT 1 CHECK (mentions IN (0, 1)),
  follows INTEGER NOT NULL DEFAULT 1 CHECK (follows IN (0, 1)),
  clubs INTEGER NOT NULL DEFAULT 1 CHECK (clubs IN (0, 1))
);

CREATE TABLE club_mutes (
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  club_id TEXT NOT NULL REFERENCES clubs(id) ON DELETE CASCADE,
  PRIMARY KEY (account_id, club_id)
);
