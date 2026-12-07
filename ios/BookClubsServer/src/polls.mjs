import { date, HTTPError, passFilter, response, text } from "./http.mjs";
import { asManager, asMember, visibleAccount } from "./community.mjs";
import { notifyClub } from "./notifications.mjs";
import { clubAccess, manages } from "./permissions.mjs";
import { queueStatement } from "./together.mjs";

// (nomination column): polled, won or queued — its title and author are what people chose.
const nominationLocked = (column) => `(EXISTS (SELECT 1 FROM poll_options WHERE nomination_id = ${column})
  OR EXISTS (SELECT 1 FROM polls WHERE winner_id = ${column}) OR EXISTS (SELECT 1 FROM read_queue WHERE nomination_id = ${column}))`;
const unavailableNomination = () => new HTTPError(404, "This nomination is unavailable.");
const lockedNomination = () => new HTTPError(409, "This book is already part of a poll or the reading queue.", "nomination_locked");
const duplicateNomination = () => new HTTPError(409, "This book has already been nominated.", "duplicate_nomination");
const reasonOf = (value) => text(value, 500, false);

async function nextUp(c, club) {
  const [membership, nominations, polls, options, votes, queue] = await c.batch([
    c.sql(`SELECT ${manages} AS manager WHERE ${clubAccess}`, club, c.user, c.user, club, c.user, c.user),
    // The reason follows blocks and disablement; the title stays a ballot option.
    c.sql(`SELECT nominations.id, nominations.name, author, nominations.account_id AS accountID,
      COALESCE(memberships.display_name, accounts.name) AS memberName, nominations.created_at AS createdAt,
      CASE WHEN ${visibleAccount("nominations.account_id")} THEN nominations.reason END AS reason, nominations.edited_at AS editedAt,
      nominations.account_id IS ? AS isMine, ${nominationLocked("nominations.id")} AS locked
      FROM nominations LEFT JOIN accounts ON accounts.id = nominations.account_id
      LEFT JOIN memberships ON memberships.club_id = nominations.club_id AND memberships.account_id = nominations.account_id
      WHERE nominations.club_id = ? ORDER BY nominations.created_at DESC, nominations.id DESC`, c.user, c.user, c.user, club),
    c.sql(`SELECT id, name, created_at AS createdAt, closes_at AS closesAt, closed_at AS closedAt, winner_id AS winnerID,
      started_read_id AS startedReadID FROM polls WHERE club_id = ? ORDER BY created_at DESC, id DESC`, club),
    c.sql(`SELECT poll_id AS pollID, nomination_id AS nominationID FROM poll_options JOIN polls ON polls.id = poll_id WHERE club_id = ?`, club),
    c.sql(`SELECT poll_id AS pollID, nomination_id AS nominationID, votes.account_id AS accountID,
      COALESCE(memberships.display_name, accounts.name) AS memberName
      FROM votes JOIN polls ON polls.id = poll_id JOIN accounts ON accounts.id = votes.account_id
      LEFT JOIN memberships ON memberships.club_id = polls.club_id AND memberships.account_id = votes.account_id
      WHERE polls.club_id = ?`, club),
    queueStatement(c, club),
  ]);
  if (!membership.results.length) throw new HTTPError(404, "This club is unavailable.");
  const byPoll = (rows) => {
    const grouped = new Map();
    for (const { pollID, ...row } of rows) {
      if (!grouped.has(pollID)) grouped.set(pollID, []);
      grouped.get(pollID).push(row);
    }
    return grouped;
  };
  const choices = byPoll(options.results);
  const ballots = byPoll(votes.results);
  return response({ nominations: nominations.results.map((nomination) => ({ ...nomination, isMine: Boolean(nomination.isMine), locked: Boolean(nomination.locked) })),
    polls: polls.results.map((poll) => ({ ...poll,
      optionIDs: (choices.get(poll.id) ?? []).map(({ nominationID }) => nominationID), votes: ballots.get(poll.id) ?? [],
    })),
    queue: queue.results.map(({ pollID, ...entry }, position) => ({ ...entry, pollID, source: pollID ? "poll" : "nomination", position })),
    canManage: Boolean(membership.results[0].manager) });
}

