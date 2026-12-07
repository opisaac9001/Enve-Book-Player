import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdtemp, readFile, readdir, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { DatabaseSync } from "node:sqlite";
import { openDatabase } from "../src/homelab/sqlite.mjs";
import { clubRoutes } from "../src/clubs.mjs";
import { communityRoutes } from "../src/community.mjs";
import { pollRoutes } from "../src/polls.mjs";
import { togetherRoutes } from "../src/together.mjs";
import { startLab } from "./fixtures/reader-lab.mjs";

const cfi = "epubcfi(/6/4!/4/2/10,/1:0,/1:42)";
const minute = 60_000;

async function setting(t) {
  const lab = await startLab();
  t.after(lab.stop);
  const host = await lab.account("Host", { host: true });
  const [ada, ben, cara, outsider] = await Promise.all(["Ada", "Ben", "Cara", "Outsider"].map((name) => lab.account(name)));
  const db = new DatabaseSync(lab.database);
  t.after(() => db.close());
  return { lab, host, ada, ben, cara, outsider, db };
}

// A request that already passed the route's membership check; by default its session was revoked since, so only the SQL authority can stop it.
function revoked(DB, routes, user, { method, path, body, now = Date.now(), tokenHash = "0".repeat(64), beforeBatch = () => {} }) {
  return routes({ method, path, env: { DB }, user, account: { role: "host" }, tokenHash, now,
    url: new URL("http://club.invalid/v1/" + path.join("/")), requireMembership: async () => ({ manager: true, member: true }), body: async () => body,
    rateLimit: async () => {}, sql: (query, ...args) => DB.prepare(query).bind(...args),
    batch: (statements) => { beforeBatch(); return DB.batch(statements); },
    first(query, ...args) { return this.sql(query, ...args).first(); }, run(query, ...args) { return this.sql(query, ...args).run(); },
    async all(query, ...args) { return (await this.sql(query, ...args).all()).results; } });
}
const sessionHash = (token) => createHash("sha256").update(token).digest("hex");

async function plainClub(lab, host, members, checkpoints = [{ label: "Part 1" }, { label: "Part 2" }]) {
  const { id } = await host.request("clubs", "POST", { name: "Plain Readers", read: { title: "Plain Book", author: "An Author", checkpoints } }, 201);
  const club = "clubs/" + id;
  const readID = (await host.request(club, "GET", undefined, 200)).reads[0].id;
  const read = club + "/reads/" + readID;
  for (const member of members) await lab.join(member, host, club);
  const steps = (await host.request(read, "GET", undefined, 200)).checkpoints.map(({ id: step }) => step);
  return { id, club, readID, read, steps };
}

test("passage conversations anchor to the current copy, stay behind spoiler gates and never point into a replacement", async (t) => {
  const { lab, host, ada, ben, outsider } = await setting(t);
  assert.ok((await lab.anonymous("discovery", "GET", undefined, 200)).features.includes("passage-moments"));
  const { club, read, copy } = await lab.clubWithCopy(host, "epub");
  await lab.join(ada, host, club);
  await lab.join(ben, host, club);
  const steps = (await host.request(read, "GET", undefined, 200)).checkpoints.map(({ id }) => id);
  const moments = read + "/moments";
  const passage = { copyID: copy.id, fileIndex: 0, locator: cfi };
  const anchored = { kind: "quote", body: "This line stopped me.", quote: "The lantern swung once.", passage };

  for (const [change, status, code] of [
    [{ quote: undefined }, 400, "quote_required"], [{ quote: "  " }, 400, "quote_required"],
    [{ passage: { ...passage, locator: "epubcfi(/6/4 <b>)" } }, 400, "invalid_passage"],
    [{ passage: { ...passage, locator: "<p>raw html</p>" } }, 400, "invalid_passage"],
    [{ passage: { ...passage, locator: "epubcfi(" + "/2".repeat(1100) + ")" } }, 400, "invalid_passage"],
    [{ passage: { ...passage, fileIndex: 1 } }, 400, "invalid_passage"], [{ passage: { ...passage, fileIndex: -1 } }, 400, "invalid_passage"],
    [{ passage: { ...passage, fileIndex: "0" } }, 400, "invalid_passage"], [{ passage: [passage] }, 400, "invalid_passage"],
    [{ passage: { ...passage, copyID: crypto.randomUUID() } }, 409, "copy_changed"],
  ]) {
    const refused = await ada.request(moments, "POST", { ...anchored, ...change }, status);
    assert.equal(refused.code, code, JSON.stringify(change));
  }
  await outsider.request(moments, "POST", anchored, 404);

  const { id: open } = await ada.request(moments, "POST", anchored, 201);
  const { id: spoiler } = await ada.request(moments, "POST", { ...anchored, quote: "The ending line.", isSpoiler: true, checkpointID: steps[1] }, 201);
  const { id: guess } = await ada.request(moments, "POST", { ...anchored, kind: "prediction", quote: "A guess.", checkpointID: steps[1] }, 201);
  const { id: plain } = await ada.request(moments, "POST", { kind: "thought", body: "No anchor here." }, 201);
  const refusedReply = await ben.request(moments, "POST", { body: "Agreed", parentID: open, passage }, 400);
  assert.equal(refusedReply.code, "invalid_passage");
  const { id: reply } = await ben.request(moments, "POST", { body: "Agreed", parentID: open }, 201);

  const listed = (await ben.request(moments, "GET", undefined, 200));
  const byID = Object.fromEntries(listed.moments.map((moment) => [moment.id, moment]));
  assert.deepEqual(byID[open].passage, { ...passage, current: true });
  assert.equal(byID[plain].passage, null);
  assert.equal(listed.replies[open][0].id, reply);
  assert.equal(listed.replies[open][0].passage, null, "replies never carry an anchor of their own");
  for (const hidden of [spoiler, guess]) {
    assert.equal(byID[hidden].concealed, true);
    assert.equal(byID[hidden].passage, null, "a concealed moment hides where it is in the book");
  }
  // Authors always see their own anchors; managers have no bypass for predictions, spoilers only open on an explicit reveal.
  assert.deepEqual((await ada.request(moments + "/" + guess, "GET", undefined, 200)).passage, { ...passage, current: true });
  assert.equal((await host.request(moments + "/" + guess + "?reveal=true", "GET", undefined, 200)).passage, null);
  assert.equal((await lab.admin.request(moments + "/" + guess + "?reveal=true", "GET", undefined, 200)).passage, null);
  assert.deepEqual((await ben.request(moments + "/" + spoiler + "?reveal=true", "GET", undefined, 200)).passage, { ...passage, current: true });

  const markers = async (account, query = "") => (await account.request(moments + "?passages=current" + query, "GET", undefined, 200)).moments.map(({ id }) => id);
  assert.deepEqual(await markers(ben), [open], "only anchors the viewer can already read mark a chapter");
  assert.deepEqual((await markers(ben, "&reveal=true")).sort(), [open, spoiler].sort());
  assert.deepEqual((await markers(ada)).sort(), [open, spoiler, guess].sort());
  assert.deepEqual(await markers(ben, "&fileIndex=0"), [open]);
  assert.deepEqual(await markers(ben, "&fileIndex=3"), []);
  await ben.request(moments + "?fileIndex=0", "GET", undefined, 400);
  await ben.request(moments + "?passages=all", "GET", undefined, 400);
  await ben.request(read + "/checkpoints/" + steps[1] + "/complete", "PUT", {}, 200);
  assert.deepEqual((await markers(ben)).sort(), [open, spoiler, guess].sort(), "checking in opens the spoiler and the prediction for that reader");
  assert.equal((await markers(host)).includes(guess), false);

  // Blocks hide the anchored conversation both ways, like any other moment.
  await ben.request("blocks/" + ada.id, "PUT", undefined, 200);
  assert.deepEqual(await markers(ben), []);
  await ben.request("blocks/" + ada.id, "DELETE", undefined, 200);

  // Edits never move the anchor.
  await ada.request(moments + "/" + open, "PATCH", { body: "Edited", quote: "The lantern swung once.", passage: { ...passage, locator: "epubcfi(/6/2!/4)" } }, 200);
  assert.equal((await ben.request(moments + "/" + open, "GET", undefined, 200)).passage.locator, cfi);

  // A replaced copy keeps the conversation but drops the place, so nothing navigates the new edition.
  const replacement = await lab.importCopy(host, club, read, "pdf");
  const stale = await ben.request(moments + "/" + open, "GET", undefined, 200);
  assert.deepEqual(stale.passage, { copyID: copy.id, fileIndex: null, locator: null, current: false });
  assert.equal(stale.quote, "The lantern swung once.");
  assert.deepEqual(await markers(ada), []);
  assert.equal((await ada.request(moments, "POST", anchored, 409)).code, "copy_changed");
  assert.equal((await ada.request(moments, "POST", { ...anchored, passage: { ...passage, copyID: replacement.id } }, 400)).code, "invalid_passage");
});

