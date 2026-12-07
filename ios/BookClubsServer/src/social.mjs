import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { activeMember, enabledAdmin, manages } from "./permissions.mjs";
import { notify } from "./notifications.mjs";

const icons = new Set(["initials", "book", "feather", "lantern", "moon", "star", "leaf", "compass", "teacup", "owl", "fox", "wave"]);
const palettes = new Set(["ember", "moss", "ocean", "plum", "slate", "honey", "rose", "ink"]);
const emojis = new Set(["❤️", "😂", "😮", "👏", "📚"]);
const shelfStatuses = ["want", "current", "finished", "stopped"];
const shelfAudiences = ["private", "followers", "instance"];
const postKinds = ["update", "question", "review", "recommendation"];
const postAudiences = ["private", "followers", "club", "instance"];
const feedFilters = ["all", "following", "clubs"];
const stale = () => new HTTPError(409, "Your sign-in changed while this request was running. Sign in again.", "credentials_changed");
const unavailableProfile = () => new HTTPError(404, "This profile is unavailable.", "profile_unavailable");
const unavailableBook = () => new HTTPError(404, "This book is unavailable.", "book_unavailable");
const unavailablePost = () => new HTTPError(404, "This post is unavailable.", "post_unavailable");

// Every social write re-asserts inside SQL that the session is still live and the account still enabled.
export function live(c) {
  return { sql: "EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?) AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND disabled_at IS NULL)",
    args: [c.tokenHash, c.now, c.user] };
}

export function cursor(c, name, ascending = false) {
  const value = c.url.searchParams.get(name);
  if (value == null || value === "") return ascending ? [-1, ""] : [Number.MAX_SAFE_INTEGER, ""];
  const match = /^(\d{1,16})\.([a-f0-9-]{36})$/u.exec(value);
  if (!match || !Number.isSafeInteger(Number(match[1]))) throw new HTTPError(400, "The page cursor is invalid.", "invalid_cursor");
  return [Number(match[1]), match[2]];
}

const page = (rows, limit, time = "createdAt", key = "id") => {
  const more = rows.length > limit;
  if (more) rows.pop();
  return { rows, next: more ? `${rows.at(-1)[time]}.${rows.at(-1)[key]}` : null };
};

export function personFields(alias, profiles, prefix) {
  return `${alias}.id AS ${prefix}ID, ${alias}.name AS ${prefix}Name, ${alias}.username AS ${prefix}Username,
  COALESCE(${profiles}.avatar_icon, 'initials') AS ${prefix}Icon, COALESCE(${profiles}.avatar_palette, 'ember') AS ${prefix}Palette`;
}
export function person({ id, name, username, icon, palette }) {
  return { id, name, username: username ?? null, avatar: { icon, palette } };
}
export function personFrom(row, prefix) {
  return person({ id: row[`${prefix}ID`], name: row[`${prefix}Name`], username: row[`${prefix}Username`], icon: row[`${prefix}Icon`], palette: row[`${prefix}Palette`] });
}

// (viewer, viewer) — no block in either direction between the viewer and the account in `column`.
const unblocked = (column) => `NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_id = ${column}) OR (blocked_id = ? AND account_id = ${column}))`;
// (a, b, b, a)
const noBlockBetween = "NOT EXISTS (SELECT 1 FROM blocks WHERE (account_id = ? AND blocked_id = ?) OR (account_id = ? AND blocked_id = ?))";
const enabled = (column) => `EXISTS (SELECT 1 FROM accounts AS enabledAccounts WHERE enabledAccounts.id = ${column} AND enabledAccounts.disabled_at IS NULL)`;
// (viewer) — the viewer may still see the account in `column`.
const accountVisible = (column) => `${enabled(column)} AND ${unblocked(column)}`;

// Post `p` with root `r` (p = r for roots) is visible to the viewer: the writer must be acceptable and the root must still be
// in the viewer's audience, so a member's own reply disappears with the root. Takes visibleArgs(viewer): nine copies of the viewer id.
export function visible(p, r) {
  return `((${p}.author_id = ? OR (${enabled(`${p}.author_id`)} AND ${unblocked(`${p}.author_id`)}))
  AND (${r}.author_id = ? OR (${enabled(`${r}.author_id`)} AND ${unblocked(`${r}.author_id`)}
    AND (${r}.audience = 'instance'
      OR (${r}.audience = 'followers' AND EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = ${r}.author_id AND state = 'accepted'))
      OR (${r}.audience = 'club' AND (EXISTS (SELECT 1 FROM memberships WHERE club_id = ${r}.club_id AND account_id = ? AND state = 'active')
        OR EXISTS (SELECT 1 FROM accounts WHERE id = ? AND role = 'admin' AND disabled_at IS NULL)))))))`;
}
export const visibleArgs = (viewer) => Array(9).fill(viewer);
// (post, ...visibleArgs)
export const postVisible = () => `EXISTS (SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ? AND ${visible("p", "r")})`;

// Profiles

const profileFields = `accounts.id, accounts.name, accounts.username, profiles.bio, COALESCE(profiles.avatar_icon, 'initials') AS icon,
  COALESCE(profiles.avatar_palette, 'ember') AS palette, COALESCE(profiles.genres, '[]') AS genres,
  COALESCE(profiles.discoverable, 0) AS discoverable, COALESCE(profiles.approve_follows, 1) AS approveFollows`;

async function profileRecord(c, id) {
  const row = await c.first(`SELECT ${profileFields},
      (SELECT count(*) FROM follows WHERE followee_id = accounts.id AND state = 'accepted' AND ${accountVisible("follower_id")}) AS followers,
      (SELECT count(*) FROM follows WHERE follower_id = accounts.id AND state = 'accepted' AND ${accountVisible("followee_id")}) AS following,
      (SELECT count(*) FROM social_posts p JOIN social_posts r ON r.id = p.id WHERE p.author_id = accounts.id AND p.root_id IS NULL AND ${visible("p", "r")}) AS posts,
      (SELECT state FROM follows WHERE follower_id = ? AND followee_id = accounts.id) AS followingState,
      (SELECT state FROM follows WHERE follower_id = accounts.id AND followee_id = ?) AS followedByState,
      (SELECT count(*) FROM follows WHERE followee_id = accounts.id AND state = 'pending' AND ${accountVisible("follower_id")}) AS requests
    FROM accounts LEFT JOIN profiles ON profiles.account_id = accounts.id
    WHERE accounts.id = ? AND ${accountVisible("accounts.id")}`,
  c.user, c.user, c.user, c.user, ...visibleArgs(c.user), c.user, c.user, c.user, c.user, id, c.user, c.user);
  if (!row) throw unavailableProfile();
  const self = row.id === c.user;
  return {
    ...person(row), bio: row.bio ?? null, genres: JSON.parse(row.genres), discoverable: Boolean(row.discoverable), approveFollows: Boolean(row.approveFollows),
    counts: { followers: row.followers, following: row.following, posts: row.posts },
    relationship: { following: row.followingState ?? "none", followedBy: row.followedByState ?? "none", blocked: false },
    isSelf: self, ...(self ? { requests: row.requests } : {}),
  };
}

