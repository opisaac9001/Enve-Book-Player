import assert from "node:assert/strict";
import { request as httpRequest } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { DatabaseSync } from "node:sqlite";
import { startServer } from "../src/homelab/server.mjs";
import { createPasswordService } from "../src/homelab/passwords.mjs";
import { bootstrapAdministrator } from "../src/homelab/setup.mjs";
import { openDatabase } from "../src/homelab/sqlite.mjs";

const origin = (server) => "http://127.0.0.1:" + server.address().port;
const close = (server) => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
const passwords = createPasswordService({ cost: 12 });
const operator = { name: "Operator", username: "operator", password: "an operator passphrase" };
const sorted = (values) => [...values].sort();

function client(server, token) {
  return async (path, method = "GET", body, expected = 200) => {
    const response = await fetch(origin(server) + "/v1/" + path, {
      method,
      headers: { ...(token ? { Authorization: "Bearer " + token } : {}), ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const json = await response.json();
    assert.equal(response.status, expected, method + " " + path + " " + JSON.stringify(json));
    return json;
  };
}

async function lab(t) {
  const directory = await mkdtemp(join(tmpdir(), "book-club-community-"));
  const database = join(directory, "club.sqlite");
  const setup = openDatabase(database);
  const bootstrap = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const server = await startServer({ port: 0, database, passwords, registration: "open" });
  const signedIn = await client(server)("sessions", "POST", operator, 201);
  t.after(async () => {
    if (server.listening) await close(server);
    await rm(directory, { recursive: true, force: true });
  });
  const member = async (name) => {
    const created = await client(server)("accounts", "POST", { name, username: name.toLowerCase().replace(/[^a-z0-9]/gu, "-"), password: name + " has a passphrase" }, 201);
    return { ...created, id: created.account.id, request: client(server, created.token) };
  };
  const admin = { ...signedIn, id: bootstrap.id, request: client(server, signedIn.token) };
  const host = async (name) => {
    const account = await member(name);
    await admin.request("admin/accounts/" + account.id, "PATCH", { role: "host" });
    return account;
  };
  return { server, database, admin, member, host };
}

async function clubOf(host, name) {
  const { id } = await host.request("clubs", "POST", { name, read: { title: name + " Book", author: "An Author", checkpoints: [{ label: "Part 1" }, { label: "Part 2" }] } }, 201);
  const detail = await host.request("clubs/" + id);
  const read = detail.reads[0].id;
  const readPath = "clubs/" + id + "/reads/" + read;
  const checkpoints = (await host.request(readPath)).checkpoints.map((checkpoint) => checkpoint.id);
  return {
    id, path: "clubs/" + id, read, readPath, checkpoints,
    join: async (account) => account.request("clubs/join", "POST", { code: (await host.request("clubs/" + id + "/invite", "POST")).code }),
    complete: (account, checkpoint) => account.request(readPath + "/checkpoints/" + checkpoint + "/complete", "PUT", {}),
  };
}

const byID = (list) => Object.fromEntries(list.map((item) => [item.id, item]));

test("the club home is read by members and administrators, edited only by managers, and hidden from everyone else", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const otherHost = await site.host("Other Host");
  const member = await site.member("Member");
  const stranger = await site.member("Stranger");
  const club = await clubOf(host, "Evening");
  await club.join(member);
  const home = club.path + "/community";

  await stranger.request(home, "GET", undefined, 404);
  await otherHost.request(home, "GET", undefined, 404);
  await otherHost.request(home, "PATCH", { welcome: "Mine now" }, 404);
  const initial = await member.request(home);
  assert.deepEqual([initial.name, initial.description, initial.welcome, initial.rules, initial.banner, initial.updatedAt, initial.canManage, initial.upcomingSessions, initial.previousReads],
    ["Evening", null, null, null, { palette: "ember", icon: "book" }, null, false, [], []]);
  assert.equal((await member.request(home, "PATCH", { welcome: "Hi" }, 403)).code, "host_required");
  await host.request(home, "PATCH", { banner: { palette: "neon", icon: "book" } }, 400);
  await host.request(home, "PATCH", { banner: { palette: "moss", icon: "https://example.invalid/banner.png" } }, 400);
  await host.request(home, "PATCH", { banner: "moss" }, 400);
  await host.request(home, "PATCH", {}, 400);
  await host.request(home, "PATCH", { description: "x".repeat(1001) }, 400);
  const updated = await host.request(home, "PATCH", { description: "We read in the evening.", welcome: "Welcome!", banner: { palette: "moss", icon: "lantern" } });
  assert.deepEqual([updated.description, updated.welcome, updated.rules, updated.banner, updated.canManage],
    ["We read in the evening.", "Welcome!", null, { palette: "moss", icon: "lantern" }, true]);
  await admin.request(home, "PATCH", { rules: "Be kind.", welcome: null });
  const seen = await member.request(home);
  assert.deepEqual([seen.description, seen.welcome, seen.rules, seen.banner.palette, typeof seen.updatedAt], ["We read in the evening.", null, "Be kind.", "moss", "number"]);
  assert.equal((await admin.request(home)).canManage, true);

  await host.request(club.path + "/reads", "POST", { title: "Second Book", checkpoints: [] }, 201);
  await host.request(club.path + "/events", "POST", { title: "Kickoff", startsAt: Date.now() + 3_600_000 }, 201);
  const later = await member.request(home);
  assert.equal(later.previousReads[0].id, club.read);
  assert.equal(typeof later.previousReads[0].closedAt, "number");
  assert.deepEqual(later.upcomingSessions.map(({ title, status }) => [title, status]), [["Kickoff", "scheduled"]]);
});

test("moments conceal spoilers and predictions until the viewer's own check-in, with no bypass for hosts or administrators", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const otherHost = await site.host("Other Host");
  const alice = await site.member("Alice");
  const ben = await site.member("Ben");
  const cara = await site.member("Cara");
  const club = await clubOf(host, "Readers");
  const elsewhere = await clubOf(otherHost, "Elsewhere");
  for (const account of [alice, ben, cara]) await club.join(account);
  const [part1, part2] = club.checkpoints;
  const path = club.readPath + "/moments";

  await otherHost.request(path, "GET", undefined, 404);
  await otherHost.request(elsewhere.path + "/reads/" + club.read + "/moments", "GET", undefined, 404);
  await host.request(elsewhere.path + "/reads/" + club.read + "/moments", "GET", undefined, 404);
  assert.equal((await alice.request(path, "POST", { kind: "thought", body: "Spoiler", isSpoiler: true }, 400)).code, "checkpoint_required");
  assert.equal((await alice.request(path, "POST", { kind: "prediction", body: "Guess" }, 400)).code, "checkpoint_required");
  await alice.request(path, "POST", { kind: "thought", body: "Foreign checkpoint", checkpointID: elsewhere.checkpoints[0] }, 404);
  await alice.request(path, "POST", { kind: "essay", body: "Long form" }, 400);
  await alice.request(path, "POST", { kind: "quote", body: "Nice", quote: "q".repeat(601) }, 400);
  await alice.request(path, "POST", { kind: "thought", body: "" }, 400);
  const { id: thought } = await alice.request(path, "POST", { kind: "thought", body: "Loving the opening." }, 201);
  const { id: spoiler } = await alice.request(path, "POST", { kind: "quote", body: "The twist!", quote: "He was the gardener.", checkpointID: part2, isSpoiler: true }, 201);
  const { id: prediction } = await alice.request(path, "POST", { kind: "prediction", body: "The butler did it.", checkpointID: part2 }, 201);

  const bens = await ben.request(path);
  let view = byID(bens.moments);
  assert.deepEqual([view[thought].concealed, view[thought].body, view[thought].gate, view[thought].isMine], [false, "Loving the opening.", "none", false]);
  assert.deepEqual([view[spoiler].concealed, view[spoiler].body, view[spoiler].quote, view[spoiler].gate, view[spoiler].checkpointLabel], [true, "", null, "spoiler", "Part 2"]);
  assert.deepEqual([view[prediction].concealed, view[prediction].body, view[prediction].gate, view[prediction].authorName], [true, "", "prediction", "Alice"]);
  assert.deepEqual([bens.archived, bens.before, bens.viewer], [false, null, { completedCheckpointIDs: [], edition: null }]);
  assert.ok(!JSON.stringify(bens).includes("gardener") && !JSON.stringify(bens).includes("butler"));
  view = byID((await ben.request(path + "?reveal=true")).moments);
  assert.deepEqual([view[spoiler].concealed, view[spoiler].quote, view[prediction].concealed], [false, "He was the gardener.", true], "an intentional reveal shows spoilers but never predictions");
  view = byID((await alice.request(path)).moments);
  assert.deepEqual([view[spoiler].concealed, view[prediction].concealed, view[prediction].isMine], [false, false, true]);
  for (const manager of [host, admin]) {
    view = byID((await manager.request(path)).moments);
    assert.deepEqual([view[spoiler].concealed, view[prediction].concealed], [true, true], "managers get no automatic bypass");
  }
  assert.deepEqual([(await ben.request(path + "/" + prediction)).concealed, (await ben.request(path + "/" + spoiler + "?reveal=true")).body], [true, "The twist!"]);

  await ben.request(path, "POST", { body: "I knew it", parentID: prediction }, 404);
  await ben.request(path + "/" + prediction + "/reactions", "PUT", { emoji: "👏", enabled: true }, 404);
  const { id: spoilerReply } = await ben.request(path, "POST", { body: "Wow", parentID: spoiler }, 201);
  await ben.request(path, "POST", { body: "Nested", parentID: spoilerReply }, 404);
  await club.complete(ben, part2);
  const unlocked = await ben.request(path);
  view = byID(unlocked.moments);
  assert.deepEqual([view[spoiler].concealed, view[prediction].concealed, unlocked.viewer.completedCheckpointIDs], [false, false, [part1, part2]]);
  await ben.request(path, "POST", { body: "I knew it", parentID: prediction }, 201);
  await ben.request(path + "/" + prediction + "/reactions", "PUT", { emoji: "👏", enabled: true });
  await ben.request(path + "/" + prediction + "/reactions", "PUT", { emoji: "👏", enabled: true });
  await ben.request(path + "/" + prediction + "/reactions", "PUT", { emoji: "🙃", enabled: true }, 400);
  await ben.request(path + "/" + prediction + "/reactions", "PUT", { emoji: "📚", enabled: false });
  const caras = await cara.request(path);
  assert.deepEqual([caras.replies[prediction][0].concealed, caras.replies[prediction][0].body, caras.replies[prediction][0].kind], [true, "", "reply"]);
  assert.equal(caras.replies[spoiler][0].concealed, true);
  assert.deepEqual([byID(caras.moments)[prediction].reactions, byID(caras.moments)[prediction].replyCount], [[{ emoji: "👏", accountID: ben.id }], 1]);
  assert.equal((await cara.request(path + "?reveal=true")).replies[spoiler][0].body, "Wow");
  assert.equal((await cara.request(path + "/" + spoiler + "?reveal=true")).replies[0].body, "Wow");

  assert.equal((await ben.request(path + "/" + thought, "PATCH", { body: "Vandal" }, 403)).code, "author_required");
  assert.equal((await host.request(path + "/" + thought, "PATCH", { body: "Host rewrite" }, 403)).code, "author_required");
  assert.equal((await alice.request(path + "/" + prediction, "PATCH", { body: "Changed my mind" }, 409)).code, "prediction_locked");
  await alice.request(path + "/" + thought, "PATCH", { body: "Loving the opening, still." });
  const edited = byID((await ben.request(path)).moments)[thought];
  assert.deepEqual([edited.body, typeof edited.editedAt], ["Loving the opening, still.", "number"]);

  assert.deepEqual((await ben.request(path + "?kind=prediction")).moments.map(({ id }) => id), [prediction]);
  assert.deepEqual((await ben.request(path + "?upTo=" + part1)).moments.map(({ id }) => id), [thought]);
  await ben.request(path + "?upTo=" + elsewhere.checkpoints[0], "GET", undefined, 404);
  await ben.request(path + "?kind=reply", "GET", undefined, 400);
  assert.equal((await ben.request(path + "?before=garbage", "GET", undefined, 400)).code, "invalid_cursor");
  for (let index = 0; index < 20; index++) {
    await cara.request(path, "POST", { kind: "reaction", body: "Cara " + index }, 201);
    await ben.request(path, "POST", { kind: "thought", body: "Ben " + index }, 201);
  }
  const first = await ben.request(path);
  assert.deepEqual([first.moments.length, typeof first.before], [40, "string"]);
  const second = await ben.request(path + "?before=" + first.before);
  assert.deepEqual([second.moments.length, second.before], [3, null]);
  assert.equal(new Set([...first.moments, ...second.moments].map(({ id }) => id)).size, 43);

  await cara.request("blocks/" + alice.id, "PUT");
  assert.ok(!(await cara.request(path + "?reveal=true")).moments.some(({ authorID }) => authorID === alice.id));
  assert.ok(!(await alice.request(path)).moments.some(({ authorID }) => authorID === cara.id));
  await cara.request(path + "/" + thought, "GET", undefined, 404);
  await cara.request(path + "/" + thought + "/reactions", "PUT", { emoji: "📚", enabled: true }, 404);
  await cara.request(path + "/" + thought + "/report", "POST", { reason: "Probe" }, 404);
  await cara.request(path + "/" + thought + "/replies", "GET", undefined, 404);

  await ben.request(path + "/" + thought, "DELETE", undefined, 403);
  await alice.request("blocks/" + host.id, "PUT");
  await host.request(path + "/" + spoiler, "DELETE");
  const afterRemoval = await ben.request(path + "?reveal=true");
  assert.ok(!afterRemoval.moments.some(({ id }) => id === spoiler), "a member cannot shield a moment from the host by blocking");
  assert.equal(afterRemoval.replies[spoiler], undefined, "replies go with their moment");
  await alice.request(path + "/" + prediction, "DELETE");
  await ben.request(path + "/" + prediction, "GET", undefined, 404);

  const { id: rude } = await cara.request(path, "POST", { kind: "thought", body: "Rude remark", checkpointID: part2, isSpoiler: true }, 201);
  await ben.request(path + "/" + rude + "/report", "POST", { reason: "Rude" });
  await ben.request(path + "/" + rude + "/report", "POST", { reason: "Rude again" });
  await ben.request(path + "/" + crypto.randomUUID() + "/report", "POST", { reason: "Missing" }, 404);
  assert.equal((await ben.request(club.path + "/moment-reports", "GET", undefined, 403)).code, "host_required");
  await otherHost.request(club.path + "/moment-reports", "GET", undefined, 404);
  const reports = await host.request(club.path + "/moment-reports");
  assert.equal(reports.length, 1);
  assert.deepEqual([reports[0].momentID, reports[0].reporterName, reports[0].moment.body, reports[0].moment.gate, reports[0].moment.authorName, reports[0].moment.readTitle],
    [rude, "Ben", "Rude remark", "spoiler", "Cara", "Readers Book"]);
  await otherHost.request(club.path + "/moment-reports/" + reports[0].id, "POST", { removeMoment: true }, 404);
  await host.request(club.path + "/moment-reports/" + reports[0].id, "POST", { removeMoment: "yes" }, 400);
  await host.request(club.path + "/moment-reports/" + reports[0].id, "POST", { removeMoment: true });
  await ben.request(path + "/" + rude, "GET", undefined, 404);
  await host.request(club.path + "/moment-reports/" + reports[0].id, "POST", { removeMoment: false }, 404);
  assert.deepEqual(await host.request(club.path + "/moment-reports"), []);

  await host.request(club.path + "/members/" + cara.id, "DELETE");
  await cara.request(path, "GET", undefined, 404);
  await cara.request(path, "POST", { kind: "thought", body: "Still here?" }, 404);
  assert.equal((await ben.request(path)).moments.filter(({ authorID }) => authorID === cara.id).length, 20, "a former member's moments stay");
  await admin.request("admin/accounts/" + cara.id, "PATCH", { disabled: true });
  assert.equal((await ben.request(path)).moments.filter(({ authorID }) => authorID === cara.id).length, 0, "a disabled account's moments disappear at once");
  const { id: lateGuess } = await ben.request(path, "POST", { kind: "prediction", body: "Sequel bait", checkpointID: part2 }, 201);
  assert.equal(byID((await alice.request(path)).moments)[lateGuess].concealed, true);
  await host.request(club.path + "/reads", "POST", { title: "Next", checkpoints: [] }, 201);
  const archived = await alice.request(path);
  assert.equal(archived.archived, true);
  assert.deepEqual([byID(archived.moments)[lateGuess].concealed, byID(archived.moments)[lateGuess].body], [false, "Sequel bait"], "closing the read reveals predictions");
  assert.equal((await ben.request(path, "POST", { kind: "thought", body: "Late" }, 409)).code, "read_archived");
  assert.equal((await alice.request(path + "/" + thought, "PATCH", { body: "Late edit" }, 409)).code, "read_archived");
  await alice.request(path + "/" + thought, "DELETE");
  await ben.request(path + "/" + thought, "GET", undefined, 404);
});

test("replies page in plan order with an honest count, and blocked or disabled repliers drop out of both", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const members = [];
  for (const name of ["Alice", "Ben", "Cara", "Dan"]) members.push(await site.member(name));
  const club = await clubOf(host, "Readers");
  for (const account of members) await club.join(account);
  const path = club.readPath + "/moments";
  const { id: root } = await host.request(path, "POST", { kind: "thought", body: "Thread starter" }, 201);
  const replies = [];
  for (let index = 0; index < 14; index++) {
    for (const account of members) replies.push((await account.request(path, "POST", { body: `Reply ${replies.length}`, parentID: root }, 201)).id);
  }
  const detail = await host.request(path + "/" + root);
  assert.deepEqual([detail.replyCount, detail.replies.length, typeof detail.after], [56, 50, "string"]);
  assert.deepEqual(detail.replies.map(({ id }) => id), replies.slice(0, 50), "oldest first");
  const rest = await host.request(path + "/" + root + "/replies?after=" + detail.after);
  assert.deepEqual([rest.replyCount, rest.replies.map(({ id }) => id), rest.after], [56, replies.slice(50), null]);
  await host.request(path + "/" + root + "/replies?after=nonsense", "GET", undefined, 400);
  await host.request(path + "/" + replies[0] + "/replies", "GET", undefined, 404);
  const listed = await host.request(path);
  assert.deepEqual([byID(listed.moments)[root].replyCount, listed.replies[root].length], [56, 56]);
  const [alice, ben, cara, dan] = members;
  await ben.request(path + "/" + replies[2] + "/reactions", "PUT", { emoji: "❤️", enabled: true });
  assert.deepEqual((await host.request(path + "/" + root)).replies[2].reactions, [{ emoji: "❤️", accountID: ben.id }], "replies take reactions");
  await ben.request(path, "POST", { body: "Nested", parentID: replies[2] }, 404);
  await alice.request("blocks/" + ben.id, "PUT");
  assert.equal((await alice.request(path + "/" + root)).replyCount, 42, "blocked repliers are excluded from the count too");
  await site.admin.request("admin/accounts/" + cara.id, "PATCH", { disabled: true });
  assert.equal((await host.request(path + "/" + root)).replyCount, 42, "disabled repliers vanish");

  const dansReply = replies[3];
  await dan.request("blocks/" + host.id, "PUT");
  await dan.request(path + "/" + root, "GET", undefined, 404);
  await dan.request(path + "/" + root + "/replies", "GET", undefined, 404);
  await dan.request(path + "/" + replies[0], "GET", undefined, 404);
  await dan.request(path + "/" + replies[0] + "/reactions", "PUT", { emoji: "👏", enabled: true }, 404);
  await dan.request(path + "/" + replies[0] + "/report", "POST", { reason: "Probe" }, 404);
  await dan.request(path + "/" + dansReply, "PATCH", { body: "Edited blind" }, 404);
  assert.deepEqual((await dan.request(path)).moments, [], "a blocked root hides every reply beneath it");
  await dan.request("blocks/" + host.id, "DELETE");
  await dan.request(path + "/" + dansReply, "PATCH", { body: "Edited in the open" });

  const { id: alicesRoot } = await alice.request(path, "POST", { kind: "thought", body: "Second thread" }, 201);
  await ben.request(path, "POST", { body: "Blocked by Alice", parentID: alicesRoot }, 404);
  const { id: underAlice } = await dan.request(path, "POST", { body: "Under Alice", parentID: alicesRoot }, 201);
  await site.admin.request("admin/accounts/" + alice.id, "PATCH", { disabled: true });
  await dan.request(path + "/" + underAlice, "GET", undefined, 404);
  await dan.request(path + "/" + underAlice, "PATCH", { body: "Orphaned" }, 404);
  await host.request(path + "/" + underAlice + "/reactions", "PUT", { emoji: "👏", enabled: true }, 404);
  assert.ok(!(await host.request(path)).moments.some(({ id }) => id === alicesRoot), "a disabled root author hides the thread");
  await host.request(path + "/" + underAlice, "DELETE", undefined, undefined);
});