test("the reading map shows only check-ins and opted-in, rounded progress of visible members", async (t) => {
  const { lab, host, ada, ben, cara, outsider, db } = await setting(t);
  const due = Date.now() + 3 * 86_400_000;
  const { club, read, steps } = await plainClub(lab, host, [ada, ben, cara], [{ label: "Part 1" }, { label: "Part 2", dueAt: due }]);
  const { id: event } = await host.request(club + "/events", "POST", { title: "Chat", startsAt: Date.now() + 86_400_000, durationMinutes: 60 }, 201);
  await ada.request(read + "/checkpoints/" + steps[0] + "/complete", "PUT", {}, 200);
  const { epoch } = await ada.request(read + "/sharing", "PUT", { enabled: true, presence: true }, 200);
  await ada.request(read + "/progress", "PUT", { fraction: 0.4567, observedAt: Date.now(), epoch, active: true }, 200);
  await ben.request(read + "/checkpoints/" + steps[1] + "/complete", "PUT", {}, 200);

  const map = await cara.request(read + "/map", "GET", undefined, 200);
  const readers = Object.fromEntries(map.readers.map((reader) => [reader.name, reader]));
  assert.deepEqual(readers.Ada, { accountID: ada.id, name: "Ada", checkpointID: steps[0], fraction: 0.46, isMe: false });
  assert.deepEqual(readers.Ben, { accountID: ben.id, name: "Ben", checkpointID: steps[1], fraction: null, isMe: false });
  assert.deepEqual(readers.Cara, { accountID: cara.id, name: "Cara", checkpointID: null, fraction: null, isMe: true });
  assert.deepEqual(map.checkpoints.map(({ reachedCount }) => reachedCount), [2, 1]);
  assert.equal(map.readerCount, 4);
  assert.equal(map.truncated, false);
  assert.deepEqual(map.viewer, { checkpointID: null, sharing: false });
  assert.deepEqual(map.upcoming.map(({ kind, at }) => [kind, at]), [["session", (await cara.request(club + "/events/" + event, "GET", undefined, 200)).startsAt], ["checkpoint", due]]);
  const serialized = JSON.stringify(map);
  for (const leak of ["observedAt", "activeUntil", "completedAt", "locator", "epoch", "presence"]) assert.equal(serialized.includes(leak), false, leak);

  // Blocks hide a reader both ways and from the counts; administrators read without joining; outsiders get nothing.
  await cara.request("blocks/" + ada.id, "PUT", undefined, 200);
  const blocked = await cara.request(read + "/map", "GET", undefined, 200);
  assert.equal(blocked.readers.some(({ accountID }) => accountID === ada.id), false);
  assert.deepEqual(blocked.checkpoints.map(({ reachedCount }) => reachedCount), [1, 1]);
  assert.equal((await ada.request(read + "/map", "GET", undefined, 200)).readers.some(({ accountID }) => accountID === cara.id), false);
  assert.equal((await lab.admin.request(read + "/map", "GET", undefined, 200)).readerCount, 4);
  await outsider.request(read + "/map", "GET", undefined, 404);
  await cara.request(club + "/reads/" + crypto.randomUUID() + "/map", "GET", undefined, 404);

  // Turning sharing off withdraws the fraction; leaving or disablement removes the reader entirely.
  await ada.request(read + "/sharing", "PUT", { enabled: false, presence: false }, 200);
  assert.equal((await ben.request(read + "/map", "GET", undefined, 200)).readers.find(({ accountID }) => accountID === ada.id).fraction, null);
  await host.request(club + "/members/" + ben.id, "DELETE", undefined, 200);
  await lab.admin.request("admin/accounts/" + ada.id, "PATCH", { disabled: true }, 200);
  const remaining = await host.request(read + "/map", "GET", undefined, 200);
  assert.deepEqual(remaining.readers.map(({ name }) => name).sort(), ["Cara", "Host"]);
  assert.deepEqual(remaining.checkpoints.map(({ reachedCount }) => reachedCount), [0, 0]);

  // The list is bounded however large the club grows.
  const clubID = club.split("/")[1];
  const insert = db.prepare("INSERT INTO accounts (id, name, recovery_hash, role, created_at) VALUES (?, ?, ?, 'member', ?)");
  const join = db.prepare("INSERT INTO memberships (club_id, account_id, joined_at, state) VALUES (?, ?, ?, 'active')");
  for (let index = 0; index < 120; index++) {
    const id = crypto.randomUUID();
    insert.run(id, "Bulk " + String(index).padStart(3, "0"), crypto.randomUUID(), Date.now());
    join.run(clubID, id, Date.now());
  }
  const bounded = await host.request(read + "/map", "GET", undefined, 200);
  assert.equal(bounded.readers.length, 100);
  assert.equal(bounded.readerCount, 122);
  assert.equal(bounded.truncated, true);
});