async function updateProfile(c) {
  const input = await c.body();
  const current = await c.first("SELECT bio, avatar_icon AS icon, avatar_palette AS palette, genres, discoverable, approve_follows AS approveFollows FROM profiles WHERE account_id = ?", c.user)
    ?? { bio: null, icon: "initials", palette: "ember", genres: "[]", discoverable: 0, approveFollows: 1 };
  const fields = ["name", "bio", "avatar", "genres", "discoverable", "approveFollows"];
  if (!fields.some((field) => input[field] !== undefined)) throw new HTTPError(400, "Choose a profile detail to change.");
  const name = input.name === undefined ? null : text(input.name, 36);
  if (name && /[\t\r\n]/u.test(name)) throw new HTTPError(400, "Enter a display name on one line.");
  const bio = input.bio === undefined ? current.bio : text(input.bio, 300, false);
  let genres = JSON.parse(current.genres);
  if (input.genres !== undefined) {
    if (!Array.isArray(input.genres) || input.genres.length > 8) throw new HTTPError(400, "Choose up to 8 genres.");
    const seen = new Set();
    genres = input.genres.map((genre) => text(genre, 30)).filter((genre) => {
      const key = genre.toLowerCase();
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    });
  }
  let { icon, palette } = current;
  if (input.avatar !== undefined) {
    if (!input.avatar || typeof input.avatar !== "object" || !icons.has(input.avatar.icon) || !palettes.has(input.avatar.palette)) {
      throw new HTTPError(400, "Choose an avatar icon and palette from the presets.");
    }
    ({ icon, palette } = input.avatar);
  }
  for (const flag of ["discoverable", "approveFollows"]) {
    if (input[flag] !== undefined && typeof input[flag] !== "boolean") throw new HTTPError(400, "Profile settings are on or off.");
  }
  const discoverable = input.discoverable ?? Boolean(current.discoverable);
  const approveFollows = input.approveFollows ?? Boolean(current.approveFollows);
  passFilter(c.env, name, bio, ...genres);
  const session = live(c);
  const results = await c.batch([
    c.sql(`INSERT INTO profiles (account_id, bio, avatar_icon, avatar_palette, genres, discoverable, approve_follows, updated_at) SELECT ?, ?, ?, ?, ?, ?, ?, ? WHERE ${session.sql}
      ON CONFLICT(account_id) DO UPDATE SET bio = excluded.bio, avatar_icon = excluded.avatar_icon, avatar_palette = excluded.avatar_palette,
      genres = excluded.genres, discoverable = excluded.discoverable, approve_follows = excluded.approve_follows, updated_at = excluded.updated_at`,
    c.user, bio, icon, palette, JSON.stringify(genres), Number(discoverable), Number(approveFollows), c.now, ...session.args),
    ...(name ? [c.sql(`UPDATE accounts SET name = ? WHERE id = ? AND ${session.sql}`, name, c.user, ...session.args)] : []),
  ]);
  if (!results[0].meta.changes) throw stale();
  return response(await profileRecord(c, c.user));
}

const like = (value) => `%${value.replace(/[\\%_]/gu, "\\$&")}%`;

async function people(c) {
  const query = text(c.url.searchParams.get("q"), 60, false);
  if (!query || [...query].length < 2) throw new HTTPError(400, "Enter at least 2 characters to search.");
  await c.rateLimit("people", c.user, 60, 60_000);
  const rows = await c.all(`SELECT ${personFields("accounts", "profiles", "person")}, profiles.bio, profiles.genres
    FROM accounts JOIN profiles ON profiles.account_id = accounts.id
    WHERE profiles.discoverable = 1 AND accounts.disabled_at IS NULL AND accounts.id <> ? AND ${unblocked("accounts.id")}
      AND (accounts.name LIKE ? ESCAPE '\\' OR accounts.username LIKE ? ESCAPE '\\')
    ORDER BY accounts.name, accounts.id LIMIT 20`, c.user, c.user, c.user, like(query), like(query));
  return response({ people: rows.map((row) => ({ ...personFrom(row, "person"), bio: row.bio ?? null, genres: JSON.parse(row.genres) })) });
}

// Follows

async function follow(c, target) {
  if (target === c.user) throw new HTTPError(400, "You cannot follow yourself.", "self_follow");
  await c.rateLimit("follow", c.user, 60, 3_600_000);
  // The target is checked before any existing relationship is reported, so a disabled or blocked account reveals nothing.
  const profile = await c.first(`SELECT COALESCE(profiles.approve_follows, 1) AS approve, follows.state FROM accounts LEFT JOIN profiles ON profiles.account_id = accounts.id
    LEFT JOIN follows ON follows.follower_id = ? AND follows.followee_id = accounts.id WHERE accounts.id = ? AND ${accountVisible("accounts.id")}`, c.user, target, c.user, c.user);
  if (!profile) throw unavailableProfile();
  if (profile.state) return response({ state: profile.state });
  const state = profile.approve ? "pending" : "accepted";
  const session = live(c);
  const settled = { sql: "EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = ? AND state = ?)", args: [c.user, target, state] };
  const results = await c.batch([
    c.sql(`INSERT OR IGNORE INTO follows (follower_id, followee_id, state, created_at, accepted_at) SELECT ?, ?, ?, ?, ?
      WHERE ${session.sql} AND ${enabled("?")} AND ${noBlockBetween}
      AND COALESCE((SELECT approve_follows FROM profiles WHERE account_id = ?), 1) = ?`,
    c.user, target, state, c.now, state === "accepted" ? c.now : null, ...session.args, target, c.user, target, target, c.user, target, Number(profile.approve)),
    ...notify(c, { kind: state === "pending" ? "follow_request" : "follow", recipientIDs: [target], subjectKey: `follow:${c.user}`, guard: settled }),
  ]);
  if (!results[0].meta.changes) {
    const now = await c.first(`SELECT follows.state FROM follows JOIN accounts ON accounts.id = follows.followee_id
      WHERE follower_id = ? AND followee_id = ? AND ${accountVisible("accounts.id")}`, c.user, target, c.user, c.user);
    if (now) return response({ state: now.state });
    throw unavailableProfile();
  }
  return response({ state });
}

function unfollowStatements(c, follower, followee) {
  const session = live(c);
  return [
    c.sql(`DELETE FROM follows WHERE follower_id = ? AND followee_id = ? AND ${session.sql}`, follower, followee, ...session.args),
    c.sql(`DELETE FROM notifications WHERE kind IN ('follow_request', 'follow') AND actor_id = ? AND recipient_id = ? AND ${session.sql}`, follower, followee, ...session.args),
    c.sql(`DELETE FROM notifications WHERE kind = 'follow_accepted' AND actor_id = ? AND recipient_id = ? AND ${session.sql}`, followee, follower, ...session.args),
  ];
}

async function followLists(c) {
  const list = (join, condition, since) => c.sql(`SELECT ${personFields("accounts", "profiles", "person")}, ${since} AS at
    FROM follows JOIN accounts ON accounts.id = follows.${join} LEFT JOIN profiles ON profiles.account_id = accounts.id
    WHERE ${condition} AND ${accountVisible("accounts.id")} ORDER BY at DESC, accounts.id LIMIT 200`, c.user, c.user, c.user);
  const [following, followers, requests, outgoing] = await c.batch([
    list("followee_id", "follower_id = ? AND state = 'accepted'", "follows.accepted_at"),
    list("follower_id", "followee_id = ? AND state = 'accepted'", "follows.accepted_at"),
    list("follower_id", "followee_id = ? AND state = 'pending'", "follows.created_at"),
    list("followee_id", "follower_id = ? AND state = 'pending'", "follows.created_at"),
  ]);
  const people = (rows, key) => rows.results.map((row) => ({ ...personFrom(row, "person"), [key]: row.at }));
  return response({ following: people(following, "since"), followers: people(followers, "since"), requests: people(requests, "requestedAt"), outgoing: people(outgoing, "requestedAt") });
}