test("a member removed while their moment is still uploading cannot finish posting it", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const member = await site.member("Member");
  const club = await clubOf(host, "Readers");
  await club.join(member);
  const direct = new DatabaseSync(site.database);
  t.after(() => direct.close());
  const written = () => direct.prepare("SELECT COALESCE(sum(count), 0) AS n FROM request_limits WHERE key LIKE ?").get("write:" + member.id + ":%").n;
  const before = written();
  let pending;
  const finished = new Promise((resolve, reject) => {
    pending = httpRequest(origin(site.server) + "/v1/" + club.readPath + "/moments", { method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer " + member.token } }, (response) => {
      let text = "";
      response.on("data", (chunk) => { text += chunk; });
      response.on("end", () => resolve({ status: response.statusCode, body: JSON.parse(text) }));
    });
    pending.on("error", reject);
    pending.write("{\"kind\":\"thought\",");
  });
  for (let attempt = 0; written() === before; attempt++) {
    assert.ok(attempt < 400, "the pending request did not reach the authenticated route");
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  await host.request(club.path + "/members/" + member.id, "DELETE");
  pending.end("\"body\":\"Sneaky\"}");
  const outcome = await finished;
  assert.ok([404, 409].includes(outcome.status), JSON.stringify(outcome));
  assert.equal(direct.prepare("SELECT count(*) AS n FROM moments").get().n, 0);
});