test("quiet rooms follow the host's timer on the server clock, reject stale writes and never invent presence", async (t) => {
  const { lab, host, ada, ben, db } = await setting(t);
  const { club } = await plainClub(lab, host, [ada, ben]);
  const { id } = await host.request(club + "/events", "POST", { title: "Quiet hour", startsAt: Date.now() + 2 * minute, durationMinutes: 30 }, 201);
  const event = club + "/events/" + id;
  const room = event + "/room";
  const detail = await ada.request(event, "GET", undefined, 200);
  assert.deepEqual(detail.room, { phase: "open", phaseStartedAt: null, phaseEndsAt: null, nextPhase: null, version: 0, updatedAt: null });
  assert.deepEqual(detail.present, [], "opening the session page is not presence");

  await ada.request(room, "PUT", { phase: "reading", minutes: 20, version: 0 }, 403);
  for (const body of [{ phase: "reading", version: 0 }, { phase: "reading", minutes: 0, version: 0 }, { phase: "reading", minutes: 181, version: 0 },
    { phase: "open", minutes: 5, version: 0 }, { phase: "lunch", version: 0 }, { phase: "discussion" }, { phase: "discussion", version: -1 }]) {
    await host.request(room, "PUT", body, 400);
  }
  assert.equal((await host.request(room, "PUT", { phase: "reading", minutes: 20, version: 3 }, 409)).code, "room_changed");

  const started = await host.request(room, "PUT", { phase: "reading", minutes: 20, version: 0 }, 200);
  assert.equal(started.room.phase, "reading");
  assert.equal(started.room.version, 1);
  assert.equal(started.room.nextPhase, "discussion");
  assert.equal(started.room.phaseEndsAt, started.room.phaseStartedAt + 20 * minute);
  assert.equal(started.room.phaseStartedAt, started.serverTime);
  assert.equal((await host.request(room, "PUT", { phase: "discussion", version: 0 }, 409)).code, "room_changed", "a stale host view cannot overwrite");

  // Two hosts' views racing on the same version: exactly one wins.
  const racing = await Promise.all([lab.admin.request(room, "PUT", { phase: "discussion", minutes: 10, version: 1 }),
    host.request(room, "PUT", { phase: "open", version: 1 })]);
  assert.equal(racing.filter((result) => result.room).length, 1);
  assert.equal(racing.filter((result) => result.code === "room_changed").length, 1);
  assert.equal((await ben.request(event, "GET", undefined, 200)).room.version, 2);

  // Timers resolve from stored server times: reading becomes an untimed discussion, a timed discussion reopens the room.
  const past = Date.now() - 1_000;
  db.prepare("UPDATE event_rooms SET phase = 'reading', phase_started_at = ?, phase_ends_at = ? WHERE event_id = ?").run(past - 5 * minute, past, id);
  assert.deepEqual((({ phase, phaseStartedAt, phaseEndsAt, nextPhase }) => ({ phase, phaseStartedAt, phaseEndsAt, nextPhase }))(
    (await ben.request(event, "GET", undefined, 200)).room), { phase: "discussion", phaseStartedAt: past, phaseEndsAt: null, nextPhase: null });
  db.prepare("UPDATE event_rooms SET phase = 'discussion' WHERE event_id = ?").run(id);
  assert.equal((await ben.request(event, "GET", undefined, 200)).room.phase, "open");

  // A timer never outlasts the session.
  const { id: short } = await host.request(club + "/events", "POST", { title: "Short", startsAt: Date.now() + minute, durationMinutes: 15 }, 201);
  const clamped = await host.request(club + "/events/" + short + "/room", "PUT", { phase: "reading", minutes: 180, version: 0 }, 200);
  assert.equal(clamped.room.phaseEndsAt, (await host.request(club + "/events/" + short, "GET", undefined, 200)).endsAt);

  // Rescheduling reopens the room and advances the version; a later session is not live; an ended one reports "ended".
  const before = (await host.request(event, "GET", undefined, 200)).room.version;
  await host.request(event, "PATCH", { startsAt: Date.now() + 3 * 3_600_000 }, 200);
  const moved = (await host.request(event, "GET", undefined, 200)).room;
  assert.equal(moved.phase, "open");
  assert.equal(moved.version, before + 1);
  assert.equal((await host.request(room, "PUT", { phase: "discussion", version: moved.version }, 409)).code, "session_not_live");
  db.prepare("UPDATE club_events SET starts_at = ? WHERE id = ?").run(Date.now() - 2 * 3_600_000, short);
  assert.equal((await ada.request(club + "/events/" + short, "GET", undefined, 200)).room.phase, "ended");

  // Presence stays the explicit heartbeat; a member who leaves the club loses the room.
  const { id: liveID } = await host.request(club + "/events", "POST", { title: "Live", startsAt: Date.now() + minute, durationMinutes: 30 }, 201);
  await ada.request(club + "/events/" + liveID + "/presence", "PUT", undefined, 200);
  assert.deepEqual((await ben.request(club + "/events/" + liveID, "GET", undefined, 200)).present.map(({ accountID }) => accountID), [ada.id]);
  await host.request(club + "/members/" + ben.id, "DELETE", undefined, 200);
  await ben.request(club + "/events/" + liveID, "GET", undefined, 404);
  await ben.request(club + "/events/" + liveID + "/presence", "PUT", undefined, 404);
});