async function approveFollower(c, follower) {
  const input = await c.body();
  if (input.accepted !== true) throw new HTTPError(400, "Send accepted: true to approve a request, or DELETE to decline it.");
  const session = live(c);
  // Side effects are tied to this approval: the row must now be accepted at this instant, so a repeat or a failed approval changes nothing.
  const approved = { sql: "EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = ? AND state = 'accepted' AND accepted_at = ?)", args: [follower, c.user, c.now] };
  const results = await c.batch([
    c.sql(`UPDATE follows SET state = 'accepted', accepted_at = ? WHERE follower_id = ? AND followee_id = ? AND state = 'pending' AND ${session.sql}
      AND ${enabled("?")} AND ${noBlockBetween}`, c.now, follower, c.user, ...session.args, follower, c.user, follower, follower, c.user),
    c.sql(`DELETE FROM notifications WHERE kind = 'follow_request' AND actor_id = ? AND recipient_id = ? AND ${approved.sql}`, follower, c.user, ...approved.args),
    ...notify(c, { kind: "follow_accepted", recipientIDs: [follower], subjectKey: `follow:${c.user}`, guard: approved }),
  ]);
  if (!results[0].meta.changes) throw new HTTPError(404, "There is no pending request from this person.");
  return response({ ok: true });
}

// Books

function normalizeKey(value) {
  return value == null ? null : value.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();
}

function isbn(value) {
  if (value == null || value === "") return null;
  if (typeof value !== "string") throw new HTTPError(400, "Enter a valid ISBN.", "invalid_isbn");
  const digits = value.toUpperCase().replace(/[^0-9X]/gu, "");
  const invalid = new HTTPError(400, "Enter a valid ISBN.", "invalid_isbn");
  if (digits.length === 10) {
    const sum = [...digits].reduce((total, character, index) => total + (character === "X" ? 10 : Number(character)) * (10 - index), 0);
    if (digits.slice(0, 9).includes("X") || sum % 11 !== 0) throw invalid;
    const core = "978" + digits.slice(0, 9);
    const check = (10 - [...core].reduce((total, digit, index) => total + Number(digit) * (index % 2 ? 3 : 1), 0) % 10) % 10;
    return core + check;
  }
  if (digits.length !== 13 || digits.includes("X")) throw invalid;
  const total = [...digits].reduce((sum, digit, index) => sum + Number(digit) * (index % 2 ? 3 : 1), 0);
  if (total % 10 !== 0) throw invalid;
  return digits;
}

const bookFields = "books.id, books.title, books.author, books.isbn, COALESCE(books.page_id, books.id) AS pageID, books.created_at AS createdAt";
const bookSummary = ({ id, title, author, isbn: code, pageID }) => ({ id, title, author: author ?? null, isbn: code ?? null, pageID });
const bookRow = (row) => ({ ...bookSummary(row), createdAt: row.createdAt });

function bookInput(input, env, current = {}) {
  const title = input.title === undefined ? current.title : text(input.title, 160);
  const author = input.author === undefined ? current.author ?? null : text(input.author, 120, false);
  const code = input.isbn === undefined ? current.isbn ?? null : isbn(input.isbn);
  if (!title) throw new HTTPError(400, "Enter a book title.");
  passFilter(env, title, author);
  return { title, author, isbn: code, titleKey: normalizeKey(title), authorKey: normalizeKey(author) };
}

// A valid ISBN that already exists wins; otherwise title and author must both match and the identifiers must not conflict,
// so two editions with different ISBNs stay separate books and title-only never merges into an authored book.
async function findOrCreateBook(c, input) {
  const book = bookInput(input, c.env);
  const match = async () => {
    if (book.isbn) {
      const byISBN = await c.first(`SELECT ${bookFields} FROM books WHERE isbn = ?`, book.isbn);
      if (byISBN) return byISBN;
    }
    return c.first(`SELECT ${bookFields} FROM books WHERE title_key = ? AND COALESCE(author_key, '') = ? AND (isbn IS NULL OR ? IS NULL)
      ORDER BY created_at, id LIMIT 1`, book.titleKey, book.authorKey ?? "", book.isbn);
  };
  const existing = await match();
  if (existing) return { book: bookRow(existing), created: false };
  const id = crypto.randomUUID();
  const session = live(c);
  try {
    const result = await c.run(`INSERT INTO books (id, title, author, isbn, title_key, author_key, created_by, created_at) SELECT ?, ?, ?, ?, ?, ?, ?, ? WHERE ${session.sql}`,
      id, book.title, book.author, book.isbn, book.titleKey, book.authorKey, c.user, c.now, ...session.args);
    if (!result.meta.changes) throw stale();
  } catch (error) {
    if (!/UNIQUE constraint failed/u.test(error.message)) throw error;
    const raced = await match();
    if (raced) return { book: bookRow(raced), created: false };
    throw error;
  }
  return { book: bookRow(await c.first(`SELECT ${bookFields} FROM books WHERE id = ?`, id)), created: true };
}

// (user, book): an enabled administrator, or the enabled host who created that book record. Hosts never edit another host's records.
const curates = `EXISTS (SELECT 1 FROM books JOIN accounts ON accounts.id = ? WHERE books.id = ? AND accounts.disabled_at IS NULL
  AND (accounts.role = 'admin' OR (accounts.role = 'host' AND books.created_by = accounts.id)))`;

function requireLibrarian(c) {
  if (!["host", "admin"].includes(c.account.role)) throw new HTTPError(403, "Only hosts and administrators change book details.", "host_required");
}

async function requireCurator(c, bookID) {
  requireLibrarian(c);
  if (!await c.first("SELECT 1 FROM books WHERE id = ?", bookID)) throw unavailableBook();
  if (!await c.first(`SELECT 1 WHERE ${curates}`, c.user, bookID)) throw new HTTPError(403, "Only the host who added this book or an administrator can change it.", "host_required");
}

