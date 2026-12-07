import { HTTPError, response, text } from "./http.mjs";
import { live } from "./social.mjs";
import { timeZone, zonedMonth, zonedYear } from "./zones.mjs";

const pageSize = 50;
const exportPage = 500;
const stale = () => new HTTPError(409, "Your sign-in changed while this request was running. Sign in again.", "credentials_changed");
const unavailable = () => new HTTPError(404, "This journal entry is unavailable.");
const unavailableRead = () => new HTTPError(404, "This club read is unavailable.");
const unavailableBook = () => new HTTPError(404, "This book is unavailable.", "book_unavailable");

// (reader, account): the account can currently see the read's club. Journal references to reads the author lost access to stay private and are shown as null.
const readVisible = (read, account) => `EXISTS (SELECT 1 FROM reads WHERE reads.id = ${read} AND
  (EXISTS (SELECT 1 FROM memberships WHERE club_id = reads.club_id AND account_id = ${account} AND state = 'active')
   OR EXISTS (SELECT 1 FROM accounts WHERE id = ${account} AND role = 'admin' AND disabled_at IS NULL)))`;
const fields = `j.id, j.entry_date AS entryDate, j.title, j.body, j.quote, j.quote_location AS quoteLocation, j.is_favorite AS isFavorite,
  j.created_at AS createdAt, j.updated_at AS updatedAt, books.id AS bookID, books.title AS bookTitle, books.author AS bookAuthor, books.isbn AS bookISBN,
  COALESCE(books.page_id, books.id) AS bookPageID, reads.id AS readID, reads.title AS readTitle, clubs.id AS readClubID, clubs.name AS readClubName`;
const joins = `FROM journal_entries j LEFT JOIN books ON books.id = j.book_id
  LEFT JOIN reads ON reads.id = j.read_id AND ${readVisible("j.read_id", "j.account_id")}
  LEFT JOIN clubs ON clubs.id = reads.club_id`;

const book = (row, prefix = "book") => row[`${prefix}ID`] ? { id: row[`${prefix}ID`], title: row[`${prefix}Title`], author: row[`${prefix}Author`] ?? null,
  isbn: row[`${prefix}ISBN`] ?? null, pageID: row[`${prefix}PageID`] } : null;

function entry(row) {
  return { id: row.id, entryDate: row.entryDate, title: row.title, body: row.body, quote: row.quote, quoteLocation: row.quoteLocation,
    isFavorite: Boolean(row.isFavorite), book: book(row),
    read: row.readID ? { id: row.readID, clubID: row.readClubID, clubName: row.readClubName, title: row.readTitle } : null,
    createdAt: row.createdAt, updatedAt: row.updatedAt };
}

function entryDate(value) {
  const match = typeof value === "string" ? /^(\d{4})-(\d{2})-(\d{2})$/u.exec(value) : null;
  const parsed = match && new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3])));
  if (!parsed || parsed.toISOString().slice(0, 10) !== value || Number(match[1]) < 1970) throw new HTTPError(400, "Choose a valid date for this entry.");
  return value;
}

function year(value) {
  const number = Number(value);
  if (!/^\d{4}$/u.test(value ?? "") || number < 1970) throw new HTTPError(400, "Choose a valid year.");
  return number;
}

const reference = (value, label) => {
  if (value === null) return null;
  if (typeof value !== "string" || value.length > 36) throw new HTTPError(400, `Choose a valid ${label}.`);
  return value;
};

// Fields are merged onto the current entry and written in full, so concurrent edits never leave an entry with neither text nor quote.
function merge(input, current = {}) {
  const pick = (key, read) => input[key] === undefined ? current[key] ?? null : read(input[key]);
  const values = {
    entryDate: input.entryDate === undefined && current.entryDate ? current.entryDate : entryDate(input.entryDate),
    title: pick("title", (value) => text(value, 120, false)),
    body: pick("body", (value) => text(value, 5000, false)),
    quote: pick("quote", (value) => text(value, 2000, false)),
    quoteLocation: pick("quoteLocation", (value) => text(value, 80, false)),
    bookID: pick("bookID", (value) => reference(value, "book")),
    readID: pick("readID", (value) => reference(value, "club read")),
  };
  if (input.isFavorite !== undefined && typeof input.isFavorite !== "boolean") throw new HTTPError(400, "Choose whether this entry is a favorite.");
  values.isFavorite = input.isFavorite ?? Boolean(current.isFavorite);
  if (values.body == null && values.quote == null) throw new HTTPError(400, "Write something or save a quote.");
  return values;
}