test("nominations carry reasons their authors edit, and lock once a poll or the queue depends on them", async (t) => {
  const { lab, host, ada, ben } = await setting(t);
  assert.ok((await lab.anonymous("discovery", "GET", undefined, 200)).features.includes("nomination-reasons"));
  const { club } = await plainClub(lab, host, [ada, ben]);
  const { id: dune } = await ada.request(club + "/nominations", "POST", { name: "Dune", author: "Frank Herbert", reason: "Sand and politics." }, 201);
  const { id: legacy } = await ben.request(club + "/nominations", "POST", { name: "Emma", author: "Jane Austen" }, 201);
  await ben.request(club + "/nominations", "POST", { name: "Too long", reason: "x".repeat(501) }, 400);
  const next = async (account) => Object.fromEntries((await account.request(club + "/next", "GET", undefined, 200)).nominations.map((entry) => [entry.id, entry]));
  let seen = await next(ben);
  assert.equal(seen[dune].reason, "Sand and politics.");
  assert.equal(seen[dune].isMine, false);
  assert.equal(seen[dune].locked, false);
  assert.equal(seen[legacy].reason, null);
  assert.equal(seen[legacy].isMine, true);

  assert.equal((await ben.request(club + "/nominations/" + dune, "PATCH", { reason: "Mine now" }, 403)).code, "author_required");
  await host.request(club + "/nominations/" + dune, "PATCH", { reason: "Host words" }, 403);
  await ada.request(club + "/nominations/" + dune, "PATCH", {}, 400);
  await ada.request(club + "/nominations/" + dune, "PATCH", { name: "Dune Messiah", reason: "The sequel, really." }, 200);
  assert.equal((await ada.request(club + "/nominations/" + dune, "PATCH", { name: "emma", author: "JANE AUSTEN" }, 409)).code, "duplicate_nomination");
  seen = await next(ben);
  assert.equal(seen[dune].name, "Dune Messiah");
  assert.ok(seen[dune].editedAt);

  // Blocks withhold the reason but not the ballot option.
  await ben.request("blocks/" + ada.id, "PUT", undefined, 200);
  assert.equal((await next(ben))[dune].reason, null);
  assert.equal((await next(ben))[dune].name, "Dune Messiah");
  await ben.request("blocks/" + ada.id, "DELETE", undefined, 200);

  const { id: third } = await ben.request(club + "/nominations", "POST", { name: "Middlemarch", reason: "Long winter." }, 201);
  await host.request(club + "/polls", "POST", { name: "Next", optionIDs: [dune, legacy] }, 201);
  seen = await next(ada);
  assert.equal(seen[dune].locked, true);
  assert.equal((await ada.request(club + "/nominations/" + dune, "PATCH", { name: "Something else" }, 409)).code, "nomination_locked");
  await ada.request(club + "/nominations/" + dune, "PATCH", { reason: "Still worth it." }, 200);
  assert.equal((await ada.request(club + "/nominations/" + dune, "DELETE", undefined, 409)).code, "nomination_locked");
  await ada.request(club + "/nominations/" + third, "DELETE", undefined, 403);
  await host.request(club + "/nominations/" + third, "DELETE", undefined, 200);
  const { id: fourth } = await ada.request(club + "/nominations", "POST", { name: "Persuasion" }, 201);
  await ada.request(club + "/nominations/" + fourth, "DELETE", undefined, 200);
  await ada.request(club + "/nominations/" + fourth, "DELETE", undefined, 404);
  assert.deepEqual(Object.keys(await next(ada)).sort(), [dune, legacy].sort());
});