async function bookPage(c, id) {
  const requested = await c.first(`SELECT ${bookFields} FROM books WHERE id = ?`, id);
  if (!requested) throw unavailableBook();
  const pageID = requested.pageID;
  const [book, editions, shelf, summary, clubReads, readers, curator] = await c.batch([
    c.sql(`SELECT ${bookFields} FROM books WHERE id = ?`, pageID),
    c.sql(`SELECT ${bookFields} FROM books WHERE page_id = ? ORDER BY title, id`, pageID),
    c.sql(`SELECT ${shelfFields} ${shelfJoins} WHERE shelves.account_id = ? AND COALESCE(books.page_id, books.id) = ? ORDER BY shelves.updated_at DESC LIMIT 1`, c.user, pageID),
    c.sql(`SELECT count(*) AS count, avg(p.rating) AS average FROM social_posts p JOIN social_posts r ON r.id = p.id JOIN books ON books.id = p.book_id
      WHERE p.root_id IS NULL AND p.kind = 'review' AND COALESCE(books.page_id, books.id) = ? AND ${visible("p", "r")}`, pageID, ...visibleArgs(c.user)),
    c.sql(`SELECT reads.club_id AS clubID, clubs.name AS clubName, reads.id AS readID, reads.title, reads.author, reads.created_at AS createdAt, reads.closed_at AS closedAt
      FROM read_books JOIN reads ON reads.id = read_books.read_id JOIN clubs ON clubs.id = reads.club_id JOIN books ON books.id = read_books.book_id
      WHERE COALESCE(books.page_id, books.id) = ? AND (EXISTS (SELECT 1 FROM memberships WHERE club_id = reads.club_id AND account_id = ? AND state = 'active') OR ${enabledAdmin})
      ORDER BY reads.created_at DESC, reads.id LIMIT 50`, pageID, c.user, c.user),
    c.sql(`SELECT ${personFields("accounts", "profiles", "person")}, shelves.status, shelves.finished_at AS finishedAt ${shelfJoins}
      JOIN accounts ON accounts.id = shelves.account_id LEFT JOIN profiles ON profiles.account_id = accounts.id
      WHERE COALESCE(books.page_id, books.id) = ? AND shelves.account_id <> ? AND ${accountVisible("accounts.id")}
      AND (shelves.audience = 'instance' OR (shelves.audience = 'followers' AND EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = shelves.account_id AND state = 'accepted')))
      ORDER BY shelves.updated_at DESC, shelves.account_id LIMIT 50`, pageID, c.user, c.user, c.user, c.user),
    c.sql(`SELECT 1 WHERE ${curates}`, c.user, pageID),
  ]);
  const posts = await fetchPosts(c, "p.root_id IS NULL AND COALESCE(books.page_id, books.id) = ?", [pageID]);
  const canEdit = curator.results.length > 0;
  return response({
    book: bookRow(book.results[0]), requested: requested.id, editions: editions.results.map(bookRow), canEdit, canLink: canEdit,
    shelf: shelf.results[0] ? shelfEntry(shelf.results[0]) : null,
    reviewSummary: { count: summary.results[0].count, average: summary.results[0].average ?? null },
    posts: await presentPosts(c, posts.rows), before: posts.next, clubReads: clubReads.results,
    readers: readers.results.map((row) => ({ person: personFrom(row, "person"), status: row.status, finishedAt: row.finishedAt })),
  });
}

async function bookRoutes(c) {
  const [, id, section, edition] = c.path;
  if (!id && c.method === "GET") {
    const query = text(c.url.searchParams.get("q"), 120, false);
    const [at, cursorID] = cursor(c, "before");
    const rows = await c.all(`SELECT ${bookFields} FROM books WHERE (? IS NULL OR title LIKE ? ESCAPE '\\' OR author LIKE ? ESCAPE '\\')
      AND (created_at, id) < (?, ?) ORDER BY created_at DESC, id DESC LIMIT 41`, query, like(query ?? ""), like(query ?? ""), at, cursorID);
    const { rows: books, next } = page(rows, 40);
    return response({ books: books.map(bookRow), before: next });
  }
  if (!id && c.method === "POST") {
    const { book, created } = await findOrCreateBook(c, await c.body());
    return response(book, created ? 201 : 200);
  }
  if (!id) return null;
  if (!section && c.method === "GET") return bookPage(c, id);
  if (!section && c.method === "PATCH") {
    await requireCurator(c, id);
    const input = await c.body();
    const current = await c.first(`SELECT ${bookFields} FROM books WHERE id = ?`, id);
    if (!current) throw unavailableBook();
    const book = bookInput(input, c.env, current);
    const session = live(c);
    try {
      const result = await c.run(`UPDATE books SET title = ?, author = ?, isbn = ?, title_key = ?, author_key = ? WHERE id = ? AND ${curates} AND ${session.sql}`,
        book.title, book.author, book.isbn, book.titleKey, book.authorKey, id, c.user, id, ...session.args);
      if (!result.meta.changes) throw stale();
    } catch (error) {
      if (/UNIQUE constraint failed/u.test(error.message)) throw new HTTPError(409, "Another book already has this ISBN.", "book_conflict");
      throw error;
    }
    return response(bookRow(await c.first(`SELECT ${bookFields} FROM books WHERE id = ?`, id)));
  }
  if (section === "editions" && !edition && c.method === "PUT") {
    await requireCurator(c, id);
    const target = text((await c.body()).editionID, 36);
    if (target === id) throw new HTTPError(400, "A book cannot be an edition of itself.");
    await requireCurator(c, target);
    const session = live(c);
    const result = await c.run(`UPDATE books SET page_id = ? WHERE id = ? AND page_id IS NULL AND NOT EXISTS (SELECT 1 FROM books WHERE page_id = ?)
      AND EXISTS (SELECT 1 FROM books WHERE id = ? AND page_id IS NULL) AND ${curates} AND ${curates} AND ${session.sql}`,
    id, target, target, id, c.user, id, c.user, target, ...session.args);
    if (!result.meta.changes) {
      const rows = await c.all("SELECT id, page_id AS pageID FROM books WHERE id IN (?, ?)", id, target);
      if (rows.length < 2) throw unavailableBook();
      if (rows.find((row) => row.id === target).pageID === id) return response({ ok: true });
      throw new HTTPError(409, "Editions link one level deep: choose a book that is not already a page or an edition.", "edition_conflict");
    }
    return response({ ok: true });
  }
  if (section === "editions" && edition && c.path.length === 4 && c.method === "DELETE") {
    await requireCurator(c, id);
    const session = live(c);
    const result = await c.run(`UPDATE books SET page_id = NULL WHERE id = ? AND page_id = ? AND ${curates} AND ${session.sql}`, edition, id, c.user, id, ...session.args);
    if (!result.meta.changes) throw unavailableBook();
    return response({ ok: true });
  }
  if (section === "posts" && !edition && c.method === "GET") {
    if (!await c.first("SELECT 1 FROM books WHERE id = ?", id)) throw unavailableBook();
    const posts = await fetchPosts(c, "p.root_id IS NULL AND COALESCE(books.page_id, books.id) = (SELECT COALESCE(page_id, id) FROM books WHERE id = ?)", [id]);
    return response({ posts: await presentPosts(c, posts.rows), before: posts.next });
  }
  return null;
}

async function readBook(c, club, read) {
  if (!["GET", "PUT", "DELETE"].includes(c.method)) return null;
  await c.requireMembership(club, c.method !== "GET");
  await c.requireRead(club, read);
  if (c.method === "GET") {
    const row = await c.first(`SELECT ${bookFields} FROM read_books JOIN books ON books.id = read_books.book_id WHERE read_id = ?`, read);
    return response({ book: row ? bookRow(row) : null });
  }
  const session = live(c);
  if (c.method === "DELETE") {
    await c.run(`DELETE FROM read_books WHERE read_id = ? AND ${manages} AND ${session.sql}`, read, club, c.user, c.user, ...session.args);
    return response({ ok: true });
  }
  const input = await c.body();
  let book;
  if (input.bookID != null) {
    const row = await c.first(`SELECT ${bookFields} FROM books WHERE id = ?`, text(input.bookID, 36));
    if (!row) throw unavailableBook();
    book = bookRow(row);
  } else if (input.book && typeof input.book === "object") {
    ({ book } = await findOrCreateBook(c, input.book));
  } else {
    throw new HTTPError(400, "Choose a book by id or enter its title.");
  }
  const result = await c.run(`INSERT INTO read_books (read_id, book_id, linked_by, linked_at) SELECT ?, ?, ?, ?
    WHERE ${manages} AND ${session.sql} AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ?) AND EXISTS (SELECT 1 FROM books WHERE id = ?)
    ON CONFLICT(read_id) DO UPDATE SET book_id = excluded.book_id, linked_by = excluded.linked_by, linked_at = excluded.linked_at`,
  read, book.id, c.user, c.now, club, c.user, c.user, ...session.args, read, club, book.id);
  if (!result.meta.changes) throw new HTTPError(409, "The club changed. Refresh and try again.");
  return response({ book });
}