test("the scrapbook of a finished read gathers featured, favorite and predicted moments live, never from a snapshot", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const alice = await site.member("Alice");
  const ben = await site.member("Ben");
  const cara = await site.member("Cara");
  const dan = await site.member("Dan");
  const stranger = await site.member("Stranger");
  const club = await clubOf(host, "Readers");
  for (const account of [alice, ben, cara, dan]) await club.join(account);
  const part2 = club.checkpoints[1];
  const path = club.readPath;

  assert.equal((await alice.request(path + "/scrapbook", "GET", undefined, 409)).code, "read_in_progress");
  const { id: nominationID } = await alice.request(club.path + "/nominations", "POST", { name: "Dune", author: "Frank Herbert" }, 201);
  const { id: runnerUp } = await ben.request(club.path + "/nominations", "POST", { name: "Emma", author: "Jane Austen" }, 201);
  const { id: pollID } = await host.request(club.path + "/polls", "POST", { name: "Next book", optionIDs: [nominationID, runnerUp] }, 201);
  await alice.request(club.path + "/polls/" + pollID + "/vote", "PUT", { nominationID });
  await ben.request(club.path + "/polls/" + pollID + "/vote", "PUT", { nominationID });
  await host.request(club.path + "/polls/" + pollID + "/close", "POST", {});

  const { id: loved } = await alice.request(path + "/moments", "POST", { kind: "quote", body: "Beautiful line.", quote: "It was the best of times." }, 201);
  const { id: guess } = await ben.request(path + "/moments", "POST", { kind: "prediction", body: "They reconcile.", checkpointID: part2 }, 201);
  const { id: twist } = await cara.request(path + "/moments", "POST", { kind: "thought", body: "That ending!", checkpointID: part2, isSpoiler: true }, 201);
  const { id: reply } = await ben.request(path + "/moments", "POST", { body: "Agreed", parentID: loved }, 201);
  for (const account of [ben, cara]) await account.request(path + "/moments/" + loved + "/reactions", "PUT", { emoji: "❤️", enabled: true });
  await alice.request(path + "/moments/" + twist + "/reactions", "PUT", { emoji: "😮", enabled: true });
  await club.complete(alice, part2);
  await club.complete(ben, part2);

  assert.equal((await alice.request(path + "/scrapbook/featured", "POST", { momentID: loved }, 403)).code, "host_required");
  await host.request(path + "/scrapbook/featured", "POST", { momentID: reply }, 400);
  await host.request(path + "/scrapbook/featured", "POST", { momentID: crypto.randomUUID() }, 404);
  await host.request(path + "/scrapbook/featured", "POST", { momentID: loved }, 201);
  await host.request(path + "/scrapbook/featured", "POST", { momentID: loved });
  await host.request(path + "/scrapbook/featured", "POST", { momentID: twist }, 201);
  const { book: linked } = await host.request(path + "/book", "PUT", { book: { title: "Readers Book", author: "An Author" } });
  await alice.request("social/posts", "POST", { kind: "review", body: "Loved it.", audience: "instance", bookID: linked.id, rating: 5 }, 201);
  await ben.request("social/posts", "POST", { kind: "review", body: "Secret opinion", audience: "private", bookID: linked.id, rating: 1 }, 201);
  await cara.request("social/posts", "POST", { kind: "review", body: "Only for followers", audience: "followers", bookID: linked.id, rating: 2 }, 201);
  await stranger.request("social/posts", "POST", { kind: "review", body: "Outsider take", audience: "instance", bookID: linked.id, rating: 3 }, 201);
  const { id: second } = await host.request(club.path + "/reads", "POST", { title: "Dune", author: "Frank Herbert", checkpoints: [], pollID }, 201);

  await stranger.request(path + "/scrapbook", "GET", undefined, 404);
  const book = await dan.request(path + "/scrapbook");
  assert.deepEqual([book.read.id, book.read.title, typeof book.read.closedAt, book.memberCount, book.completionCount, book.poll, book.canCurate],
    [club.read, "Readers Book", "number", 5, 2, null, false]);
  assert.deepEqual([book.book.id, book.book.title, book.reviewSummary], [linked.id, "Readers Book", { count: 1, average: 5 }]);
  assert.deepEqual(book.reviews.map(({ author, rating, body, concealed }) => [author.id, rating, body, concealed]), [[alice.id, 5, "Loved it.", false]], "private, followers-only and non-member reviews stay out");
  assert.ok(!JSON.stringify(book).includes("Secret opinion") && !JSON.stringify(book).includes("Only for followers") && !JSON.stringify(book).includes("Outsider"));
  assert.deepEqual(book.truncated, { predictions: false, timeline: false });
  assert.deepEqual((await ben.request(path + "/scrapbook")).reviews.map(({ author }) => author.id), [ben.id, alice.id], "authors see their own private review");
  assert.deepEqual(Object.fromEntries(book.featured.map(({ id, concealed, body }) => [id, [concealed, body]])), { [loved]: [false, "Beautiful line."], [twist]: [true, ""] });
  assert.deepEqual(book.favorites.map(({ id, reactionCount }) => [id, reactionCount]), [[loved, 2], [twist, 1]]);
  assert.deepEqual(book.predictions.map(({ id, body, concealed }) => [id, body, concealed]), [[guess, "They reconcile.", false]], "a closed read resolves predictions");
  assert.deepEqual(sorted(book.timeline.map(({ id }) => id)), sorted([loved, guess, twist]));
  assert.ok(!JSON.stringify(book).includes("That ending"));
  assert.equal(byID((await dan.request(path + "/scrapbook?reveal=true")).featured)[twist].body, "That ending!");
  assert.equal((await host.request(path + "/scrapbook")).canCurate, true);

  await dan.request("blocks/" + alice.id, "PUT");
  const blocked = await dan.request(path + "/scrapbook");
  assert.deepEqual(blocked.featured.map(({ id }) => id), [twist]);
  assert.ok(!blocked.timeline.some(({ id }) => id === loved) && !blocked.favorites.some(({ id }) => id === loved));
  assert.deepEqual([blocked.reviews, blocked.reviewSummary], [[], { count: 0, average: null }], "a block hides the review as well");
  await cara.request(path + "/moments/" + twist, "DELETE");
  assert.deepEqual((await ben.request(path + "/scrapbook")).featured.map(({ id }) => id), [loved], "a deleted moment leaves the scrapbook immediately");
  await host.request(path + "/scrapbook/featured/" + loved, "DELETE");
  assert.deepEqual((await ben.request(path + "/scrapbook")).featured, []);

  const secondPath = club.path + "/reads/" + second;
  const ids = [];
  for (let index = 0; index < 13; index++) ids.push((await host.request(secondPath + "/moments", "POST", { kind: "thought", body: "Highlight " + index }, 201)).id);
  for (const id of ids.slice(0, 12)) await host.request(secondPath + "/scrapbook/featured", "POST", { momentID: id }, 201);
  assert.equal((await host.request(secondPath + "/scrapbook/featured", "POST", { momentID: ids[12] }, 409)).code, "featured_limit");
  await host.request(club.path + "/reads", "POST", { title: "Third", checkpoints: [] }, 201);
  const dune = await ben.request(secondPath + "/scrapbook");
  assert.deepEqual([dune.completionCount, dune.featured.length, dune.poll.name, dune.poll.winner, dune.poll.votes, typeof dune.poll.closedAt, dune.book, dune.reviews, dune.reviewSummary],
    [null, 12, "Next book", { name: "Dune", author: "Frank Herbert" }, 2, "number", null, [], { count: 0, average: null }]);
});