test("hosts queue voted winners and nominations, reorder them, and start one read exactly once", async (t) => {
  const { lab, host, ada, ben, db } = await setting(t);
  const { club, readID: firstRead, read: firstPath } = await plainClub(lab, host, [ada, ben]);
  const nominate = async (account, name, reason) => (await account.request(club + "/nominations", "POST", { name, author: "Author " + name, reason }, 201)).id;
  const [dune, emma, kindred] = [await nominate(ada, "Dune", "Spice."), await nominate(ben, "Emma"), await nominate(ben, "Kindred", "Time travel.")];
  const { id: poll } = await host.request(club + "/polls", "POST", { name: "Next", optionIDs: [dune, emma] }, 201);
  await ada.request(club + "/polls/" + poll + "/vote", "PUT", { nominationID: dune }, 200);
  await ben.request(club + "/polls/" + poll + "/vote", "PUT", { nominationID: dune }, 200);
  await host.request(club + "/polls/" + poll + "/close", "POST", {}, 200);

  await ada.request(club + "/queue", "POST", { nominationID: dune, pollID: poll }, 403);
  assert.equal((await host.request(club + "/queue", "POST", { nominationID: emma, pollID: poll }, 409)).code, "poll_not_winner");
  await host.request(club + "/queue", "POST", { nominationID: dune, pollID: poll, intendedStartAt: Date.now() - 3 * 86_400_000 }, 400);
  const { id: winner } = await host.request(club + "/queue", "POST", { nominationID: dune, pollID: poll }, 201);
  assert.equal((await host.request(club + "/queue", "POST", { nominationID: dune }, 409)).code, "already_queued");
  const later = Date.now() + 30 * 86_400_000;
  const { id: plain } = await host.request(club + "/queue", "POST", { nominationID: kindred, intendedStartAt: later }, 201);
  await host.request(club + "/queue", "POST", { nominationID: crypto.randomUUID() }, 404);

  let queue = (await ada.request(club + "/next", "GET", undefined, 200));
  assert.equal(queue.canManage, false);
  assert.deepEqual(queue.queue.map(({ id, source, votes, position, title, reason }) => ({ id, source, votes, position, title, reason })), [
    { id: winner, source: "poll", votes: 2, position: 0, title: "Dune", reason: "Spice." },
    { id: plain, source: "nomination", votes: null, position: 1, title: "Kindred", reason: "Time travel." },
  ]);
  assert.equal(queue.queue[1].intendedStartAt, later);
  assert.equal(queue.nominations.find(({ id }) => id === kindred).locked, true);
  assert.equal((await host.request(club + "/next", "GET", undefined, 200)).canManage, true);

  assert.equal((await host.request(club + "/queue/order", "PUT", { entryIDs: [plain] }, 409)).code, "queue_changed");
  await host.request(club + "/queue/order", "PUT", { entryIDs: [plain, plain] }, 400);
  await ada.request(club + "/queue/order", "PUT", { entryIDs: [plain, winner] }, 403);
  await host.request(club + "/queue/order", "PUT", { entryIDs: [plain, winner] }, 200);
  await host.request(club + "/queue/" + plain, "PATCH", { intendedStartAt: null }, 200);
  queue = await host.request(club + "/next", "GET", undefined, 200);
  assert.deepEqual(queue.queue.map(({ id }) => id), [plain, winner]);
  assert.equal(queue.queue[0].intendedStartAt, null);

  // A stale current read changes nothing; the right one archives it and starts the winner with the given plan.
  const refused = await host.request(club + "/queue/" + winner + "/start", "POST", { currentReadID: crypto.randomUUID(), checkpoints: [{ label: "Book I" }] }, 409);
  assert.equal(refused.code, "read_changed");
  assert.equal((await host.request(firstPath, "GET", undefined, 200)).read.closedAt, null);
  await ada.request(club + "/queue/" + winner + "/start", "POST", { currentReadID: firstRead }, 403);
  await host.request(club + "/queue/" + winner + "/start", "POST", { checkpoints: [] }, 400);
  const { readID } = await host.request(club + "/queue/" + winner + "/start", "POST", { currentReadID: firstRead, checkpoints: [{ label: "Book I" }, { label: "Book II" }] }, 201);
  const started = await ada.request(club + "/reads/" + readID, "GET", undefined, 200);
  assert.equal(started.read.title, "Dune");
  assert.deepEqual(started.checkpoints.map(({ label }) => label), ["Book I", "Book II"]);
  assert.ok((await host.request(firstPath, "GET", undefined, 200)).read.closedAt);
  assert.equal(db.prepare("SELECT started_read_id AS id FROM polls WHERE id = ?").get(poll).id, readID);
  assert.deepEqual(await host.request(club + "/queue/" + winner + "/start", "POST", { currentReadID: null }, 200), { readID }, "a retry is idempotent");
  assert.equal((await host.request(club + "/queue/" + winner, "DELETE", undefined, 409)).code, "queue_changed");
  assert.deepEqual((await host.request(club + "/next", "GET", undefined, 200)).queue.map(({ id }) => id), [plain]);

  // Concurrent starts of one entry create one read.
  const reads = () => db.prepare("SELECT count(*) AS n FROM reads WHERE club_id = ?").get(club.split("/")[1]).n;
  const before = reads();
  const raced = await Promise.all([1, 2, 3].map(() => host.request(club + "/queue/" + plain + "/start", "POST", { currentReadID: readID })));
  assert.equal(reads(), before + 1);
  assert.equal(new Set(raced.map((result) => result.readID)).size, 1);
  assert.equal(db.prepare("SELECT count(*) AS n FROM reads WHERE club_id = ? AND closed_at IS NULL").get(club.split("/")[1]).n, 1);

  // Starting a poll winner the native way also takes it off the queue.
  const [one, two] = [await nominate(ada, "One"), await nominate(ada, "Two")];
  const { id: second } = await host.request(club + "/polls", "POST", { name: "Again", optionIDs: [one, two] }, 201);
  await ada.request(club + "/polls/" + second + "/vote", "PUT", { nominationID: two }, 200);
  await host.request(club + "/polls/" + second + "/close", "POST", {}, 200);
  await host.request(club + "/queue", "POST", { nominationID: two, pollID: second }, 201);
  await host.request(club + "/reads", "POST", { title: "Two", author: "Author Two", checkpoints: [], pollID: second }, 201);
  assert.deepEqual((await host.request(club + "/next", "GET", undefined, 200)).queue, []);

  // The queue is bounded.
  for (let index = 0; index < 12; index++) await host.request(club + "/queue", "POST", { nominationID: await nominate(ben, "Filler " + index) }, 201);
  assert.equal((await host.request(club + "/queue", "POST", { nominationID: await nominate(ben, "Overflow") }, 409)).code, "queue_full");
  assert.equal((await host.request(club + "/next", "GET", undefined, 200)).queue.length, 12);
});

test("a manager whose session ended mid-request cannot change the queue or start a read", async (t) => {
  const { lab, host, ada } = await setting(t);
  const { club, readID } = await plainClub(lab, host, [ada]);
  const { id: nomination } = await ada.request(club + "/nominations", "POST", { name: "Kindred" }, 201);
  const { id: entry } = await host.request(club + "/queue", "POST", { nominationID: nomination }, 201);
  const DB = openDatabase(lab.database);
  t.after(() => DB.close());
  const clubID = club.split("/")[1];
  const stale = (method, path, body) => revoked(DB, togetherRoutes, host.id, { method, path, body });
  await assert.rejects(stale("POST", ["clubs", clubID, "queue", entry, "start"], { currentReadID: readID }), (error) => error.status === 403);
  await assert.rejects(stale("DELETE", ["clubs", clubID, "queue", entry]), (error) => error.status === 403);
  await assert.rejects(stale("PUT", ["clubs", clubID, "queue", "order"], { entryIDs: [entry] }), (error) => error.status === 403);
  const state = (await host.request(club + "/next", "GET", undefined, 200)).queue;
  assert.deepEqual(state.map(({ id }) => id), [entry]);
  assert.equal((await host.request(club + "/reads/" + readID, "GET", undefined, 200)).read.closedAt, null);
});

test("a revoked session racing a valid edit in the same millisecond cannot reset a quiet room or nominate", async (t) => {
  const { lab, host, ada } = await setting(t);
  const { club } = await plainClub(lab, host, [ada]);
  const clubID = club.split("/")[1];
  const { id } = await host.request(club + "/events", "POST", { title: "Quiet hour", startsAt: Date.now() + minute, durationMinutes: 60 }, 201);
  await host.request(club + "/events/" + id + "/room", "PUT", { phase: "reading", minutes: 30, version: 0 }, 200);
  await host.request(club + "/events/" + id, "PATCH", { title: "Quiet hour, renamed" }, 200);
  const DB = openDatabase(lab.database);
  t.after(() => DB.close());
  const room = () => ({ ...DB.prepare("SELECT phase, version, phase_ends_at AS endsAt FROM event_rooms WHERE event_id = ?").bind(id).first() });
  const before = room();
  // The stale request runs at exactly the millisecond the valid edit stamped on the session.
  const stamped = DB.prepare("SELECT updated_at AS at FROM club_events WHERE id = ?").bind(id).first().at;
  await assert.rejects(revoked(DB, communityRoutes, host.id, { method: "PATCH", path: ["clubs", clubID, "events", id], now: stamped,
    body: { startsAt: Date.now() + 3 * 3_600_000 } }), (error) => error.status === 403);
  assert.deepEqual(room(), before);
  assert.equal(before.phase, "reading");
  assert.equal((await ada.request(club + "/events/" + id, "GET", undefined, 200)).room.phase, "reading");

  await assert.rejects(revoked(DB, pollRoutes, ada.id, { method: "POST", path: ["clubs", clubID, "nominations"], body: { name: "Kindred", reason: "Late." } }),
    (error) => error.status === 409);
  assert.equal(DB.prepare("SELECT count(*) AS n FROM nominations WHERE club_id = ?").bind(clubID).first().n, 0);
});