// Shelves

const shelfFields = `shelves.status, shelves.audience, shelves.started_at AS startedAt, shelves.finished_at AS finishedAt,
  shelves.created_at AS createdAt, shelves.updated_at AS updatedAt, ${bookFields}`;
const shelfJoins = "FROM shelves JOIN books ON books.id = shelves.book_id";
const shelfEntry = (row) => ({ book: bookSummary(row), status: row.status, audience: row.audience,
  startedAt: row.startedAt, finishedAt: row.finishedAt, createdAt: row.createdAt, updatedAt: row.updatedAt });

async function shelfList(c, owner, projection, args) {
  const status = c.url.searchParams.get("status");
  if (status != null && !shelfStatuses.includes(status)) throw new HTTPError(400, "Choose a shelf: want, current, finished or stopped.");
  const [at, id] = cursor(c, "before");
  const rows = await c.all(`SELECT ${shelfFields} ${shelfJoins} WHERE shelves.account_id = ? AND (? IS NULL OR shelves.status = ?) AND ${projection}
    AND (shelves.updated_at, shelves.book_id) < (?, ?) ORDER BY shelves.updated_at DESC, shelves.book_id DESC LIMIT 51`, owner, status, status, ...args, at, id);
  const { rows: entries, next } = page(rows, 50, "updatedAt");
  return response({ shelf: entries.map(shelfEntry), before: next });
}

async function putShelf(c, bookID) {
  const input = await c.body();
  if (!bookID) {
    if (!input.book || typeof input.book !== "object") throw new HTTPError(400, "Enter the book's title to add it to your shelf.");
    bookID = (await findOrCreateBook(c, input.book)).book.id;
  } else if (!await c.first("SELECT 1 FROM books WHERE id = ?", bookID)) {
    throw unavailableBook();
  }
  if (!shelfStatuses.includes(input.status)) throw new HTTPError(400, "Choose a shelf: want, current, finished or stopped.");
  if (input.audience !== undefined && !shelfAudiences.includes(input.audience)) throw new HTTPError(400, "Choose who can see this shelf entry.");
  const current = await c.first("SELECT audience, started_at AS startedAt, finished_at AS finishedAt FROM shelves WHERE account_id = ? AND book_id = ?", c.user, bookID);
  const audience = input.audience ?? current?.audience ?? "private";
  const startedAt = input.startedAt === undefined ? current?.startedAt ?? null : date(input.startedAt);
  const finishedAt = input.finishedAt === undefined ? current?.finishedAt ?? null : date(input.finishedAt);
  const session = live(c);
  const result = await c.run(`INSERT INTO shelves (account_id, book_id, status, audience, started_at, finished_at, created_at, updated_at) SELECT ?, ?, ?, ?, ?, ?, ?, ?
    WHERE ${session.sql} AND EXISTS (SELECT 1 FROM books WHERE id = ?)
    ON CONFLICT(account_id, book_id) DO UPDATE SET status = excluded.status, audience = excluded.audience, started_at = excluded.started_at,
    finished_at = excluded.finished_at, updated_at = excluded.updated_at`,
  c.user, bookID, input.status, audience, startedAt, finishedAt, c.now, c.now, ...session.args, bookID);
  if (!result.meta.changes) throw stale();
  return response(shelfEntry(await c.first(`SELECT ${shelfFields} ${shelfJoins} WHERE shelves.account_id = ? AND shelves.book_id = ?`, c.user, bookID)));
}

// Posts

const postFields = `p.id, p.kind, r.audience, r.club_id AS clubID, clubs.name AS clubName, ${personFields("authors", "authorProfiles", "author")},
  books.id AS bookID, books.title AS bookTitle, books.author AS bookAuthor, books.isbn AS bookISBN, COALESCE(books.page_id, books.id) AS bookPageID,
  p.body, p.rating, p.is_spoiler AS isSpoiler, p.parent_id AS parentID, p.root_id AS rootID, p.created_at AS createdAt, p.edited_at AS editedAt,
  (SELECT count(*) FROM social_posts c WHERE (CASE WHEN p.root_id IS NULL THEN c.root_id = p.id ELSE c.parent_id = p.id END) AND ${visible("c", "r")}) AS replyCount,
  (r.club_id IS NOT NULL AND EXISTS (SELECT 1 FROM clubs JOIN accounts owners ON owners.id = clubs.owner_id
    WHERE clubs.id = r.club_id AND clubs.owner_id = ? AND owners.disabled_at IS NULL AND owners.role IN ('host', 'admin'))) AS hostsClub`;
const postJoins = `FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id)
  JOIN accounts authors ON authors.id = p.author_id LEFT JOIN profiles authorProfiles ON authorProfiles.account_id = p.author_id
  LEFT JOIN books ON books.id = p.book_id LEFT JOIN clubs ON clubs.id = r.club_id`;

async function fetchPosts(c, where, args, { ascending = false, limit = 40 } = {}) {
  const [at, id] = cursor(c, ascending ? "after" : "before", ascending);
  const order = ascending ? "ASC" : "DESC";
  const rows = await c.all(`SELECT ${postFields} ${postJoins} WHERE ${where} AND ${visible("p", "r")} AND (p.created_at, p.id) ${ascending ? ">" : "<"} (?, ?)
    ORDER BY p.created_at ${order}, p.id ${order} LIMIT ?`, ...visibleArgs(c.user), c.user, ...args, ...visibleArgs(c.user), at, id, limit + 1);
  return page(rows, limit);
}

async function presentPosts(c, rows, revealed = false) {
  if (!rows.length) return [];
  const placeholders = rows.map(() => "?").join(",");
  const reactions = await c.all(`SELECT post_id AS postID, emoji, count(*) AS count, sum(social_reactions.account_id = ?) AS mine
    FROM social_reactions JOIN accounts ON accounts.id = social_reactions.account_id
    WHERE post_id IN (${placeholders}) AND ${accountVisible("accounts.id")} GROUP BY post_id, emoji ORDER BY emoji`,
  c.user, ...rows.map(({ id }) => id), c.user, c.user);
  const admin = c.account.role === "admin";
  return rows.map((row) => {
    const isSpoiler = Boolean(row.isSpoiler);
    const own = row.authorID === c.user;
    const concealed = isSpoiler && !own && !revealed;
    const moderated = (row.audience === "club" && (Boolean(row.hostsClub) || admin)) || (row.audience === "instance" && admin);
    return {
      id: row.id, kind: row.kind, audience: row.audience, clubID: row.clubID, clubName: row.clubName ?? null, author: personFrom(row, "author"),
      book: row.bookID ? bookSummary({ id: row.bookID, title: row.bookTitle, author: row.bookAuthor, isbn: row.bookISBN, pageID: row.bookPageID }) : null,
      body: concealed ? "" : row.body, rating: row.rating ?? null, isSpoiler, concealed, parentID: row.parentID, rootID: row.rootID,
      createdAt: row.createdAt, editedAt: row.editedAt, replyCount: row.replyCount,
      reactions: reactions.filter((reaction) => reaction.postID === row.id).map(({ emoji, count, mine }) => ({ emoji, count, mine: Boolean(mine) })),
      canEdit: own, canDelete: own || moderated,
    };
  });
}