async function find(c, id) {
  const row = await c.first(`SELECT ${fields} ${joins} WHERE j.id = ? AND j.account_id = ?`, id, c.user);
  if (!row) throw unavailable();
  return row;
}

async function referencesFailure(c, values) {
  if (values.bookID && !await c.first("SELECT 1 FROM books WHERE id = ?", values.bookID)) return unavailableBook();
  if (values.readID && !await c.first(`SELECT 1 WHERE ${readVisible("?", "?")}`, values.readID, c.user, c.user)) return unavailableRead();
  return stale();
}

// (bookID, bookID, readID, readID, user, user) when references change; the read must be visible to the author at the time of writing.
const referenceGuard = `(? IS NULL OR EXISTS (SELECT 1 FROM books WHERE id = ?)) AND (? IS NULL OR ${readVisible("?", "?")})`;

async function create(c) {
  const values = merge(await c.body());
  const id = crypto.randomUUID();
  const session = live(c);
  const result = await c.run(`INSERT INTO journal_entries (id, account_id, entry_date, title, body, quote, quote_location, is_favorite, book_id, read_id, created_at, updated_at)
    SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${session.sql} AND ${referenceGuard}`,
  id, c.user, values.entryDate, values.title, values.body, values.quote, values.quoteLocation, Number(values.isFavorite), values.bookID, values.readID,
  c.now, c.now, ...session.args, values.bookID, values.bookID, values.readID, values.readID, c.user, c.user);
  if (!result.meta.changes) throw await referencesFailure(c, values);
  return response(entry(await find(c, id)), 201);
}

async function update(c, id) {
  const input = await c.body();
  const current = await c.first(`SELECT entry_date AS entryDate, title, body, quote, quote_location AS quoteLocation, is_favorite AS isFavorite,
    book_id AS bookID, read_id AS readID FROM journal_entries WHERE id = ? AND account_id = ?`, id, c.user);
  if (!current) throw unavailable();
  const values = merge(input, current);
  const checkedBook = input.bookID === undefined ? null : values.bookID;
  const checkedRead = input.readID === undefined ? null : values.readID;
  const session = live(c);
  const result = await c.run(`UPDATE journal_entries SET entry_date = ?, title = ?, body = ?, quote = ?, quote_location = ?, is_favorite = ?, book_id = ?, read_id = ?,
    updated_at = ? WHERE id = ? AND account_id = ? AND ${session.sql} AND ${referenceGuard}`,
  values.entryDate, values.title, values.body, values.quote, values.quoteLocation, Number(values.isFavorite), values.bookID, values.readID, c.now,
  id, c.user, ...session.args, checkedBook, checkedBook, checkedRead, checkedRead, c.user, c.user);
  if (!result.meta.changes) {
    if (!await c.first("SELECT 1 FROM journal_entries WHERE id = ? AND account_id = ?", id, c.user)) throw unavailable();
    throw await referencesFailure(c, { bookID: checkedBook, readID: checkedRead });
  }
  return response(entry(await find(c, id)));
}

function journalCursor(c) {
  const value = c.url.searchParams.get("before");
  if (value == null || value === "") return ["9999-12-32", Number.MAX_SAFE_INTEGER, ""];
  const match = /^(\d{4}-\d{2}-\d{2})\.(\d{1,16})\.([a-f0-9-]{36})$/u.exec(value);
  if (!match || !Number.isSafeInteger(Number(match[2]))) throw new HTTPError(400, "The page cursor is invalid.", "invalid_cursor");
  return [match[1], Number(match[2]), match[3]];
}