test("read detail withholds shared progress between blocked members in both directions", async (t) => {
  const { lab, host, ada, ben } = await setting(t);
  const { read, steps } = await plainClub(lab, host, [ada, ben]);
  for (const [account, fraction] of [[ada, 0.3], [ben, 0.6]]) {
    const { epoch } = await account.request(read + "/sharing", "PUT", { enabled: true, presence: true }, 200);
    await account.request(read + "/progress", "PUT", { fraction, observedAt: Date.now(), epoch, active: true }, 200);
  }
  await ada.request(read + "/checkpoints/" + steps[0] + "/complete", "PUT", {}, 200);
  const sharers = async (account) => (await account.request(read, "GET", undefined, 200)).progress.map(({ accountID }) => accountID).sort();
  assert.deepEqual(await sharers(host), [ada.id, ben.id].sort());
  await ben.request("blocks/" + ada.id, "PUT", undefined, 200);
  assert.deepEqual(await sharers(ben), [ben.id], "the blocker no longer sees the blocked member's progress or presence");
  assert.deepEqual(await sharers(ada), [ada.id], "and the blocked member no longer sees the blocker's");
  assert.deepEqual(await sharers(host), [ada.id, ben.id].sort(), "people outside the block are unaffected");
  assert.deepEqual(await sharers(lab.admin), [ada.id, ben.id].sort());
  // Check-ins stay club-visible under the existing protocol rule; only opted-in progress is withheld.
  assert.ok((await ben.request(read, "GET", undefined, 200)).completions.some(({ accountID }) => accountID === ada.id));
  await ben.request("blocks/" + ada.id, "DELETE", undefined, 200);
  assert.deepEqual(await sharers(ben), [ada.id, ben.id].sort());
});

test("editing a session's title keeps a live quiet room; only a real reschedule reopens it", async (t) => {
  const { lab, host, ada } = await setting(t);
  const { club } = await plainClub(lab, host, [ada]);
  const { id } = await host.request(club + "/events", "POST", { title: "Quiet", startsAt: Date.now() + minute, durationMinutes: 60 }, 201);
  const event = club + "/events/" + id;
  await host.request(event + "/room", "PUT", { phase: "reading", minutes: 20, version: 0 }, 200);
  const { startsAt, durationMinutes } = await host.request(event, "GET", undefined, 200);
  // The web form always resends the unchanged times.
  await host.request(event, "PATCH", { title: "Quiet (typo fixed)", description: null, startsAt, durationMinutes }, 200);
  const kept = (await ada.request(event, "GET", undefined, 200)).room;
  assert.deepEqual([kept.phase, kept.version], ["reading", 1]);
  await host.request(event, "PATCH", { durationMinutes: 90 }, 200);
  const extended = (await ada.request(event, "GET", undefined, 200)).room;
  assert.deepEqual([extended.phase, extended.version], ["open", 2]);
  await host.request(event + "/room", "PUT", { phase: "reading", minutes: 20, version: 2 }, 200);
  await host.request(event, "PATCH", { startsAt: startsAt + minute }, 200);
  assert.deepEqual((({ phase, version }) => [phase, version])((await ada.request(event, "GET", undefined, 200)).room), ["open", 4]);
});

test("a winner started from the queue or by its poll is started once, whichever path goes first", async (t) => {
  const { lab, host, ada, db } = await setting(t);
  const { club, readID: first } = await plainClub(lab, host, [ada]);
  const clubID = club.split("/")[1];
  const openReads = () => db.prepare("SELECT title FROM reads WHERE club_id = ? AND closed_at IS NULL").all(clubID).map(({ title }) => title);
  const decided = async (names) => {
    const ids = [];
    for (const name of names) ids.push((await ada.request(club + "/nominations", "POST", { name, author: "Author" }, 201)).id);
    const { id: poll } = await host.request(club + "/polls", "POST", { name: names.join(" or "), optionIDs: ids }, 201);
    await ada.request(club + "/polls/" + poll + "/vote", "PUT", { nominationID: ids[0] }, 200);
    await host.request(club + "/polls/" + poll + "/close", "POST", {}, 200);
    return { poll, winner: ids[0] };
  };
  const pollOf = async (poll) => (await host.request(club + "/next", "GET", undefined, 200)).polls.find(({ id }) => id === poll);

  // Queue first, with the winner queued as a plain nomination: the poll is marked and its legacy start is refused.
  const dune = await decided(["Dune", "Emma"]);
  const { id: entry } = await host.request(club + "/queue", "POST", { nominationID: dune.winner }, 201);
  const { readID } = await host.request(club + "/queue/" + entry + "/start", "POST", { currentReadID: first }, 201);
  assert.equal((await pollOf(dune.poll)).startedReadID, readID);
  await host.request(club + "/reads", "POST", { title: "Dune", author: "Author", checkpoints: [], pollID: dune.poll }, 409);
  assert.deepEqual(openReads(), ["Dune"]);

  // Poll first: the legacy start takes the plain queue entry with it, and "Start now" answers with that read.
  const two = await decided(["Two", "Three"]);
  const { id: waiting } = await host.request(club + "/queue", "POST", { nominationID: two.winner }, 201);
  const { id: legacy } = await host.request(club + "/reads", "POST", { title: "Two", author: "Author", checkpoints: [], pollID: two.poll }, 201);
  assert.deepEqual((await host.request(club + "/next", "GET", undefined, 200)).queue, []);
  assert.deepEqual(await host.request(club + "/queue/" + waiting + "/start", "POST", { currentReadID: legacy }, 200), { readID: legacy });
  assert.deepEqual(openReads(), ["Two"]);
  assert.equal(db.prepare("SELECT count(*) AS n FROM reads WHERE club_id = ? AND title IN ('Dune', 'Two')").get(clubID).n, 2);
});