function mentions(body) {
  const handles = new Set();
  for (const match of body.matchAll(/(?:^|[^\p{L}\p{N}._-])@([a-z0-9][a-z0-9._-]{2,31})/giu)) {
    handles.add(match[1].toLowerCase().replace(/[._-]+$/u, ""));
    if (handles.size === 10) break;
  }
  return [...handles];
}

async function mentioned(c, body) {
  const handles = mentions(body);
  if (!handles.length) return [];
  const rows = await c.all(`SELECT id FROM accounts WHERE username IN (${handles.map(() => "?").join(",")}) AND disabled_at IS NULL`, ...handles);
  return rows.map(({ id }) => id);
}

async function feed(c) {
  const filter = c.url.searchParams.get("filter") ?? "all";
  if (!feedFilters.includes(filter)) throw new HTTPError(400, "Choose the all, following or clubs feed.");
  const scope = {
    all: ["p.root_id IS NULL", []],
    following: ["p.root_id IS NULL AND (p.author_id = ? OR EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = p.author_id AND state = 'accepted'))", [c.user, c.user]],
    clubs: ["p.root_id IS NULL AND r.audience = 'club'", []],
  }[filter];
  const { rows, next } = await fetchPosts(c, ...scope);
  return response({ filter, posts: await presentPosts(c, rows), before: next });
}

async function createPost(c) {
  const input = await c.body();
  if (!postKinds.includes(input.kind)) throw new HTTPError(400, "Choose an update, question, review or recommendation.");
  if (!postAudiences.includes(input.audience)) throw new HTTPError(400, "Choose who can see this post.");
  const body = text(input.body, 3000);
  if (input.isSpoiler !== undefined && typeof input.isSpoiler !== "boolean") throw new HTTPError(400, "Choose a spoiler setting.");
  const clubID = input.clubID == null ? null : text(input.clubID, 36);
  if ((input.audience === "club") !== (clubID != null)) throw new HTTPError(400, "Club posts need a clubID and other audiences cannot have one.", "club_required");
  const bookID = input.bookID == null ? null : text(input.bookID, 36);
  if (["review", "recommendation"].includes(input.kind) && !bookID) throw new HTTPError(400, "Reviews and recommendations need a book.", "book_required");
  const rating = input.rating == null ? null : input.rating;
  if (rating != null && (input.kind !== "review" || !Number.isInteger(rating) || rating < 1 || rating > 5)) throw new HTTPError(400, "Ratings are whole numbers from 1 to 5 on reviews.");
  if (input.audience !== "private") passFilter(c.env, body);
  if (clubID) await c.requireMembership(clubID, "member");
  if (bookID && !await c.first("SELECT 1 FROM books WHERE id = ?", bookID)) throw unavailableBook();
  await c.rateLimit("social", c.user, 30, 60_000);
  const id = crypto.randomUUID();
  const session = live(c);
  const results = await c.batch([
    c.sql(`INSERT INTO social_posts (id, author_id, kind, audience, club_id, book_id, body, rating, is_spoiler, created_at) SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
      WHERE ${session.sql} AND (? IS NULL OR ${activeMember}) AND (? IS NULL OR EXISTS (SELECT 1 FROM books WHERE id = ?))`,
    id, c.user, input.kind, input.audience, clubID, bookID, body, rating, Number(Boolean(input.isSpoiler)), c.now, ...session.args, clubID, clubID, c.user, bookID, bookID),
    ...notify(c, { kind: "mention", recipientIDs: await mentioned(c, body), clubID, postID: id, subjectKey: `post:${id}`, postVisible: true }),
  ]);
  if (!results[0].meta.changes) throw new HTTPError(409, "Your membership or sign-in changed. Refresh and try again.");
  return response({ id }, 201);
}

async function threadRoot(c, id) {
  const row = await c.first(`SELECT r.id, r.author_id AS authorID, r.audience, r.club_id AS clubID FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id)
    WHERE p.id = ? AND ${visible("p", "r")} AND ${visible("r", "r")}`, id, ...visibleArgs(c.user), ...visibleArgs(c.user));
  if (!row) throw unavailablePost();
  return row;
}

async function createComment(c, postID) {
  const root = await threadRoot(c, postID);
  const input = await c.body();
  const body = text(input.body, 3000);
  if (input.isSpoiler !== undefined && typeof input.isSpoiler !== "boolean") throw new HTTPError(400, "Choose a spoiler setting.");
  const parentID = input.parentID == null ? root.id : text(input.parentID, 36);
  const parentInThread = `p.id = ? AND COALESCE(p.root_id, p.id) = ? AND ${visible("p", "r")}`;
  const parent = await c.first(`SELECT p.author_id AS authorID, p.is_spoiler AS isSpoiler FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id)
    WHERE ${parentInThread}`, parentID, root.id, ...visibleArgs(c.user));
  if (!parent) throw new HTTPError(404, "The comment you are replying to is unavailable.", "post_unavailable");
  if (root.audience !== "private") passFilter(c.env, body);
  await c.rateLimit("social", c.user, 30, 60_000);
  const id = crypto.randomUUID();
  const session = live(c);
  // The parent is rechecked inside the write: a parent deleted or blocked after the lookup leaves nothing behind.
  const results = await c.batch([
    c.sql(`INSERT INTO social_posts (id, author_id, root_id, parent_id, kind, audience, club_id, body, is_spoiler, created_at)
      SELECT ?, ?, ?, ?, 'comment', audience, club_id, ?, ?, ? FROM social_posts WHERE id = ? AND ${session.sql}
      AND EXISTS (SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE ${parentInThread})`,
    id, c.user, root.id, parentID, body, Number(Boolean(input.isSpoiler) || Boolean(parent.isSpoiler)), c.now, root.id, ...session.args, parentID, root.id, ...visibleArgs(c.user)),
    ...notify(c, { kind: "reply", recipientIDs: [parent.authorID, root.authorID], clubID: root.clubID, postID: id, subjectKey: `post:${id}`, postVisible: true }),
    ...notify(c, { kind: "mention", recipientIDs: await mentioned(c, body), clubID: root.clubID, postID: id, subjectKey: `post:${id}`, postVisible: true }),
  ]);
  if (!results[0].meta.changes) throw new HTTPError(409, "This post changed. Refresh and try again.");
  return response({ id }, 201);
}

async function thread(c, id) {
  const root = await threadRoot(c, id);
  const reveal = c.url.searchParams.get("reveal") === "true";
  const rootRows = await c.all(`SELECT ${postFields} ${postJoins} WHERE p.id = ? AND ${visible("p", "r")}`, ...visibleArgs(c.user), c.user, root.id, ...visibleArgs(c.user));
  if (!rootRows[0]) throw unavailablePost();
  const comments = await fetchPosts(c, "p.root_id = ?", [root.id], { ascending: true, limit: 100 });
  const [post] = await presentPosts(c, rootRows, reveal);
  return response({ post, comments: await presentPosts(c, comments.rows, reveal), after: comments.next, focus: id });
}

// Audience only narrows: instance -> followers -> private; club -> private. Comments cannot move at all.
function narrower(current, next) {
  if (next === current) return true;
  if (next === "private") return true;
  return current === "instance" && next === "followers";
}