async function createPoll(c, club) {
  await c.requireMembership(club, true);
  const input = await c.body();
  const name = text(input.name, 100);
  const closes = date(input.closesAt);
  passFilter(c.env, name);
  if (!Array.isArray(input.optionIDs) || input.optionIDs.length < 2 || input.optionIDs.length > 12 ||
    input.optionIDs.some((value) => typeof value !== "string" || value.length !== 36) || new Set(input.optionIDs).size !== input.optionIDs.length) {
    throw new HTTPError(400, "Choose between 2 and 12 different nominations.");
  }
  if (closes != null && closes <= c.now) throw new HTTPError(400, "Choose a closing date in the future.");
  const placeholders = input.optionIDs.map(() => "?").join(",");
  const nominated = await c.first(`SELECT count(*) AS count FROM nominations WHERE club_id = ? AND id IN (${placeholders})`, club, ...input.optionIDs);
  if (nominated.count !== input.optionIDs.length) throw new HTTPError(400, "Choose nominations from this club.");
  const id = crypto.randomUUID();
  const authority = asManager(c, club);
  // Re-counted inside the write so a concurrent removal is a 409, not a poll_options foreign-key failure.
  const optionsExist = `(SELECT count(*) FROM nominations WHERE club_id = ? AND id IN (${placeholders})) = ?`;
  const results = await c.batch([
    c.sql(`INSERT INTO polls (id, club_id, name, created_at, closes_at) SELECT ?, ?, ?, ?, ? WHERE ${authority.sql}
      AND NOT EXISTS (SELECT 1 FROM polls WHERE club_id = ? AND closed_at IS NULL) AND ${optionsExist}`,
    id, club, name, c.now, closes, ...authority.args, club, club, ...input.optionIDs, input.optionIDs.length),
    ...input.optionIDs.map((nomination) => c.sql("INSERT INTO poll_options SELECT ?, ? WHERE EXISTS (SELECT 1 FROM polls WHERE id = ?)", id, nomination, id)),
    notifyClub(c, { kind: "club_poll", clubID: club, subjectKey: `poll:${id}`, guard: { sql: "EXISTS (SELECT 1 FROM polls WHERE id = ?)", args: [id] } }),
  ]);
  if (!results[0].meta.changes) {
    if (!await c.first(`SELECT 1 WHERE ${authority.sql}`, ...authority.args)) throw new HTTPError(403, "Only the host can do that.", "host_required");
    if (!await c.first(`SELECT 1 WHERE ${optionsExist}`, club, ...input.optionIDs, input.optionIDs.length)) {
      throw new HTTPError(409, "A nomination was removed. Refresh and choose again.", "nominations_changed");
    }
    throw new HTTPError(409, "Close the current poll before starting another.");
  }
  return response({ id }, 201);
}

async function vote(c, club, id) {
  await c.requireMembership(club, "member");
  const nomination = text((await c.body()).nominationID, 36);
  const authority = asMember(c, club);
  const result = await c.run(`INSERT INTO votes (poll_id, nomination_id, account_id)
    SELECT ?, ?, ? FROM polls JOIN poll_options ON poll_options.poll_id = polls.id WHERE polls.id = ? AND club_id = ?
    AND nomination_id = ? AND closed_at IS NULL AND (closes_at IS NULL OR closes_at > ?) AND ${authority.sql}
    ON CONFLICT(poll_id, account_id) DO UPDATE SET nomination_id = excluded.nomination_id`, id, nomination, c.user, id, club, nomination, c.now, ...authority.args);
  if (!result.meta.changes) throw new HTTPError(409, "This poll or option is unavailable.");
  return response({ ok: true });
}

async function closePoll(c, club, id) {
  await c.requireMembership(club, true);
  const preferred = text((await c.body()).winnerID, 36, false);
  const results = await c.all(`SELECT poll_options.nomination_id AS id, count(votes.account_id) AS votes
    FROM poll_options JOIN polls ON polls.id = poll_options.poll_id LEFT JOIN votes ON votes.poll_id = polls.id
    AND votes.nomination_id = poll_options.nomination_id WHERE polls.id = ? AND club_id = ? AND closed_at IS NULL
    GROUP BY poll_options.nomination_id ORDER BY votes DESC, poll_options.nomination_id`, id, club);
  if (!results.length) throw new HTTPError(404, "This poll is unavailable.");
  const tied = results.filter((result) => result.votes === results[0].votes);
  const winner = tied.length === 1 ? tied[0].id : preferred;
  if (!tied.some((option) => option.id === winner)) throw new HTTPError(409, "Choose one of the tied books.");
  const authority = asManager(c, club);
  const updated = await c.batch([
    c.sql(`UPDATE polls SET closed_at = ?, winner_id = ? WHERE id = ? AND club_id = ? AND closed_at IS NULL AND ${authority.sql}
      AND NOT EXISTS (SELECT 1 FROM poll_options po WHERE po.poll_id = polls.id AND
        (SELECT count(*) FROM votes WHERE poll_id = polls.id AND nomination_id = po.nomination_id) >
        (SELECT count(*) FROM votes WHERE poll_id = polls.id AND nomination_id = ?))`, c.now, winner, id, club, ...authority.args, winner),
    c.sql(`INSERT INTO activity SELECT ?, ?, ?, 'pollClosed', name, ? FROM polls WHERE id = ? AND closed_at = ? AND winner_id = ? AND ${authority.sql}`,
      crypto.randomUUID(), club, c.user, c.now, id, c.now, winner, ...authority.args),
  ]);
  if (!updated[0].meta.changes) throw new HTTPError(409, "The poll changed. Refresh and try again.");
  return response({ ok: true });
}