test("an anchored moment's quote stays with its passage when the moment is edited", async (t) => {
  const { lab, host, ada } = await setting(t);
  const { club, read, copy } = await lab.clubWithCopy(host, "epub");
  await lab.join(ada, host, club);
  const moments = read + "/moments";
  const passage = { copyID: copy.id, fileIndex: 0, locator: cfi };
  const { id: anchored } = await ada.request(moments, "POST", { kind: "thought", body: "Hm.", quote: "The lantern swung once.", passage }, 201);
  const { id: loose } = await ada.request(moments, "POST", { kind: "quote", body: "Loose", quote: "Free text." }, 201);
  await ada.request(moments + "/" + anchored, "PATCH", { body: "Hm, edited." }, 200);
  await ada.request(moments + "/" + anchored, "PATCH", { body: "Again", quote: "Something else entirely." }, 200);
  const edited = await host.request(moments + "/" + anchored, "GET", undefined, 200);
  assert.deepEqual([edited.body, edited.quote, edited.passage], ["Again", "The lantern swung once.", { ...passage, current: true }]);
  await ada.request(moments + "/" + loose, "PATCH", { body: "Loose", quote: "Rewritten." }, 200);
  assert.equal((await host.request(moments + "/" + loose, "GET", undefined, 200)).quote, "Rewritten.", "unanchored quotes stay editable");
});

test("poll writes re-check the live session, and a nomination removed mid-request makes poll creation a 409", async (t) => {
  const { lab, host, ada, db } = await setting(t);
  const { club } = await plainClub(lab, host, [ada]);
  const clubID = club.split("/")[1];
  const ids = [];
  for (const name of ["Dune", "Emma", "Kindred"]) ids.push((await ada.request(club + "/nominations", "POST", { name }, 201)).id);
  const DB = openDatabase(lab.database);
  t.after(() => DB.close());
  const polls = () => db.prepare("SELECT count(*) AS n FROM polls WHERE club_id = ?").get(clubID).n;

  const raced = revoked(DB, pollRoutes, host.id, { method: "POST", path: ["clubs", clubID, "polls"], body: { name: "Next", optionIDs: [ids[0], ids[2]] },
    tokenHash: sessionHash(host.token), beforeBatch: () => DB.prepare("DELETE FROM nominations WHERE id = ?").bind(ids[2]).run() });
  await assert.rejects(raced, (error) => error.status === 409 && error.code === "nominations_changed");
  assert.equal(polls(), 0);

  await assert.rejects(revoked(DB, pollRoutes, host.id, { method: "POST", path: ["clubs", clubID, "polls"], body: { name: "Stale", optionIDs: [ids[0], ids[1]] } }),
    (error) => error.status === 403);
  assert.equal(polls(), 0);
  const { id: poll } = await host.request(club + "/polls", "POST", { name: "Next", optionIDs: [ids[0], ids[1]] }, 201);
  await assert.rejects(revoked(DB, pollRoutes, ada.id, { method: "PUT", path: ["clubs", clubID, "polls", poll, "vote"], body: { nominationID: ids[0] } }),
    (error) => error.status === 409);
  assert.equal(db.prepare("SELECT count(*) AS n FROM votes WHERE poll_id = ?").get(poll).n, 0);
  await assert.rejects(revoked(DB, pollRoutes, host.id, { method: "POST", path: ["clubs", clubID, "polls", poll, "close"], body: { winnerID: ids[0] } }),
    (error) => error.status === 409);
  assert.equal(db.prepare("SELECT closed_at AS closedAt FROM polls WHERE id = ?").get(poll).closedAt, null);
});

test("a revoked host cannot start a read natively, and a stale close in the same millisecond adds no activity", async (t) => {
  const { lab, host, ada, db } = await setting(t);
  const { club, readID } = await plainClub(lab, host, [ada]);
  const clubID = club.split("/")[1];
  const DB = openDatabase(lab.database);
  t.after(() => DB.close());
  const reads = () => db.prepare("SELECT id, closed_at AS closedAt FROM reads WHERE club_id = ?").all(clubID).map((row) => ({ ...row }));
  const before = reads();
  await assert.rejects(revoked(DB, clubRoutes, host.id, { method: "POST", path: ["clubs", clubID, "reads"], body: { title: "Stale", checkpoints: [{ label: "One" }] } }),
    (error) => error.status === 409);
  assert.deepEqual(reads(), before);
  assert.equal((await host.request(club + "/reads/" + readID, "GET", undefined, 200)).read.closedAt, null);

  const ids = [];
  for (const name of ["Dune", "Emma"]) ids.push((await ada.request(club + "/nominations", "POST", { name }, 201)).id);
  const { id: poll } = await host.request(club + "/polls", "POST", { name: "Next", optionIDs: ids }, 201);
  await ada.request(club + "/polls/" + poll + "/vote", "PUT", { nominationID: ids[0] }, 200);
  const at = Date.now();
  // The legitimate close lands between the stale request's read of the poll and its write, stamping the same millisecond.
  await assert.rejects(revoked(DB, pollRoutes, host.id, { method: "POST", path: ["clubs", clubID, "polls", poll, "close"], body: {}, now: at,
    beforeBatch: () => DB.prepare("UPDATE polls SET closed_at = ?, winner_id = ? WHERE id = ?").bind(at, ids[0], poll).run() }), (error) => error.status === 409);
  assert.equal(db.prepare("SELECT count(*) AS n FROM activity WHERE club_id = ? AND kind = 'pollClosed'").get(clubID).n, 0);
});