async function editPost(c, id) {
  const input = await c.body();
  const post = await c.first(`SELECT p.author_id AS authorID, p.root_id AS rootID, p.kind, r.audience, r.club_id AS clubID,
    (SELECT is_spoiler FROM social_posts WHERE id = p.parent_id) AS parentSpoiler, p.body, p.is_spoiler AS isSpoiler, p.rating
    FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ? AND ${visible("p", "r")}`, id, ...visibleArgs(c.user));
  if (!post) throw unavailablePost();
  if (post.authorID !== c.user) throw new HTTPError(403, "Only the author can edit this post.", "author_required");
  const body = input.body === undefined ? post.body : text(input.body, 3000);
  if (input.isSpoiler !== undefined && typeof input.isSpoiler !== "boolean") throw new HTTPError(400, "Choose a spoiler setting.");
  const spoiler = Number((input.isSpoiler ?? Boolean(post.isSpoiler)) || Boolean(post.parentSpoiler));
  let rating = post.rating;
  if (input.rating !== undefined) {
    if (post.kind !== "review" || (input.rating !== null && (!Number.isInteger(input.rating) || input.rating < 1 || input.rating > 5))) {
      throw new HTTPError(400, "Ratings are whole numbers from 1 to 5 on reviews.");
    }
    rating = input.rating;
  }
  let audience = post.audience;
  if (input.audience !== undefined) {
    if (post.rootID) throw new HTTPError(400, "A comment keeps the audience of its post.", "audience_broadened");
    if (!postAudiences.includes(input.audience) || !narrower(post.audience, input.audience)) throw new HTTPError(400, "A post's audience can only be narrowed.", "audience_broadened");
    audience = input.audience;
  }
  if (audience !== "private") passFilter(c.env, body);
  const session = live(c);
  const clubID = audience === "club" ? post.clubID : null;
  // Reject stale edits so concurrent audience narrowing cannot be undone.
  const results = await c.batch([
    post.rootID
      ? c.sql(`UPDATE social_posts SET body = ?, is_spoiler = ?, edited_at = ? WHERE id = ? AND author_id = ? AND ${session.sql} AND ${postVisible()}`,
        body, spoiler, c.now, id, c.user, ...session.args, id, ...visibleArgs(c.user))
      : c.sql(`UPDATE social_posts SET body = ?, is_spoiler = ?, rating = ?, audience = ?, club_id = ?, edited_at = ?
        WHERE id = ? AND author_id = ? AND audience = ? AND ${session.sql} AND ${postVisible()}`,
      body, spoiler, rating, audience, clubID, c.now, id, c.user, post.audience, ...session.args, id, ...visibleArgs(c.user)),
    c.sql("UPDATE social_posts SET audience = ?, club_id = ? WHERE root_id = ? AND EXISTS (SELECT 1 FROM social_posts WHERE id = ? AND root_id IS NULL AND audience = ? AND edited_at = ?)",
      audience, clubID, id, id, audience, c.now),
  ]);
  if (!results[0].meta.changes) {
    if (await c.first("SELECT 1 FROM social_posts WHERE id = ? AND author_id = ?", id, c.user)) throw new HTTPError(409, "This post changed while you were editing it. Refresh and try again.", "post_changed");
    throw unavailablePost();
  }
  return response({ ok: true });
}

async function deletePost(c, id) {
  const post = await c.first(`SELECT p.author_id AS authorID, r.audience, r.club_id AS clubID FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ?`, id);
  if (!post) throw unavailablePost();
  const session = live(c);
  const admin = c.account.role === "admin";
  let authority = null;
  if (post.audience === "club" && (admin || c.account.role === "host")) authority = { sql: manages, args: [post.clubID, c.user, c.user] };
  else if (post.audience === "instance" && admin) authority = { sql: enabledAdmin, args: [c.user] };
  // Moderators remove posts even when the author blocked them; everyone else learns nothing about posts outside their audience.
  if (post.authorID !== c.user && !(authority && await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args))) {
    if (!await c.first(`SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ? AND ${visible("p", "r")}`, id, ...visibleArgs(c.user))) throw unavailablePost();
    throw new HTTPError(403, "Only the author or a host can remove this post.", "author_required");
  }
  // Moderation scope is re-read from the row inside the delete, so a post narrowed to private meanwhile is no longer a moderator's to remove.
  const result = await c.run(`DELETE FROM social_posts WHERE id = ? AND ${session.sql} AND (author_id = ?
      OR (audience = 'club' AND EXISTS (SELECT 1 FROM clubs JOIN accounts owners ON owners.id = clubs.owner_id
        WHERE clubs.id = social_posts.club_id AND clubs.owner_id = ? AND owners.disabled_at IS NULL AND owners.role IN ('host', 'admin')))
      OR (audience IN ('club', 'instance') AND ${enabledAdmin}))`,
  id, ...session.args, c.user, c.user, c.user);
  if (!result.meta.changes) {
    if (post.authorID === c.user) throw stale();
    throw new HTTPError(409, "This post changed before it could be removed. Refresh and try again.", "post_changed");
  }
  return response({ ok: true });
}

async function react(c, id) {
  const { emoji, enabled: on } = await c.body();
  if (!emojis.has(emoji) || typeof on !== "boolean") throw new HTTPError(400, "Choose a supported reaction.");
  const session = live(c);
  if (!on) {
    await c.run(`DELETE FROM social_reactions WHERE post_id = ? AND account_id = ? AND emoji = ? AND ${session.sql}`, id, c.user, emoji, ...session.args);
    return response({ ok: true });
  }
  const result = await c.run(`INSERT OR IGNORE INTO social_reactions (post_id, account_id, emoji) SELECT ?, ?, ? WHERE ${session.sql} AND ${postVisible()}`,
    id, c.user, emoji, ...session.args, id, ...visibleArgs(c.user));
  // Re-asserting an existing reaction still needs current visibility, so a revoked viewer gets the same 404 as a first attempt.
  if (!result.meta.changes && !await c.first(`SELECT 1 FROM social_reactions WHERE post_id = ? AND account_id = ? AND emoji = ? AND ${session.sql} AND ${postVisible()}`,
    id, c.user, emoji, ...session.args, id, ...visibleArgs(c.user))) throw unavailablePost();
  return response({ ok: true });
}

// (user, user): an enabled administrator for anything shared beyond the author, or the enabled host of the post's club.
const reportAuthority = `((r.audience <> 'private' AND ${enabledAdmin}) OR (r.audience = 'club' AND EXISTS (SELECT 1 FROM clubs JOIN accounts owners ON owners.id = clubs.owner_id
  WHERE clubs.id = r.club_id AND clubs.owner_id = ? AND owners.disabled_at IS NULL AND owners.role IN ('host', 'admin'))))`;

async function report(c, id) {
  const reason = text((await c.body()).reason, 400);
  await c.rateLimit("report", c.user, 20, 3_600_000);
  const session = live(c);
  const result = await c.run(`INSERT INTO social_reports (id, post_id, reporter_id, reason, created_at) SELECT ?, ?, ?, ?, ? WHERE ${session.sql} AND ${postVisible()}
    AND NOT EXISTS (SELECT 1 FROM social_reports WHERE post_id = ? AND reporter_id = ? AND resolved_at IS NULL)`,
  crypto.randomUUID(), id, c.user, reason, c.now, ...session.args, id, ...visibleArgs(c.user), id, c.user);
  if (!result.meta.changes && !await c.first(`SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ? AND ${visible("p", "r")}`, id, ...visibleArgs(c.user))) {
    throw unavailablePost();
  }
  return response({ ok: true });
}