async function list(c) {
  const params = c.url.searchParams;
  const conditions = ["j.account_id = ?", "(j.entry_date, j.created_at, j.id) < (?, ?, ?)"];
  const args = [c.user, ...journalCursor(c)];
  if (params.get("year") != null) {
    const value = year(params.get("year"));
    conditions.push("j.entry_date >= ? AND j.entry_date < ?");
    args.push(`${value}-01-01`, `${value + 1}-01-01`);
  }
  if (params.get("bookID")) {
    conditions.push("j.book_id = ?");
    args.push(reference(params.get("bookID"), "book"));
  }
  if (params.get("favorites") === "true") conditions.push("j.is_favorite = 1");
  const rows = await c.all(`SELECT ${fields} ${joins} WHERE ${conditions.join(" AND ")}
    ORDER BY j.entry_date DESC, j.created_at DESC, j.id DESC LIMIT ${pageSize + 1}`, ...args);
  const more = rows.length > pageSize;
  if (more) rows.pop();
  const last = rows.at(-1);
  return response({ entries: rows.map(entry), before: more ? `${last.entryDate}.${last.createdAt}.${last.id}` : null });
}

const goalFields = "year, target_books AS targetBooks, updated_at AS updatedAt";

// Streams every entry page by page so a long journal exports completely without holding it in memory.
async function exportJournal(c) {
  const encoder = new TextEncoder();
  const goals = await c.all(`SELECT ${goalFields} FROM reading_goals WHERE account_id = ? ORDER BY year`, c.user);
  let after = ["", -1, ""];
  let written = 0;
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(encoder.encode(`{"format":"enve-book-club-journal","version":1,"exportedAt":${c.now},"goals":${JSON.stringify(goals)},"entries":[`));
    },
    async pull(controller) {
      const rows = await c.all(`SELECT ${fields} ${joins} WHERE j.account_id = ? AND (j.entry_date, j.created_at, j.id) > (?, ?, ?)
        ORDER BY j.entry_date, j.created_at, j.id LIMIT ${exportPage}`, c.user, ...after);
      if (!rows.length) {
        controller.enqueue(encoder.encode("]}\n"));
        controller.close();
        return;
      }
      controller.enqueue(encoder.encode(rows.map((row) => (written++ ? "," : "") + JSON.stringify(entry(row))).join("")));
      const last = rows.at(-1);
      after = [last.entryDate, last.createdAt, last.id];
    },
  });
  return new Response(body, { status: 200, headers: { "Content-Type": "application/json; charset=utf-8",
    "Content-Disposition": 'attachment; filename="journal.json"', "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" } });
}

async function goals(c, value) {
  const session = live(c);
  if (value == null) {
    if (c.method !== "GET") return null;
    return response({ goals: await c.all(`SELECT ${goalFields} FROM reading_goals WHERE account_id = ? ORDER BY year DESC`, c.user) });
  }
  const goalYear = year(value);
  if (c.method === "DELETE") {
    const result = await c.run(`DELETE FROM reading_goals WHERE account_id = ? AND year = ? AND ${session.sql}`, c.user, goalYear, ...session.args);
    if (!result.meta.changes) throw new HTTPError(404, "There is no goal for that year.");
    return response({ ok: true });
  }
  if (c.method !== "PUT") return null;
  const { targetBooks } = await c.body();
  if (!Number.isInteger(targetBooks) || targetBooks < 1 || targetBooks > 1000) throw new HTTPError(400, "Choose a goal of 1 to 1,000 books.");
  const result = await c.run(`INSERT INTO reading_goals (account_id, year, target_books, updated_at) SELECT ?, ?, ?, ? WHERE ${session.sql}
    ON CONFLICT(account_id, year) DO UPDATE SET target_books = excluded.target_books, updated_at = excluded.updated_at`,
  c.user, goalYear, targetBooks, c.now, ...session.args);
  if (!result.meta.changes) throw stale();
  return response({ year: goalYear, targetBooks, updatedAt: c.now });
}