test("the scrapbook adds visible quotes, passages, counts and the winning reason without exporting anything hidden", async (t) => {
  const { lab, host, ada, ben, db } = await setting(t);
  const { club, read, readID, copy } = await lab.clubWithCopy(host, "epub");
  await lab.join(ada, host, club);
  await lab.join(ben, host, club);
  const steps = (await host.request(read, "GET", undefined, 200)).checkpoints.map(({ id }) => id);
  const moments = read + "/moments";
  const { id: quote } = await ada.request(moments, "POST", { kind: "quote", body: "Lovely", quote: "A lantern line.", passage: { copyID: copy.id, fileIndex: 0, locator: cfi } }, 201);
  const { id: hidden } = await ada.request(moments, "POST", { kind: "quote", body: "Ending", quote: "The last line.", isSpoiler: true, checkpointID: steps[1] }, 201);
  await ben.request(moments, "POST", { body: "Yes", parentID: quote }, 201);
  await ben.request(moments + "/" + quote + "/reactions", "PUT", { emoji: "❤️", enabled: true }, 200);
  const { id: nomination } = await ada.request(club + "/nominations", "POST", { name: "Sequel", reason: "Because we loved this one." }, 201);
  const { id: other } = await ben.request(club + "/nominations", "POST", { name: "Other" }, 201);
  const { id: poll } = await host.request(club + "/polls", "POST", { name: "After", optionIDs: [nomination, other] }, 201);
  await ben.request(club + "/polls/" + poll + "/vote", "PUT", { nominationID: nomination }, 200);
  await host.request(club + "/polls/" + poll + "/close", "POST", {}, 200);
  const { id: midpoint } = await host.request(club + "/events", "POST", { title: "Midpoint", startsAt: Date.now() + minute, durationMinutes: 30 }, 201);
  await host.request(club + "/events", "POST", { title: "Afterwards", startsAt: Date.now() + 86_400_000, durationMinutes: 30 }, 201);
  db.prepare("UPDATE club_events SET starts_at = (SELECT created_at + 1 FROM reads WHERE id = ?) WHERE id = ?").run(readID, midpoint);
  await ben.request(read + "/scrapbook", "GET", undefined, 409);
  const { id: entry } = await host.request(club + "/queue", "POST", { nominationID: nomination, pollID: poll }, 201);
  const { readID: sequel } = await host.request(club + "/queue/" + entry + "/start", "POST", { currentReadID: readID }, 201);

  const book = await ben.request(read + "/scrapbook", "GET", undefined, 200);
  assert.deepEqual(book.quotes.map(({ id }) => id), [quote, hidden]);
  assert.deepEqual(book.quotes[0].passage, { copyID: copy.id, fileIndex: 0, locator: cfi, current: true });
  assert.equal(book.quotes[1].concealed, true);
  assert.equal(book.quotes[1].quote, null);
  assert.equal(book.quotes[1].passage, null);
  assert.deepEqual(book.stats, { moments: 2, quotes: 2, passages: 1, replies: 1, sessions: 1 });
  assert.equal(book.poll, null, "this read was not chosen by a poll");
  const next = await ben.request(club + "/reads/" + sequel, "GET", undefined, 200);
  assert.equal(next.read.title, "Sequel");
  await host.request(club + "/reads/" + sequel + "/checkpoints", "POST", { label: "End" }, 201);
  await host.request(club + "/reads", "POST", { title: "Third", checkpoints: [] }, 201);
  const sequelBook = await ben.request(club + "/reads/" + sequel + "/scrapbook", "GET", undefined, 200);
  assert.deepEqual(sequelBook.poll.winner, { name: "Sequel", author: null, reason: "Because we loved this one." });
  await ben.request("blocks/" + ada.id, "PUT", undefined, 200);
  assert.deepEqual((await ben.request(club + "/reads/" + sequel + "/scrapbook", "GET", undefined, 200)).poll.winner, { name: "Sequel", author: null });
  const blocked = await ben.request(read + "/scrapbook", "GET", undefined, 200);
  assert.deepEqual(blocked.quotes, []);
  assert.deepEqual(blocked.stats, { moments: 0, quotes: 0, passages: 0, replies: 0, sessions: 1 });
});

test("an existing database upgrades in place and keeps its nominations, moments and cascades", async (t) => {
  const directory = await mkdtemp(join(tmpdir(), "book-club-together-"));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const path = join(directory, "legacy.sqlite");
  const legacy = new DatabaseSync(path, { enableForeignKeyConstraints: true });
  legacy.exec("CREATE TABLE book_club_migrations (name TEXT PRIMARY KEY)");
  const migrations = new URL("../migrations/", import.meta.url);
  const names = (await readdir(migrations)).filter((name) => /^\d+_[a-z_]+\.sql$/u.test(name)).sort();
  assert.equal(names.at(-1), "0011_together.sql");
  for (const name of names.slice(0, -1)) {
    legacy.exec(await readFile(new URL(name, migrations), "utf8"));
    legacy.prepare("INSERT INTO book_club_migrations VALUES (?)").run(name);
  }
  const [owner, club, read, nomination, moment] = Array.from({ length: 5 }, () => crypto.randomUUID());
  legacy.prepare("INSERT INTO accounts (id, name, recovery_hash, role) VALUES (?, 'Founder', ?, 'host')").run(owner, crypto.randomUUID());
  legacy.prepare("INSERT INTO clubs (id, name, owner_id, created_at) VALUES (?, 'Founders', ?, ?)").run(club, owner, Date.now());
  legacy.prepare("INSERT INTO reads (id, club_id, title, created_at) VALUES (?, ?, 'Old Book', ?)").run(read, club, Date.now());
  legacy.prepare("INSERT INTO nominations VALUES (?, ?, 'Old Pick', NULL, ?, ?)").run(nomination, club, owner, Date.now());
  legacy.prepare("INSERT INTO moments (id, read_id, author_id, kind, body, gate, created_at) VALUES (?, ?, ?, 'thought', 'Hi', 'none', ?)").run(moment, read, owner, Date.now());
  legacy.close();

  const upgraded = openDatabase(path);
  assert.deepEqual({ ...upgraded.prepare("SELECT reason, edited_at AS editedAt FROM nominations WHERE id = ?").bind(nomination).first() }, { reason: null, editedAt: null });
  assert.deepEqual({ ...upgraded.prepare("SELECT passage_copy_id AS copyID, passage_locator AS locator FROM moments WHERE id = ?").bind(moment).first() },
    { copyID: null, locator: null });
  upgraded.prepare("INSERT INTO read_queue (id, club_id, nomination_id, position, created_at) VALUES (?, ?, ?, 0, ?)").bind(crypto.randomUUID(), club, nomination, Date.now()).run();
  assert.throws(() => upgraded.prepare("INSERT INTO read_queue (id, club_id, nomination_id, position, created_at) VALUES (?, ?, ?, 1, ?)")
    .bind(crypto.randomUUID(), club, nomination, Date.now()).run(), /UNIQUE/u);
  assert.throws(() => upgraded.prepare("INSERT INTO read_queue (id, club_id, nomination_id, position, created_at) VALUES (?, ?, ?, 1, ?)")
    .bind(crypto.randomUUID(), crypto.randomUUID(), nomination, Date.now()).run(), /FOREIGN KEY/u);
  assert.throws(() => upgraded.prepare("UPDATE moments SET passage_locator = ? WHERE id = ?").bind("x".repeat(2049), moment).run(), /CHECK/u);
  upgraded.prepare("DELETE FROM clubs WHERE id = ?").bind(club).run();
  assert.equal(upgraded.prepare("SELECT count(*) AS n FROM read_queue").bind().first().n, 0);
  upgraded.close();
  const reopened = openDatabase(path);
  assert.ok(reopened.prepare("SELECT 1 AS ok FROM book_club_migrations WHERE name = '0011_together.sql'").bind().first());
  reopened.close();
});