test("reading sessions are scheduled by managers, joined by members, and lose presence on the server clock", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const alice = await site.member("Alice");
  const ben = await site.member("Ben");
  const stranger = await site.member("Stranger");
  const club = await clubOf(host, "Readers");
  await club.join(alice);
  await club.join(ben);
  const events = club.path + "/events";

  assert.equal((await alice.request(events, "POST", { title: "Chapter chat", startsAt: Date.now() + 3_600_000 }, 403)).code, "host_required");
  await host.request(events, "POST", { title: "Chapter chat" }, 400);
  await host.request(events, "POST", { title: "Chapter chat", startsAt: Date.now() + 3_600_000, durationMinutes: 5 }, 400);
  await host.request(events, "POST", { title: "Chapter chat", startsAt: Date.now() - 86_400_000 }, 400);
  await host.request(events, "POST", { title: "", startsAt: Date.now() + 3_600_000 }, 400);
  const startsAt = Date.now() + 3_600_000;
  const { id: upcoming } = await host.request(events, "POST", { title: "Chapter chat", description: "Bring tea", startsAt, durationMinutes: 45 }, 201);
  const { id: live } = await host.request(events, "POST", { title: "Live now", startsAt: Date.now() - 60_000, durationMinutes: 30 }, 201);
  const { id: ended } = await host.request(events, "POST", { title: "Ended", startsAt: Date.now() - 3_000_000, durationMinutes: 15 }, 201);

  await stranger.request(events, "GET", undefined, 404);
  await stranger.request(events + "/" + upcoming, "GET", undefined, 404);
  const list = await alice.request(events);
  assert.equal(typeof list.serverTime, "number");
  assert.deepEqual(list.events.map(({ id, status }) => [id, status]), [[live, "live"], [upcoming, "scheduled"]], "ended sessions leave the default list");
  assert.deepEqual((await alice.request(events + "?past=true")).events.find(({ id }) => id === ended).status, "ended");
  const detail = await alice.request(events + "/" + upcoming);
  assert.deepEqual([detail.title, detail.description, detail.startsAt, detail.endsAt, detail.durationMinutes, detail.status, detail.rsvp, detail.myRSVP, detail.presenceCount, detail.participants, detail.present],
    ["Chapter chat", "Bring tea", startsAt, startsAt + 45 * 60_000, 45, "scheduled", { going: 0, maybe: 0, declined: 0 }, null, 0, [], []]);
  assert.deepEqual([detail.discussion, typeof detail.serverTime, detail.createdBy], [{ clubID: club.id, readID: club.read, threadID: "general" }, "number", host.id]);

  await alice.request(events + "/" + upcoming + "/rsvp", "PUT", { status: "going" });
  await ben.request(events + "/" + upcoming + "/rsvp", "PUT", { status: "maybe" });
  await ben.request(events + "/" + upcoming + "/rsvp", "PUT", { status: "perhaps" }, 400);
  await alice.request(events + "/" + crypto.randomUUID() + "/rsvp", "PUT", { status: "going" }, 404);
  await stranger.request(events + "/" + upcoming + "/rsvp", "PUT", { status: "going" }, 404);
  let seen = await alice.request(events + "/" + upcoming);
  assert.deepEqual([seen.rsvp, seen.myRSVP], [{ going: 1, maybe: 1, declined: 0 }, "going"]);
  assert.deepEqual(seen.participants.map(({ accountID, name, status }) => [accountID, name, status]), [[alice.id, "Alice", "going"], [ben.id, "Ben", "maybe"]]);
  await ben.request("blocks/" + alice.id, "PUT");
  seen = await ben.request(events + "/" + upcoming);
  assert.deepEqual([seen.rsvp.going, seen.participants.map(({ accountID }) => accountID)], [0, [ben.id]], "blocked members are hidden from each other");
  assert.deepEqual((await alice.request(events + "/" + upcoming)).participants.map(({ accountID }) => accountID), [alice.id]);
  await ben.request("blocks/" + alice.id, "DELETE");

  assert.equal((await alice.request(events + "/" + upcoming + "/presence", "PUT", undefined, 409)).code, "session_not_live");
  assert.equal((await alice.request(events + "/" + ended + "/presence", "PUT", undefined, 409)).code, "session_not_live");
  await alice.request(events + "/" + crypto.randomUUID() + "/presence", "PUT", undefined, 404);
  const joined = await alice.request(events + "/" + live + "/presence", "PUT");
  assert.equal(joined.expiresAt - joined.serverTime, 90_000);
  await ben.request(events + "/" + live + "/presence", "PUT");
  seen = await ben.request(events + "/" + live);
  assert.deepEqual([seen.presenceCount, sorted(seen.present.map(({ accountID }) => accountID)), typeof seen.present[0].expiresAt], [2, sorted([alice.id, ben.id]), "number"]);
  assert.equal((await ben.request(events)).events.find(({ id }) => id === live).presenceCount, 2);
  await alice.request(events + "/" + live + "/presence", "DELETE");
  assert.equal((await ben.request(events + "/" + live)).presenceCount, 1);
  const direct = new DatabaseSync(site.database);
  t.after(() => direct.close());
  direct.prepare("UPDATE event_presence SET expires_at = ? WHERE account_id = ?").run(Date.now() - 1, ben.id);
  seen = await alice.request(events + "/" + live);
  assert.deepEqual([seen.presenceCount, seen.present], [0, []], "presence lapses without a heartbeat");
  const { epoch } = await ben.request(club.readPath + "/sharing", "PUT", { enabled: true, presence: true });
  await ben.request(club.readPath + "/progress", "PUT", { epoch, fraction: 0.5, observedAt: Date.now(), active: true });
  assert.equal((await alice.request(events + "/" + live)).presenceCount, 0, "reading presence never becomes session presence");

  await ben.request(events + "/" + live + "/presence", "PUT");
  await host.request(club.path + "/members/" + ben.id, "DELETE");
  seen = await alice.request(events + "/" + upcoming);
  assert.deepEqual([seen.rsvp.maybe, seen.participants.length], [0, 1], "a removed member's RSVP disappears");
  assert.equal((await alice.request(events + "/" + live)).presenceCount, 0);
  await ben.request(events + "/" + live + "/presence", "PUT", undefined, 404);
  await ben.request(events + "/" + live + "/presence", "DELETE", undefined, 404);
  const dan = await site.member("Dan");
  await club.join(dan);
  await dan.request(events + "/" + upcoming + "/rsvp", "PUT", { status: "declined" });
  await dan.request(events + "/" + live + "/presence", "PUT");
  seen = await alice.request(events + "/" + upcoming);
  assert.deepEqual([seen.rsvp.declined, (await alice.request(events + "/" + live)).presenceCount], [1, 1]);
  await admin.request("admin/accounts/" + dan.id, "PATCH", { disabled: true });
  seen = await alice.request(events + "/" + upcoming);
  assert.deepEqual([seen.rsvp.declined, seen.participants.map(({ accountID }) => accountID), (await alice.request(events + "/" + live)).presenceCount], [0, [alice.id], 0],
    "a disabled account leaves RSVPs and presence immediately");

  assert.equal((await alice.request(events + "/" + upcoming, "PATCH", { title: "Hijack" }, 403)).code, "host_required");
  await host.request(events + "/" + upcoming, "PATCH", { durationMinutes: 1000 }, 400);
  await host.request(events + "/" + upcoming, "PATCH", {}, 400);
  await host.request(events + "/" + upcoming, "PATCH", { title: "Chapter chat, part two", durationMinutes: 60 });
  seen = await alice.request(events + "/" + upcoming);
  assert.deepEqual([seen.title, seen.description, seen.endsAt], ["Chapter chat, part two", "Bring tea", startsAt + 3_600_000]);
  await host.request(events + "/" + crypto.randomUUID(), "PATCH", { title: "Nothing" }, 404);
  assert.ok((await alice.request(club.path)).activity.some(({ kind, label }) => kind === "sessionScheduled" && label === "Chapter chat"));
  const inbox = (await alice.request("notifications")).notifications;
  assert.deepEqual([inbox.filter(({ kind }) => kind === "club_event").length, inbox.filter(({ kind }) => kind === "club_event_changed").length], [3, 1]);
  assert.ok(inbox.every(({ clubID, actor }) => clubID === club.id && actor.id === host.id));
  assert.ok(!JSON.stringify(inbox).includes("Chapter chat"), "notifications carry generic titles only");
  assert.equal((await host.request("notifications")).notifications.length, 0, "the scheduling host is not notified");
  await alice.request("me/notifications/mutes/" + club.id, "PUT");
  const { id: muted } = await host.request(events, "POST", { title: "Muted", startsAt: Date.now() + 7_200_000 }, 201);
  assert.equal((await alice.request("notifications")).notifications.filter(({ kind }) => kind === "club_event").length, 3, "a muted club stays quiet");
  assert.equal((await alice.request(events + "/" + ended, "DELETE", undefined, 403)).code, "host_required");
  await host.request(events + "/" + ended, "DELETE");
  await alice.request(events + "/" + ended, "GET", undefined, 404);
  await admin.request(events + "/" + live, "DELETE");
  assert.deepEqual((await alice.request(events)).events.map(({ id }) => id), [upcoming, muted]);
  const remaining = (await alice.request("notifications")).notifications;
  assert.deepEqual([remaining.filter(({ kind }) => kind === "club_event").length, remaining.filter(({ kind }) => kind === "club_event_changed").length], [1, 1],
    "cancelled sessions take their notifications with them");
});