async function yearReview(c, value) {
  const reviewYear = year(value);
  const zone = timeZone(c.url.searchParams.get("timeZone") ?? "UTC");
  const [start, end] = zonedYear(reviewYear, zone);
  const [from, to] = [`${reviewYear}-01-01`, `${reviewYear + 1}-01-01`];
  const finishedAt = "COALESCE(shelves.finished_at, shelves.updated_at)";
  const [goal, finished, journal, months, quotes] = await c.batch([
    c.sql("SELECT target_books AS targetBooks FROM reading_goals WHERE account_id = ? AND year = ?", c.user, reviewYear),
    c.sql(`SELECT ${finishedAt} AS finishedAt, books.id AS bookID, books.title AS bookTitle, books.author AS bookAuthor, books.isbn AS bookISBN,
      COALESCE(books.page_id, books.id) AS bookPageID FROM shelves JOIN books ON books.id = shelves.book_id
      WHERE shelves.account_id = ? AND shelves.status = 'finished' AND ${finishedAt} >= ? AND ${finishedAt} < ? ORDER BY finishedAt, books.id`, c.user, start, end),
    c.sql(`SELECT count(*) AS entries, count(quote) AS quotes, sum(is_favorite) AS favorites, count(DISTINCT book_id) AS books
      FROM journal_entries WHERE account_id = ? AND entry_date >= ? AND entry_date < ?`, c.user, from, to),
    c.sql(`SELECT CAST(substr(entry_date, 6, 2) AS INTEGER) AS month, count(*) AS count FROM journal_entries
      WHERE account_id = ? AND entry_date >= ? AND entry_date < ? GROUP BY month`, c.user, from, to),
    c.sql(`SELECT j.id AS entryID, j.entry_date AS entryDate, j.quote, j.quote_location AS quoteLocation, books.id AS bookID, books.title AS bookTitle,
      books.author AS bookAuthor, books.isbn AS bookISBN, COALESCE(books.page_id, books.id) AS bookPageID
      FROM journal_entries j LEFT JOIN books ON books.id = j.book_id WHERE j.account_id = ? AND j.quote IS NOT NULL AND j.entry_date >= ? AND j.entry_date < ?
      ORDER BY j.is_favorite DESC, j.entry_date DESC, j.created_at DESC LIMIT 10`, c.user, from, to),
  ]);
  const calendar = Array.from({ length: 12 }, (_, index) => ({ month: index + 1, finished: 0, entries: 0 }));
  for (const row of finished.results) calendar[zonedMonth(row.finishedAt, zone) - 1].finished++;
  for (const { month, count } of months.results) calendar[month - 1].entries = count;
  const counts = journal.results[0];
  return response({
    year: reviewYear, timeZone: zone, goal: goal.results[0] ?? null,
    finished: { count: finished.results.length, books: finished.results.slice(0, 200).map((row) => ({ book: book(row), finishedAt: row.finishedAt })) },
    journal: { entries: counts.entries, quotes: counts.quotes, favorites: counts.favorites ?? 0, books: counts.books },
    months: calendar,
    favoriteQuotes: quotes.results.map((row) => ({ entryID: row.entryID, entryDate: row.entryDate, quote: row.quote, quoteLocation: row.quoteLocation, book: book(row) })),
  });
}

// Every route is keyed to the caller: no administrator path reads another account's journal, goals or review.
export async function journalRoutes(c) {
  const [root, section, id] = c.path;
  if (root !== "me") return null;
  if (section === "goals" && c.path.length <= 3) return goals(c, id);
  if (section === "year-review" && id && c.path.length === 3 && c.method === "GET") return yearReview(c, id);
  if (section !== "journal" || c.path.length > 3) return null;
  if (!id && c.method === "GET") return list(c);
  if (!id && c.method === "POST") return create(c);
  if (id === "export" && c.method === "GET") return exportJournal(c);
  if (!id) return null;
  if (c.method === "GET") return response(entry(await find(c, id)));
  if (c.method === "PATCH") return update(c, id);
  if (c.method === "DELETE") {
    const session = live(c);
    const result = await c.run(`DELETE FROM journal_entries WHERE id = ? AND account_id = ? AND ${session.sql}`, id, c.user, ...session.args);
    if (!result.meta.changes) throw await c.first("SELECT 1 FROM journal_entries WHERE id = ? AND account_id = ?", id, c.user) ? stale() : unavailable();
    return response({ ok: true });
  }
  return null;
}