async function reports(c) {
  if (!["host", "admin"].includes(c.account.role)) throw new HTTPError(403, "Only hosts and administrators review reports.", "host_required");
  const rows = await c.all(`SELECT social_reports.id, social_reports.post_id AS postID, social_reports.reason, social_reports.created_at AS createdAt,
      ${personFields("reporters", "reporterProfiles", "reporter")}, ${personFields("authors", "authorProfiles", "author")},
      p.id AS postExists, p.kind, r.audience, r.club_id AS clubID, clubs.name AS clubName, p.body, p.is_spoiler AS isSpoiler, p.created_at AS postCreatedAt
    FROM social_reports JOIN social_posts p ON p.id = social_reports.post_id JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id)
    LEFT JOIN accounts reporters ON reporters.id = social_reports.reporter_id LEFT JOIN profiles reporterProfiles ON reporterProfiles.account_id = reporters.id
    JOIN accounts authors ON authors.id = p.author_id LEFT JOIN profiles authorProfiles ON authorProfiles.account_id = authors.id
    LEFT JOIN clubs ON clubs.id = r.club_id
    WHERE social_reports.resolved_at IS NULL AND ${reportAuthority} ORDER BY social_reports.created_at, social_reports.id LIMIT 100`, c.user, c.user);
  return response({ reports: rows.map((row) => ({
    id: row.id, postID: row.postID, reason: row.reason, createdAt: row.createdAt, reporter: row.reporterID ? personFrom(row, "reporter") : null,
    post: { id: row.postID, kind: row.kind, audience: row.audience, clubID: row.clubID, clubName: row.clubName ?? null, author: personFrom(row, "author"),
      body: row.body, isSpoiler: Boolean(row.isSpoiler), createdAt: row.postCreatedAt },
  })) });
}

async function resolveReport(c, id) {
  if (!["host", "admin"].includes(c.account.role)) throw new HTTPError(403, "Only hosts and administrators review reports.", "host_required");
  const input = await c.body();
  if (typeof input.removePost !== "boolean") throw new HTTPError(400, "Choose a resolution.");
  const session = live(c);
  const authorized = `EXISTS (SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = social_reports.post_id AND ${reportAuthority})`;
  const results = await c.batch([
    c.sql(`UPDATE social_reports SET resolved_at = ?, resolved_by = ?, resolution = ? WHERE id = ? AND resolved_at IS NULL AND ${session.sql} AND ${authorized}`,
      c.now, c.user, input.removePost ? "removed" : "kept", id, ...session.args, c.user, c.user),
    c.sql(`DELETE FROM social_posts WHERE ? AND id = (SELECT post_id FROM social_reports WHERE id = ? AND resolved_at = ? AND resolved_by = ?) AND ${session.sql}
      AND EXISTS (SELECT 1 FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = social_posts.id AND ${reportAuthority})`,
    Number(input.removePost), id, c.now, c.user, ...session.args, c.user, c.user),
  ]);
  if (!results[0].meta.changes) throw new HTTPError(404, "This report is unavailable.");
  return response({ ok: true });
}

async function postRoutes(c) {
  const [, section, id, action] = c.path;
  if (section === "feed" && c.path.length === 2 && c.method === "GET") return feed(c);
  if (section === "reports" && !id && c.method === "GET") return reports(c);
  if (section === "reports" && id && c.path.length === 3 && c.method === "POST") return resolveReport(c, id);
  if (section !== "posts") return null;
  if (!id && c.method === "POST") return createPost(c);
  if (!id || c.path.length > 4) return null;
  if (!action && c.method === "GET") return thread(c, id);
  if (!action && c.method === "PATCH") return editPost(c, id);
  if (!action && c.method === "DELETE") return deletePost(c, id);
  if (action === "comments" && c.method === "POST") return createComment(c, id);
  if (action === "reaction" && c.method === "PUT") return react(c, id);
  if (action === "report" && c.method === "POST") return report(c, id);
  return null;
}

async function meRoutes(c) {
  const [, section, id] = c.path;
  if (section === "profile" && c.path.length === 2) {
    if (c.method === "GET") return response(await profileRecord(c, c.user));
    if (c.method === "PATCH") return updateProfile(c);
    return null;
  }
  if (section === "follows" && c.path.length === 2 && c.method === "GET") return followLists(c);
  if (section === "followers" && id && c.path.length === 3) {
    if (c.method === "PUT") return approveFollower(c, id);
    if (c.method === "DELETE") {
      const results = await c.batch(unfollowStatements(c, id, c.user));
      if (!results[0].meta.changes) throw new HTTPError(404, "This person does not follow you.");
      return response({ ok: true });
    }
    return null;
  }
  if (section === "blocks" && c.path.length === 2 && c.method === "GET") {
    const rows = await c.all(`SELECT ${personFields("accounts", "profiles", "person")} FROM blocks JOIN accounts ON accounts.id = blocks.blocked_id
      LEFT JOIN profiles ON profiles.account_id = accounts.id WHERE blocks.account_id = ? ORDER BY accounts.name, accounts.id LIMIT 500`, c.user);
    return response({ blocked: rows.map((row) => personFrom(row, "person")) });
  }
  if (section === "shelf" && c.path.length <= 3) {
    if (!id && c.method === "GET") return shelfList(c, c.user, "1", []);
    if (c.method === "PUT") return putShelf(c, id ?? null);
    if (id && c.method === "DELETE") {
      const session = live(c);
      const result = await c.run(`DELETE FROM shelves WHERE account_id = ? AND book_id = ? AND ${session.sql}`, c.user, id, ...session.args);
      if (!result.meta.changes) throw new HTTPError(404, "This book is not on your shelf.");
      return response({ ok: true });
    }
  }
  return null;
}

async function profileRoutes(c, id) {
  const [, , section] = c.path;
  if (c.path.length === 2 && c.method === "GET") return response(await profileRecord(c, id));
  if (c.path.length !== 3) return null;
  if (section === "follow" && c.method === "POST") return follow(c, id);
  if (section === "follow" && c.method === "DELETE") {
    await c.batch(unfollowStatements(c, c.user, id));
    return response({ ok: true });
  }
  if (c.method !== "GET") return null;
  await profileRecord(c, id);
  if (section === "posts") {
    const { rows, next } = await fetchPosts(c, "p.root_id IS NULL AND p.author_id = ?", [id]);
    return response({ posts: await presentPosts(c, rows), before: next });
  }
  if (section === "shelf") {
    return shelfList(c, id, `(shelves.account_id = ? OR shelves.audience = 'instance'
      OR (shelves.audience = 'followers' AND EXISTS (SELECT 1 FROM follows WHERE follower_id = ? AND followee_id = shelves.account_id AND state = 'accepted')))`, [c.user, c.user]);
  }
  return null;
}

export async function socialRoutes(c) {
  const [root, second, third, fourth, fifth] = c.path;
  if (root === "me") return meRoutes(c);
  if (root === "profiles" && second) return profileRoutes(c, second);
  if (root === "people" && c.path.length === 1 && c.method === "GET") return people(c);
  if (root === "books") return bookRoutes(c);
  if (root === "social") return postRoutes(c);
  if (root === "clubs" && second && third === "reads" && fourth && fifth === "book" && c.path.length === 5) return readBook(c, second, fourth);
  return null;
}