test("calendar downloads need membership, carry no tokens, and escape and fold content lines per RFC 5545", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const alice = await site.member("Alice");
  const stranger = await site.member("Stranger");
  const club = await clubOf(host, "Readers");
  await club.join(alice);
  const startsAt = Math.ceil(Date.now() / 60_000) * 60_000 + 86_400_000;
  const title = "Tea; biscuits, and \\ backslashes";
  const accents = "é".repeat(60) + "📚".repeat(10);
  const description = "Line one\rCR only\nLF\r\nCRLF, with commas; semicolons " + accents;
  const { id } = await host.request(club.path + "/events", "POST", { title, description, startsAt, durationMinutes: 90 }, 201);
  const download = async (account, path, expected = 200) => {
    const response = await fetch(origin(site.server) + "/v1/" + path, { headers: { Authorization: "Bearer " + account.token } });
    assert.equal(response.status, expected, path);
    return response;
  };
  const single = club.path + "/events/" + id + "/calendar.ics";

  await download(stranger, single, 404);
  await download(alice, club.path + "/events/" + crypto.randomUUID() + "/calendar.ics", 404);
  assert.equal((await fetch(origin(site.server) + "/v1/" + single + "?token=" + alice.token)).status, 401, "query tokens are not a credential");
  const response = await download(alice, single);
  assert.equal(response.headers.get("content-type"), "text/calendar; charset=utf-8");
  assert.match(response.headers.get("content-disposition"), /^attachment; filename="session\.ics"$/u);
  assert.equal(response.headers.get("cache-control"), "no-store");
  const body = await response.text();
  assert.ok(body.endsWith("END:VCALENDAR\r\n"));
  assert.equal(body.split("\n").length, body.split("\r\n").length, "every line feed is part of a CRLF");
  assert.equal(body.split("\r").length, body.split("\r\n").length, "no bare carriage return survives");
  const lines = body.split("\r\n");
  for (const line of lines) assert.ok(Buffer.byteLength(line) <= 75, "line exceeds 75 octets: " + line);
  const unfolded = body.replace(/\r\n /gu, "");
  assert.ok(unfolded.includes("\r\nSUMMARY:Tea\\; biscuits\\, and \\\\ backslashes\r\n"));
  assert.ok(unfolded.includes("\r\nDESCRIPTION:Line one\\nCR only\\nLF\\nCRLF\\, with commas\\; semicolons " + accents + "\r\n"), "multibyte text survives folding");
  const stamp = (ms) => new Date(ms).toISOString().replace(/[-:]/gu, "").replace(/\.\d{3}/u, "");
  assert.ok(unfolded.includes("\r\nDTSTART:" + stamp(startsAt) + "\r\n") && unfolded.includes("\r\nDTEND:" + stamp(startsAt + 90 * 60_000) + "\r\n"));
  assert.ok(unfolded.includes("\r\nUID:" + id + "@"));
  assert.ok(!body.includes(alice.token) && !body.includes(host.token));

  const all = await (await download(alice, club.path + "/events/calendar.ics")).text();
  assert.equal(all.split("BEGIN:VEVENT").length - 1, 1);
  assert.ok(all.includes("X-WR-CALNAME:Readers\r\n"));
  await download(stranger, club.path + "/events/calendar.ics", 404);
});