const nominationRecord = (c, club, id) => c.first(`SELECT account_id AS accountID, name, author, reason, ${nominationLocked("nominations.id")} AS locked
  FROM nominations WHERE id = ? AND club_id = ?`, id, club);

async function editNomination(c, club, id) {
  await c.requireMembership(club, "member");
  const input = await c.body();
  const current = await nominationRecord(c, club, id);
  if (!current) throw unavailableNomination();
  if (current.accountID !== c.user) throw new HTTPError(403, "Only the person who nominated this book can edit it.", "author_required");
  if (input.name === undefined && input.author === undefined && input.reason === undefined) throw new HTTPError(400, "Choose a change to make.");
  const name = input.name === undefined ? current.name : text(input.name, 160);
  const author = input.author === undefined ? current.author : text(input.author, 120, false);
  const reason = input.reason === undefined ? current.reason : reasonOf(input.reason);
  passFilter(c.env, name, author, reason);
  const renamed = name !== current.name || author !== current.author;
  if (renamed && current.locked) throw lockedNomination();
  const authority = asMember(c, club);
  const duplicate = "EXISTS (SELECT 1 FROM nominations AS other WHERE other.club_id = ? AND other.id <> ? AND other.name = ? COLLATE NOCASE AND other.author IS ? COLLATE NOCASE)";
  const result = await c.run(`UPDATE nominations SET name = ?, author = ?, reason = ?, edited_at = ?
    WHERE id = ? AND club_id = ? AND account_id = ? AND name = ? AND author IS ? AND ${authority.sql}
    AND (? = 0 OR (NOT ${nominationLocked("nominations.id")} AND NOT ${duplicate}))`,
  name, author, reason, c.now, id, club, c.user, current.name, current.author, ...authority.args, Number(renamed), club, id, name, author);
  if (!result.meta.changes) {
    if (renamed && await c.first(`SELECT 1 WHERE ${duplicate}`, club, id, name, author)) throw duplicateNomination();
    const latest = await nominationRecord(c, club, id);
    if (!latest) throw unavailableNomination();
    if (renamed && latest.locked) throw lockedNomination();
    throw new HTTPError(409, "The club changed. Refresh and try again.");
  }
  return response({ ok: true });
}

async function removeNomination(c, club, id) {
  const { manager } = await c.requireMembership(club);
  const current = await nominationRecord(c, club, id);
  if (!current) throw unavailableNomination();
  if (current.accountID !== c.user && !manager) throw new HTTPError(403, "Only the person who nominated this book or the host can remove it.", "author_required");
  if (current.locked) throw lockedNomination();
  const author = asMember(c, club);
  const host = asManager(c, club);
  const result = await c.run(`DELETE FROM nominations WHERE id = ? AND club_id = ? AND NOT ${nominationLocked("nominations.id")}
    AND ((account_id = ? AND ${author.sql}) OR (${host.sql}))`, id, club, c.user, ...author.args, ...host.args);
  if (!result.meta.changes) {
    const latest = await nominationRecord(c, club, id);
    if (latest?.locked) throw lockedNomination();
    if (!latest) throw unavailableNomination();
    throw new HTTPError(409, "The club changed. Refresh and try again.");
  }
  return response({ ok: true });
}

export async function pollRoutes(c) {
  const [root, club, section, id, action] = c.path;
  if (root !== "clubs" || !club || c.path.length > 5) return null;
  if (section === "next" && !id && c.method === "GET") return nextUp(c, club);
  if (section === "nominations" && !id && c.method === "POST") {
    await c.requireMembership(club, "member");
    const input = await c.body();
    const name = text(input.name, 160);
    const author = text(input.author, 120, false);
    const reason = reasonOf(input.reason);
    passFilter(c.env, name, author, reason);
    const newID = crypto.randomUUID();
    const authority = asMember(c, club);
    const result = await c.run(`INSERT INTO nominations (id, club_id, name, author, account_id, created_at, reason) SELECT ?, ?, ?, ?, ?, ?, ? WHERE ${authority.sql}
      AND NOT EXISTS (SELECT 1 FROM nominations WHERE club_id = ? AND name = ? COLLATE NOCASE AND author IS ? COLLATE NOCASE)`,
      newID, club, name, author, c.user, c.now, reason, ...authority.args, club, name, author);
    if (!result.meta.changes) throw new HTTPError(409, "This book has already been nominated, or your membership changed.");
    return response({ id: newID }, 201);
  }
  if (section === "nominations" && id && !action && c.method === "PATCH") return editNomination(c, club, id);
  if (section === "nominations" && id && !action && c.method === "DELETE") return removeNomination(c, club, id);
  if (section !== "polls") return null;
  if (!id && c.method === "POST") return createPoll(c, club);
  if (id && action === "vote" && c.method === "PUT") return vote(c, club, id);
  if (id && action === "close" && c.method === "POST") return closePoll(c, club, id);
  return null;
}