test("edition mappings are saved per member, validated against the read's checkpoints, and never shared", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const otherHost = await site.host("Other Host");
  const alice = await site.member("Alice");
  const ben = await site.member("Ben");
  const club = await clubOf(host, "Readers");
  const elsewhere = await clubOf(otherHost, "Elsewhere");
  await club.join(alice);
  await club.join(ben);
  const [part1, part2] = club.checkpoints;
  const path = club.readPath + "/edition";

  assert.equal(await alice.request(path), null);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: crypto.randomUUID(), page: 40 }] }, 400);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: elsewhere.checkpoints[0], page: 40 }] }, 400);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: part1, page: 0 }] }, 400);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: part1, audioSeconds: -1 }] }, 400);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: part1 }, { checkpointID: part1 }] }, 400);
  await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: ["not an object"] }, 400);
  await alice.request(path, "PUT", { label: "", checkpoints: [] }, 400);
  await alice.request(path, "PUT", { label: "Too many", checkpoints: Array.from({ length: 25 }, () => ({ checkpointID: part1 })) }, 400);
  const saved = await alice.request(path, "PUT", { label: "Penguin paperback", checkpoints: [{ checkpointID: part2, page: 240, chapter: "Twelve" }, { checkpointID: part1, page: 98 }] });
  assert.deepEqual([saved.label, typeof saved.updatedAt, saved.checkpoints], ["Penguin paperback", "number",
    [{ checkpointID: part1, chapter: null, page: 98, audioSeconds: null }, { checkpointID: part2, chapter: "Twelve", page: 240, audioSeconds: null }]], "mapped checkpoints come back in plan order");
  assert.deepEqual(await alice.request(path), saved);
  assert.equal(await ben.request(path), null, "mappings are private");
  assert.equal((await admin.request(path, "GET", undefined, 403)).code, "membership_required");
  assert.deepEqual((await alice.request(club.readPath + "/moments")).viewer.edition, saved);
  assert.equal((await ben.request(club.readPath + "/moments")).viewer.edition, null);
  const replaced = await alice.request(path, "PUT", { label: "Audible unabridged", checkpoints: [{ checkpointID: part1, audioSeconds: 5400 }] });
  assert.deepEqual([replaced.label, replaced.checkpoints], ["Audible unabridged", [{ checkpointID: part1, chapter: null, page: null, audioSeconds: 5400 }]]);
  await alice.request(elsewhere.path + "/reads/" + club.read + "/edition", "GET", undefined, 404);
  await otherHost.request(elsewhere.path + "/reads/" + club.read + "/edition", "GET", undefined, 404);

  await host.request(club.path + "/reads", "POST", { title: "Next", checkpoints: [] }, 201);
  assert.deepEqual((await alice.request(path, "PUT", { label: "Audible unabridged", checkpoints: [] })).checkpoints, [], "archived reads keep accepting mappings");
  await alice.request(path, "DELETE");
  assert.equal(await alice.request(path), null);
  await host.request(club.path + "/members/" + ben.id, "DELETE");
  await ben.request(path, "GET", undefined, 404);
});
