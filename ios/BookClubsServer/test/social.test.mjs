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
import worker from "../src/worker.mjs";

// Runs one request straight through the worker on a database proxy that fires `between` right after the first read matching `marker`,
// so a concurrent change lands between a route's lookup and its guarded write.
async function interleaved(database, token, path, method, body, marker, between) {
  const DB = openDatabase(database);
  let fired = false;
  const proxy = {
    prepare(sql) {
      const statement = DB.prepare(sql);
      return { bind(...values) {
        const bound = statement.bind(...values);
        return { ...bound, first: async () => {
          const row = await bound.first();
          if (!fired && sql.includes(marker)) {
            fired = true;
            await between();
          }
          return row;
        } };
      } };
    },
    batch: (statements) => DB.batch(statements),
  };
  try {
    const response = await worker.fetch(new Request("http://club.invalid/v1/" + path, { method,
      headers: { Authorization: "Bearer " + token, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body) }), { DB: proxy });
    assert.ok(fired, "the interleaving point was reached");
    return { status: response.status, body: await response.json() };
  } finally {
    DB.close();
  }
}

const origin = (server) => "http://127.0.0.1:" + server.address().port;
const close = (server) => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
const passwords = createPasswordService({ cost: 12 });
const operator = { name: "Operator", username: "operator", password: "an operator passphrase" };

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
  const directory = await mkdtemp(join(tmpdir(), "book-club-social-"));
  const database = join(directory, "club.sqlite");
  const setup = openDatabase(database);
  const bootstrap = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const server = await startServer({ port: 0, database, passwords, registration: "open" });
  const signedIn = await client(server)("sessions", "POST", operator, 201);
  const admin = { ...signedIn, id: bootstrap.id, request: client(server, signedIn.token) };
  const direct = new DatabaseSync(database);
  t.after(async () => {
    direct.close();
    if (server.listening) await close(server);
    await rm(directory, { recursive: true, force: true });
  });
  const member = async (name) => {
    const username = name.toLowerCase().replace(/[^a-z0-9]/gu, "-");
    const created = await client(server)("accounts", "POST", { name, username, password: name + " has a passphrase" }, 201);
    return { ...created, id: created.account.id, username, request: client(server, created.token) };
  };
  const host = async (name) => {
    const account = await member(name);
    await admin.request("admin/accounts/" + account.id, "PATCH", { role: "host" });
    return account;
  };
  return { server, database, direct, admin, member, host };
}

async function clubOf(host, name = "Readers") {
  const { id } = await host.request("clubs", "POST", { name, read: { title: name + " Book", checkpoints: [{ label: "Part 1" }] } }, 201);
  const detail = await host.request("clubs/" + id);
  const read = detail.reads[0].id;
  const join = async (account) => account.request("clubs/join", "POST", { code: (await host.request("clubs/" + id + "/invite", "POST")).code });
  return { id, path: "clubs/" + id, read, readPath: "clubs/" + id + "/reads/" + read, join };
}

const ids = (list) => list.map(({ id }) => id).sort();
const post = (account, body, audience = "instance", extra = {}) => account.request("social/posts", "POST", { kind: "update", body, audience, ...extra }, 201);

test("profiles are opt-in presets, keep display names in sync, and vanish for blocked or disabled people", async (t) => {
  const site = await lab(t);
  const alice = await site.member("Alice");
  const bob = await site.member("Bob");
  const carol = await site.member("Carol");
  const defaults = await alice.request("me/profile");
  assert.deepEqual(defaults.avatar, { icon: "initials", palette: "ember" });
  assert.deepEqual([defaults.discoverable, defaults.approveFollows, defaults.isSelf, defaults.requests, defaults.counts], [false, true, true, 0, { followers: 0, following: 0, posts: 0 }]);
  assert.equal(defaults.username, "alice");

  await alice.request("me/profile", "PATCH", { avatar: { icon: "dragon", palette: "ember" } }, 400);
  await alice.request("me/profile", "PATCH", { avatar: { icon: "owl", palette: "http://evil.example/x.png" } }, 400);
  await alice.request("me/profile", "PATCH", { genres: Array(9).fill("Fantasy") }, 400);
  await alice.request("me/profile", "PATCH", { bio: "x".repeat(301) }, 400);
  await alice.request("me/profile", "PATCH", { name: "Two\nLines" }, 400);
  await alice.request("me/profile", "PATCH", { discoverable: "yes" }, 400);
  await alice.request("me/profile", "PATCH", {}, 400);
  const updated = await alice.request("me/profile", "PATCH", { name: "Alice Reads", bio: "Mostly mysteries", avatar: { icon: "owl", palette: "moss" },
    genres: ["Mystery", "mystery", "Fantasy"], discoverable: true });
  assert.deepEqual([updated.name, updated.genres, updated.avatar], ["Alice Reads", ["Mystery", "Fantasy"], { icon: "owl", palette: "moss" }]);
  assert.equal((await alice.request("me")).name, "Alice Reads", "the profile name is the account display name");
  assert.equal((await alice.request("me")).role, "member", "a profile never changes the role");

  assert.deepEqual(ids((await bob.request("people?q=ali")).people), [alice.id]);
  assert.deepEqual((await bob.request("people?q=bo")).people, [], "people who did not opt in are not searchable");
  await bob.request("people?q=a", "GET", undefined, 400);
  await bob.request("people", "GET", undefined, 400);
  const seen = await bob.request("profiles/" + alice.id);
  assert.deepEqual([seen.isSelf, seen.requests, seen.relationship, seen.username], [false, undefined, { following: "none", followedBy: "none", blocked: false }, "alice"]);
  assert.ok(!("hasPassword" in seen) && !("role" in seen) && !("canHost" in seen), "no login or grant details on a profile");
  await bob.request("profiles/" + alice.id + "/shelf");
  await bob.request("profiles/" + crypto.randomUUID(), "GET", undefined, 404);

  await bob.request("me/profile", "PATCH", { discoverable: true });
  await bob.request("blocks/" + alice.id, "PUT");
  assert.equal((await bob.request("profiles/" + alice.id, "GET", undefined, 404)).code, "profile_unavailable");
  assert.equal((await alice.request("profiles/" + bob.id, "GET", undefined, 404)).code, "profile_unavailable");
  assert.deepEqual((await alice.request("people?q=bob")).people, []);
  assert.deepEqual(ids((await bob.request("me/blocks")).blocked), [alice.id]);
  await bob.request("blocks/" + alice.id, "DELETE");
  assert.equal((await alice.request("profiles/" + bob.id)).id, bob.id);

  await carol.request("me/profile", "PATCH", { discoverable: true });
  await site.admin.request("admin/accounts/" + carol.id, "PATCH", { disabled: true });
  await alice.request("profiles/" + carol.id, "GET", undefined, 404);
  assert.deepEqual((await alice.request("people?q=carol")).people, []);
  assert.equal((await site.admin.request("profiles/" + alice.id)).bio, "Mostly mysteries");
});

test("follows need approval, and blocks, rejections and removals revoke followers-only content and notifications", async (t) => {
  const site = await lab(t);
  const alice = await site.member("Alice");
  const bob = await site.member("Bob");
  const carol = await site.member("Carol");
  assert.equal((await bob.request("profiles/" + bob.id + "/follow", "POST", undefined, 400)).code, "self_follow");
  await bob.request("profiles/" + crypto.randomUUID() + "/follow", "POST", undefined, 404);
  assert.equal((await bob.request("profiles/" + alice.id + "/follow", "POST")).state, "pending");
  assert.equal((await bob.request("profiles/" + alice.id + "/follow", "POST")).state, "pending");
  assert.deepEqual(ids((await alice.request("me/follows")).requests), [bob.id]);
  assert.deepEqual(ids((await bob.request("me/follows")).outgoing), [alice.id]);
  assert.equal((await alice.request("me/profile")).requests, 1);
  const inbox = await alice.request("notifications");
  assert.deepEqual([inbox.unreadCount, inbox.notifications[0].kind, inbox.notifications[0].actor.id], [1, "follow_request", bob.id]);
  assert.ok(!("body" in inbox.notifications[0]), "notifications carry no snippet");

  const { id: followersPost } = await post(alice, "For followers", "followers");
  const { id: instancePost } = await post(alice, "For everyone", "instance");
  assert.deepEqual(ids((await bob.request("social/feed")).posts), [instancePost]);
  assert.deepEqual(ids((await bob.request("profiles/" + alice.id + "/posts")).posts), [instancePost]);
  assert.equal((await bob.request("profiles/" + alice.id)).counts.posts, 1);
  await bob.request("social/posts/" + followersPost, "GET", undefined, 404);
  await site.admin.request("social/posts/" + followersPost, "GET", undefined, 404, "administrators are not in a followers audience");

  await carol.request("me/followers/" + bob.id, "PUT", { accepted: true }, 404);
  await alice.request("me/followers/" + bob.id, "PUT", { accepted: false }, 400);
  await alice.request("me/followers/" + bob.id, "PUT", { accepted: true });
  await alice.request("me/followers/" + bob.id, "PUT", { accepted: true }, 404);
  assert.deepEqual(ids((await bob.request("me/follows")).following), [alice.id]);
  assert.deepEqual(ids((await alice.request("me/follows")).followers), [bob.id]);
  assert.equal((await alice.request("notifications")).notifications.length, 0, "an answered request leaves the inbox");
  const accepted = (await bob.request("notifications")).notifications;
  assert.deepEqual(accepted.map(({ kind }) => kind), ["follow_accepted"]);
  assert.deepEqual((await bob.request("profiles/" + alice.id)).relationship, { following: "accepted", followedBy: "none", blocked: false });
  assert.deepEqual((await alice.request("profiles/" + bob.id)).relationship, { following: "none", followedBy: "accepted", blocked: false });
  assert.equal((await bob.request("profiles/" + alice.id)).counts.followers, 1);
  assert.deepEqual(ids((await bob.request("social/feed?filter=following")).posts), [followersPost, instancePost].sort());
  assert.equal((await bob.request("social/posts/" + followersPost)).post.body, "For followers");

  const { id: reply } = await bob.request("social/posts/" + followersPost + "/comments", "POST", { body: "Me too" }, 201);
  assert.deepEqual((await alice.request("notifications")).notifications.map(({ kind, postID }) => [kind, postID]), [["reply", reply]]);
  await bob.request("social/posts/" + reply + "/reaction", "PUT", { emoji: "📚", enabled: true });
  await alice.request("me/followers/" + bob.id, "DELETE");
  await alice.request("me/followers/" + bob.id, "DELETE", undefined, 404);
  await bob.request("social/posts/" + followersPost, "GET", undefined, 404);
  await bob.request("social/posts/" + reply, "GET", undefined, 404, "a member's own reply disappears with the root");
  await bob.request("social/posts/" + reply + "/reaction", "PUT", { emoji: "❤️", enabled: true }, 404);
  await bob.request("social/posts/" + reply + "/reaction", "PUT", { emoji: "📚", enabled: true }, 404, "re-asserting an old reaction needs current visibility too");
  await bob.request("social/posts/" + reply, "PATCH", { body: "Edited after removal" }, 404);
  await bob.request("social/posts/" + reply + "/report", "POST", { reason: "probe" }, 404);
  assert.deepEqual((await bob.request("notifications")).notifications, [], "a stale acceptance is no longer shown");
  assert.equal((await alice.request("social/posts/" + followersPost)).comments[0].body, "Me too", "the author still sees the reply");
  assert.equal((await alice.request("social/posts/" + followersPost)).post.replyCount, 1);

  assert.equal((await bob.request("profiles/" + alice.id + "/follow", "POST")).state, "pending");
  assert.equal((await alice.request("notifications")).notifications.filter(({ kind }) => kind === "follow_request").length, 1, "a fresh request notifies again");
  await alice.request("me/followers/" + bob.id, "DELETE");
  assert.deepEqual((await bob.request("me/follows")).outgoing, []);
  assert.equal((await alice.request("notifications")).notifications.filter(({ kind }) => kind === "follow_request").length, 0);
  assert.equal((await bob.request("profiles/" + alice.id + "/follow", "POST")).state, "pending");
  await bob.request("profiles/" + alice.id + "/follow", "DELETE");
  assert.deepEqual((await alice.request("me/follows")).requests, []);

  await carol.request("me/profile", "PATCH", { approveFollows: false });
  assert.equal((await bob.request("profiles/" + carol.id + "/follow", "POST")).state, "accepted");
  assert.deepEqual((await carol.request("notifications")).notifications.map(({ kind }) => kind), ["follow"]);
  await carol.request("blocks/" + bob.id, "PUT");
  assert.deepEqual((await bob.request("me/follows")).following, []);
  assert.deepEqual((await carol.request("me/follows")).followers, []);
  assert.deepEqual((await carol.request("notifications")).notifications, []);
  await bob.request("profiles/" + carol.id + "/follow", "POST", undefined, 404);
  await carol.request("blocks/" + bob.id, "DELETE");
  assert.deepEqual((await bob.request("me/follows")).following, [], "unblocking does not restore a follow");
  assert.equal((await bob.request("profiles/" + carol.id)).relationship.following, "none");

  const dave = await site.member("Dave");
  assert.equal((await bob.request("profiles/" + dave.id + "/follow", "POST")).state, "pending");
  await site.admin.request("admin/accounts/" + dave.id, "PATCH", { disabled: true });
  await bob.request("profiles/" + dave.id + "/follow", "POST", undefined, 404, "a disabled target reveals no relationship");
  assert.deepEqual((await bob.request("me/follows")).outgoing, []);
});

test("books match conservatively, only their curator or an administrator edits them, and the book page is viewer-scoped", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const other = await site.host("Other Host");
  const member = await site.member("Member");
  const outsider = await site.member("Outsider");
  const dune = await member.request("books", "POST", { title: "Dune", author: "Frank Herbert" }, 201);
  assert.equal((await member.request("books", "POST", { title: "  dune ", author: "frank herbert" })).id, dune.id);
  assert.equal((await member.request("books", "POST", { title: "Düne", author: "Frank  Herbert" })).id, dune.id, "diacritics and spacing normalize");
  const titleOnly = await member.request("books", "POST", { title: "Dune" }, 201);
  assert.notEqual(titleOnly.id, dune.id, "a title-only book never merges into an authored one");
  assert.equal((await member.request("books", "POST", { title: "Dune" })).id, titleOnly.id);
  const austen = await member.request("books", "POST", { title: "Pride and Prejudice", author: "Jane Austen", isbn: "0-14-143958-0" }, 201);
  assert.equal(austen.isbn, "9780141439587", "ISBN-10 is stored as ISBN-13");
  assert.equal((await member.request("books", "POST", { title: "Pride & Prejudice (Penguin)", author: "Austen, Jane", isbn: "9780141439587" })).id, austen.id, "a known ISBN wins");
  assert.equal((await member.request("books", "POST", { title: "Pride and Prejudice", author: "Jane Austen" })).id, austen.id, "no identifier never conflicts");
  const hardback = await member.request("books", "POST", { title: "Pride and Prejudice", author: "Jane Austen", isbn: "9780679783268" }, 201);
  assert.notEqual(hardback.id, austen.id, "a different ISBN with the same title and author is a separate edition");
  assert.equal((await member.request("books", "POST", { title: "Pride and Prejudice", author: "Jane Austen", isbn: "1234567890" }, 400)).code, "invalid_isbn");
  await member.request("books", "POST", { title: "" }, 400);
  await member.request("books", "POST", { author: "Nobody" }, 400);
  assert.deepEqual(ids((await member.request("books?q=prejudice")).books), [austen.id, hardback.id].sort());

  const hostBook = await host.request("books", "POST", { title: "Emma", author: "Jane Austen" }, 201);
  assert.equal((await member.request("books/" + dune.id, "PATCH", { title: "Dune (Chronicles)" }, 403)).code, "host_required");
  assert.equal((await host.request("books/" + dune.id, "PATCH", { title: "Dune (Chronicles)" }, 403)).code, "host_required", "hosts do not edit records they did not add");
  assert.equal((await other.request("books/" + hostBook.id, "PATCH", { title: "Emma!" }, 403)).code, "host_required");
  assert.equal((await host.request("books/" + hostBook.id, "PATCH", { isbn: "9780141439587" }, 409)).code, "book_conflict");
  assert.equal((await host.request("books/" + hostBook.id, "PATCH", { author: "J. Austen" })).author, "J. Austen");
  assert.equal((await site.admin.request("books/" + dune.id, "PATCH", { title: "Dune" })).title, "Dune");
  assert.deepEqual([(await host.request("books/" + hostBook.id)).canEdit, (await host.request("books/" + dune.id)).canEdit, (await member.request("books/" + hostBook.id)).canEdit,
    (await site.admin.request("books/" + dune.id)).canLink], [true, false, false, true]);

  await host.request("books/" + austen.id + "/editions", "PUT", { editionID: hardback.id }, 403);
  await site.admin.request("books/" + austen.id + "/editions", "PUT", { editionID: austen.id }, 400);
  await site.admin.request("books/" + austen.id + "/editions", "PUT", { editionID: crypto.randomUUID() }, 404);
  await member.request("me/shelf/" + hardback.id, "PUT", { status: "finished", audience: "instance" });
  const { id: hardbackReview } = await member.request("social/posts", "POST", { kind: "review", body: "Lovely binding", audience: "instance", bookID: hardback.id, rating: 5 }, 201);
  await site.admin.request("books/" + austen.id + "/editions", "PUT", { editionID: hardback.id });
  await site.admin.request("books/" + austen.id + "/editions", "PUT", { editionID: hardback.id }, 200, "linking is idempotent");
  const page = await outsider.request("books/" + hardback.id);
  assert.deepEqual([page.book.id, page.requested, ids(page.editions)], [austen.id, hardback.id, [hardback.id]]);
  assert.deepEqual([page.reviewSummary, ids(page.posts), page.readers.map(({ person }) => person.id)], [{ count: 1, average: 5 }, [hardbackReview], [member.id]], "edition shelves and posts show on the page");
  assert.equal((await member.request("books/" + austen.id)).shelf.book.id, hardback.id);
  assert.equal((await site.admin.request("books/" + hardback.id + "/editions", "PUT", { editionID: dune.id }, 409)).code, "edition_conflict");
  assert.equal((await site.admin.request("books/" + dune.id + "/editions", "PUT", { editionID: austen.id }, 409)).code, "edition_conflict");
  await site.admin.request("books/" + austen.id + "/editions/" + hardback.id, "DELETE");
  assert.deepEqual((await outsider.request("books/" + hardback.id)).editions, []);
  assert.equal((await outsider.request("books/" + hardback.id)).book.id, hardback.id);

  const club = await clubOf(host, "Evening");
  await club.join(member);
  await member.request(club.readPath + "/book", "PUT", { bookID: dune.id }, 403);
  await outsider.request(club.readPath + "/book", "PUT", { bookID: dune.id }, 404);
  await host.request(club.readPath + "/book", "PUT", {}, 400);
  await host.request(club.readPath + "/book", "PUT", { bookID: crypto.randomUUID() }, 404);
  assert.equal((await host.request(club.readPath + "/book", "PUT", { bookID: dune.id })).book.id, dune.id);
  assert.equal((await member.request(club.readPath + "/book")).book.id, dune.id);
  await outsider.request(club.readPath + "/book", "GET", undefined, 404);
  assert.deepEqual((await outsider.request("books/" + dune.id)).clubReads, [], "club names stay inside the club");
  assert.deepEqual((await member.request("books/" + dune.id)).clubReads.map(({ clubName, readID }) => [clubName, readID]), [["Evening", club.read]]);
  assert.equal((await site.admin.request("books/" + dune.id)).clubReads.length, 1);
  const created = await host.request(club.readPath + "/book", "PUT", { book: { title: "Children of Dune", author: "Frank Herbert" } });
  assert.equal((await member.request(club.readPath + "/book")).book.id, created.book.id);
  await host.request(club.readPath + "/book", "DELETE");
  assert.equal((await member.request(club.readPath + "/book")).book, null);

  await member.request("social/posts", "POST", { kind: "review", body: "A classic", audience: "instance", bookID: dune.id, rating: 4 }, 201);
  await host.request("social/posts", "POST", { kind: "review", body: "Too long", audience: "followers", bookID: dune.id, rating: 2 }, 201);
  await member.request("social/posts", "POST", { kind: "review", body: "Private thoughts", audience: "private", bookID: dune.id, rating: 1 }, 201);
  const asOutsider = await outsider.request("books/" + dune.id);
  assert.deepEqual([asOutsider.reviewSummary, asOutsider.posts.length, asOutsider.shelf], [{ count: 1, average: 4 }, 1, null]);
  assert.deepEqual((await host.request("books/" + dune.id)).reviewSummary, { count: 2, average: 3 });
  assert.deepEqual((await site.admin.request("books/" + dune.id)).reviewSummary, { count: 1, average: 4 }, "private reviews stay with their author");
  await host.request("me/shelf/" + dune.id, "PUT", { status: "current" });
  assert.deepEqual((await outsider.request("books/" + dune.id)).readers, [], "private shelves never appear as readers");
  await host.request("me/shelf/" + dune.id, "PUT", { status: "current", audience: "followers" });
  assert.deepEqual((await outsider.request("books/" + dune.id)).readers, []);
  await host.request("me/profile", "PATCH", { approveFollows: false });
  await outsider.request("profiles/" + host.id + "/follow", "POST");
  assert.deepEqual((await outsider.request("books/" + dune.id)).readers.map(({ person, status }) => [person.id, status]), [[host.id, "current"]]);
  assert.deepEqual((await outsider.request("books/" + dune.id)).reviewSummary, { count: 2, average: 3 });
  await outsider.request("books/" + crypto.randomUUID(), "GET", undefined, 404);
  await outsider.request("books?before=bogus", "GET", undefined, 400);
});

test("shelves are private by default, project only to the allowed audience, and never broadcast on their own", async (t) => {
  const site = await lab(t);
  const alice = await site.member("Alice");
  const bob = await site.member("Bob");
  const entry = await alice.request("me/shelf", "PUT", { book: { title: "Emma", author: "Jane Austen" }, status: "want" });
  assert.deepEqual([entry.audience, entry.status, entry.book.title, entry.startedAt], ["private", "want", "Emma", null]);
  const book = entry.book.id;
  assert.equal((await bob.request("books?q=emma")).books[0].id, book);
  await alice.request("me/shelf", "PUT", { status: "want" }, 400);
  await alice.request("me/shelf/" + book, "PUT", { status: "someday" }, 400);
  await alice.request("me/shelf/" + book, "PUT", { status: "want", audience: "public" }, 400);
  await alice.request("me/shelf/" + book, "PUT", { status: "want", startedAt: "yesterday" }, 400);
  assert.equal((await alice.request("me/shelf/" + crypto.randomUUID(), "PUT", { status: "want" }, 404)).code, "book_unavailable");
  assert.deepEqual((await bob.request("profiles/" + alice.id + "/shelf")).shelf, []);
  assert.deepEqual((await site.admin.request("profiles/" + alice.id + "/shelf")).shelf, [], "administrators get no shelf bypass");
  assert.equal((await bob.request("books/" + book)).readers.length, 0);

  const started = Date.now() - 1000;
  await alice.request("me/shelf/" + book, "PUT", { status: "current", audience: "followers", startedAt: started });
  assert.deepEqual((await bob.request("profiles/" + alice.id + "/shelf")).shelf, []);
  await alice.request("me/profile", "PATCH", { approveFollows: false });
  await bob.request("profiles/" + alice.id + "/follow", "POST");
  const seen = (await bob.request("profiles/" + alice.id + "/shelf")).shelf;
  assert.deepEqual([seen.length, seen[0].status, seen[0].startedAt], [1, "current", started]);
  assert.deepEqual((await bob.request("social/feed")).posts, [], "shelf changes create no posts");
  assert.deepEqual((await bob.request("notifications")).notifications, []);
  assert.equal((await bob.request("me/feed")).events.length, 0);

  const finished = await alice.request("me/shelf/" + book, "PUT", { status: "finished", finishedAt: Date.now() });
  assert.deepEqual([finished.audience, finished.startedAt, typeof finished.finishedAt], ["followers", started, "number"], "omitted fields keep their values");
  assert.equal((await alice.request("me/shelf?status=finished")).shelf.length, 1);
  assert.equal((await alice.request("me/shelf?status=want")).shelf.length, 0);
  await alice.request("me/shelf?status=bogus", "GET", undefined, 400);
  assert.equal((await bob.request("profiles/" + alice.id + "/shelf?status=finished")).shelf.length, 1);

  const { id: shared } = await post(alice, "Finished Emma at last", "followers", { bookID: book });
  const feed = (await bob.request("social/feed")).posts;
  assert.deepEqual([feed.length, feed[0].id, feed[0].book.id], [1, shared, book], "sharing is an explicit post");
  await alice.request("me/shelf/" + book, "DELETE");
  await alice.request("me/shelf/" + book, "DELETE", undefined, 404);
  assert.deepEqual((await alice.request("me/shelf")).shelf, []);
  assert.equal((await bob.request("books/" + book)).posts.length, 1, "the post outlives the shelf entry");
});

test("posts respect audience, comments cannot broaden, spoilers are concealed on the server, and moderation is scoped", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const otherHost = await site.host("Other Host");
  const m1 = await site.member("Mia");
  const m2 = await site.member("Noah");
  const outsider = await site.member("Outsider");
  const club = await clubOf(host, "Evening");
  const elsewhere = await clubOf(otherHost, "Morning");
  await club.join(m1);
  await club.join(m2);
  const book = await m1.request("books", "POST", { title: "Dune", author: "Frank Herbert" }, 201);

  assert.equal((await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "club" }, 400)).code, "club_required");
  assert.equal((await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "instance", clubID: club.id }, 400)).code, "club_required");
  await outsider.request("social/posts", "POST", { kind: "update", body: "x", audience: "club", clubID: club.id }, 404);
  assert.equal((await admin.request("social/posts", "POST", { kind: "update", body: "x", audience: "club", clubID: club.id }, 403)).code, "membership_required");
  assert.equal((await m1.request("social/posts", "POST", { kind: "review", body: "x", audience: "instance" }, 400)).code, "book_required");
  await m1.request("social/posts", "POST", { kind: "poem", body: "x", audience: "instance" }, 400);
  await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "everyone" }, 400);
  await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "instance", rating: 3 }, 400);
  await m1.request("social/posts", "POST", { kind: "review", body: "x", audience: "instance", bookID: book.id, rating: 7 }, 400);
  await m1.request("social/posts", "POST", { kind: "update", body: "", audience: "instance" }, 400);
  await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "instance", isSpoiler: "yes" }, 400);
  assert.equal((await m1.request("social/posts", "POST", { kind: "update", body: "x", audience: "instance", bookID: crypto.randomUUID() }, 404)).code, "book_unavailable");
  await m1.request("social/feed?filter=trending", "GET", undefined, 400);
  assert.equal((await m1.request("social/feed?before=nope", "GET", undefined, 400)).code, "invalid_cursor");

  const { id: spoiler } = await post(m1, "The ending is a dream", "club", { clubID: club.id, isSpoiler: true });
  const clubFeed = (await m2.request("social/feed?filter=clubs")).posts;
  assert.deepEqual([clubFeed[0].id, clubFeed[0].body, clubFeed[0].concealed, clubFeed[0].clubName], [spoiler, "", true, "Evening"]);
  assert.equal((await m1.request("social/feed?filter=clubs")).posts[0].body, "The ending is a dream");
  assert.equal((await m2.request("social/posts/" + spoiler)).post.body, "");
  assert.equal((await m2.request("social/posts/" + spoiler + "?reveal=true")).post.body, "The ending is a dream");
  await outsider.request("social/posts/" + spoiler, "GET", undefined, 404);
  await outsider.request("social/posts/" + spoiler + "?reveal=true", "GET", undefined, 404);
  assert.equal((await admin.request("social/posts/" + spoiler + "?reveal=true")).post.body, "The ending is a dream", "administrators read club posts without joining");
  assert.ok(!JSON.stringify(await outsider.request("social/feed")).includes("dream"));

  const { id: comment } = await m2.request("social/posts/" + spoiler + "/comments", "POST", { body: "I knew it" }, 201);
  const thread = await m1.request("social/posts/" + spoiler);
  assert.deepEqual([thread.comments[0].id, thread.comments[0].concealed, thread.comments[0].isSpoiler, thread.post.replyCount], [comment, true, true, 1], "a comment under a spoiler is a spoiler");
  assert.equal((await m2.request("social/posts/" + spoiler)).comments[0].body, "I knew it");
  await outsider.request("social/posts/" + spoiler + "/comments", "POST", { body: "sneaky" }, 404);
  await m2.request("social/posts/" + spoiler + "/comments", "POST", { body: "x", parentID: crypto.randomUUID() }, 404);
  const { id: nested } = await m1.request("social/posts/" + spoiler + "/comments", "POST", { body: "Told you", parentID: comment }, 201);
  assert.equal((await m1.request("social/posts/" + comment)).comments.find(({ id }) => id === nested).parentID, comment);
  assert.equal((await m2.request("social/posts/" + comment, "PATCH", { audience: "instance" }, 400)).code, "audience_broadened");
  assert.equal((await m1.request("social/posts/" + spoiler, "PATCH", { audience: "instance" }, 400)).code, "audience_broadened");
  assert.equal((await m1.request("social/posts/" + spoiler, "PATCH", { audience: "followers" }, 400)).code, "audience_broadened");
  assert.equal((await m2.request("social/posts/" + spoiler, "PATCH", { body: "Vandalism" }, 403)).code, "author_required");
  await m2.request("social/posts/" + comment + "/reaction", "PUT", { emoji: "👏", enabled: true });
  await m1.request("social/posts/" + spoiler, "PATCH", { audience: "private" });
  await m2.request("social/posts/" + spoiler, "GET", undefined, 404);
  await m2.request("social/posts/" + comment, "GET", undefined, 404, "a commenter loses their own comment when the root narrows");
  await m2.request("social/posts/" + comment, "PATCH", { body: "still here?" }, 404);
  await m2.request("social/posts/" + comment + "/reaction", "PUT", { emoji: "❤️", enabled: true }, 404);
  assert.deepEqual((await m2.request("social/feed?filter=clubs")).posts, []);
  const narrowed = await m1.request("social/posts/" + spoiler);
  assert.deepEqual([narrowed.post.audience, narrowed.post.clubID, narrowed.comments.length, narrowed.comments[0].audience], ["private", null, 2, "private"]);
  assert.deepEqual(site.direct.prepare("SELECT count(*) AS n FROM social_posts WHERE root_id = ? AND (audience <> 'private' OR club_id IS NOT NULL)").get(spoiler).n, 0);
  assert.equal((await m1.request("social/posts/" + spoiler, "PATCH", { audience: "club" }, 400)).code, "audience_broadened");
  await m1.request("social/posts/" + spoiler, "PATCH", { body: "Just for me", isSpoiler: false });
  assert.equal((await m1.request("social/posts/" + spoiler)).post.editedAt > 0, true);

  const { id: hosted } = await post(m1, "Club chatter", "club", { clubID: club.id });
  assert.equal((await m2.request("social/posts/" + hosted)).post.canDelete, false);
  assert.equal((await host.request("social/posts/" + hosted)).post.canDelete, true);
  await otherHost.request("social/posts/" + hosted, "DELETE", undefined, 404, "a host of another club learns nothing");
  await host.request("social/posts/" + hosted, "DELETE");
  const { id: adminRemoves } = await post(m1, "More chatter", "club", { clubID: club.id });
  await m2.request("social/posts/" + adminRemoves, "DELETE", undefined, 403);
  await admin.request("social/posts/" + adminRemoves, "DELETE");
  const { id: open } = await post(m1, "Open post", "instance");
  assert.equal((await host.request("social/posts/" + open, "DELETE", undefined, 403)).code, "author_required", "hosts do not moderate instance posts");
  await admin.request("social/posts/" + open, "DELETE");
  const { id: secret } = await post(m1, "Diary", "private");
  await admin.request("social/posts/" + secret, "GET", undefined, 404);
  await admin.request("social/posts/" + secret, "DELETE", undefined, 404);
  await admin.request("social/posts/" + secret, "PATCH", { body: "x" }, 404);
  await m1.request("social/posts/" + secret, "DELETE");
  await m1.request("social/posts/" + secret, "DELETE", undefined, 404);

  const { id: reacted } = await post(m1, "React to me", "club", { clubID: club.id });
  await m2.request("social/posts/" + reacted + "/reaction", "PUT", { emoji: "🔥", enabled: true }, 400);
  await m2.request("social/posts/" + reacted + "/reaction", "PUT", { emoji: "❤️", enabled: true });
  await outsider.request("social/posts/" + reacted + "/reaction", "PUT", { emoji: "❤️", enabled: true }, 404);
  assert.deepEqual((await m1.request("social/posts/" + reacted)).post.reactions, [{ emoji: "❤️", count: 1, mine: false }]);
  assert.deepEqual((await m2.request("social/posts/" + reacted)).post.reactions, [{ emoji: "❤️", count: 1, mine: true }]);
  await m2.request("social/posts/" + reacted + "/report", "POST", { reason: "Rude" });
  await m2.request("social/posts/" + reacted + "/report", "POST", { reason: "Rude again" });
  await m2.request("social/posts/" + reacted + "/report", "POST", { reason: "" }, 400);
  assert.equal((await m2.request("social/reports", "GET", undefined, 403)).code, "host_required");
  assert.deepEqual((await otherHost.request("social/reports")).reports, [], "reports stay inside the club they concern");
  const reports = (await host.request("social/reports")).reports;
  assert.deepEqual([reports.length, reports[0].post.body, reports[0].reporter.id, reports[0].post.clubName], [1, "React to me", m2.id, "Evening"]);
  assert.equal((await admin.request("social/reports")).reports.length, 1);
  await otherHost.request("social/reports/" + reports[0].id, "POST", { removePost: true }, 404);
  await host.request("social/reports/" + reports[0].id, "POST", { removePost: "yes" }, 400);
  await host.request("social/reports/" + reports[0].id, "POST", { removePost: false });
  assert.deepEqual((await host.request("social/reports")).reports, []);
  assert.equal((await m2.request("social/posts/" + reacted)).post.id, reacted);
  await m2.request("social/posts/" + reacted + "/report", "POST", { reason: "Still rude" });
  const [again] = (await admin.request("social/reports")).reports;
  await admin.request("social/reports/" + again.id, "POST", { removePost: true });
  await m2.request("social/posts/" + reacted, "GET", undefined, 404);
  assert.deepEqual(site.direct.prepare("SELECT resolution, post_id IS NULL AS detached FROM social_reports ORDER BY created_at").all().map(({ resolution, detached }) => [resolution, detached]),
    [["kept", 1], ["removed", 1]], "resolved reports outlive the post they concerned");
  const { id: instanceReported } = await post(m1, "Instance post", "instance");
  await outsider.request("social/posts/" + instanceReported + "/report", "POST", { reason: "Spam" });
  assert.deepEqual((await host.request("social/reports")).reports, [], "hosts never review instance posts");
  assert.equal((await admin.request("social/reports")).reports[0].postID, instanceReported);

  m1.request("blocks/" + m2.id, "PUT");
  await m1.request("blocks/" + m2.id, "PUT");
  const { id: blockedFrom } = await post(m1, "After the block", "club", { clubID: club.id });
  await m2.request("social/posts/" + blockedFrom, "GET", undefined, 404);
  assert.ok(!ids((await m2.request("social/feed?filter=clubs")).posts).includes(blockedFrom));
  const { id: fromBlocked } = await post(m2, "Blocked member speaks", "club", { clubID: club.id });
  await m1.request("social/posts/" + fromBlocked, "GET", undefined, 404);
  await host.request("social/posts/" + fromBlocked);
  await m2.request("blocks/" + host.id, "PUT");
  await host.request("social/posts/" + fromBlocked, "DELETE", undefined, 200, "a member cannot shield a club post from the host by blocking");
  await m1.request("blocks/" + m2.id, "DELETE");

  const { id: leaving } = await post(m1, "Before Noah leaves", "club", { clubID: club.id });
  const { id: farewell } = await m2.request("social/posts/" + leaving + "/comments", "POST", { body: "Bye" }, 201);
  await m2.request(club.path + "/leave", "POST");
  await m2.request("social/posts/" + leaving, "GET", undefined, 404);
  await m2.request("social/posts/" + farewell, "GET", undefined, 404);
  assert.deepEqual((await m2.request("social/feed?filter=clubs")).posts, []);
  assert.equal((await m1.request("social/posts/" + leaving)).comments[0].body, "Bye", "members keep what was said in the club");
  await m2.request("social/posts/" + leaving + "/comments", "POST", { body: "One more" }, 404);
  await host.request(elsewhere.path, "GET", undefined, 404);
});

test("feed pages are keyset-filtered so hidden posts never cost a slot or hide a visible one", async (t) => {
  const site = await lab(t);
  const reader = await site.member("Reader");
  const authors = await Promise.all(["Ann", "Ben", "Cal", "Dee"].map((name) => site.member(name)));
  const visible = [];
  for (const author of authors) {
    for (let index = 0; index < 11; index++) {
      await post(author, `${author.username} private ${index}`, "private");
      visible.push((await post(author, `${author.username} public ${index}`, "instance")).id);
    }
  }
  const first = await reader.request("social/feed");
  assert.equal(first.posts.length, 40);
  assert.ok(first.before);
  const second = await reader.request("social/feed?before=" + encodeURIComponent(first.before));
  assert.deepEqual([second.posts.length, second.before], [4, null]);
  const seen = [...first.posts, ...second.posts];
  assert.deepEqual(seen.map(({ id }) => id).sort(), visible.sort(), "every visible post appears exactly once");
  assert.ok(seen.every(({ audience }) => audience === "instance"));
  for (let index = 1; index < seen.length; index++) {
    assert.ok(seen[index - 1].createdAt > seen[index].createdAt || (seen[index - 1].createdAt === seen[index].createdAt && seen[index - 1].id > seen[index].id), "strictly chronological");
  }
  const authored = await reader.request("profiles/" + authors[0].id + "/posts");
  assert.equal(authored.posts.length, 11);
  assert.equal((await authors[0].request("profiles/" + authors[0].id + "/posts")).posts.length, 22);
  assert.equal((await reader.request("profiles/" + authors[0].id)).counts.posts, 11);
});

test("notifications reach only eligible people, dedupe, honor preferences and mutes, and disappear with the content", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const mia = await site.member("Mia");
  const noah = await site.member("Noah");
  const outsider = await site.member("Outsider");
  const club = await clubOf(host, "Evening");
  await club.join(mia);
  await club.join(noah);

  const { id: mention } = await post(mia, "Hello @noah, @outsider, @mia and @nobody-here", "instance");
  assert.deepEqual((await noah.request("notifications")).notifications.map(({ kind, postID, actor }) => [kind, postID, actor.id]), [["mention", mention, mia.id]]);
  assert.deepEqual((await outsider.request("notifications")).notifications.map(({ kind }) => kind), ["mention"]);
  assert.deepEqual((await mia.request("notifications")).notifications, [], "no self notifications");
  const { id: clubMention } = await post(mia, "Club only @outsider @noah", "club", { clubID: club.id });
  assert.equal((await outsider.request("notifications")).notifications.length, 1, "a mention in a club post never reaches a non-member");
  assert.equal((await noah.request("notifications")).notifications.length, 2);
  assert.equal((await noah.request("notifications/unread")).unreadCount, 2);
  const { id: reply } = await noah.request("social/posts/" + mention + "/comments", "POST", { body: "Hi back" }, 201);
  const { id: nested } = await mia.request("social/posts/" + mention + "/comments", "POST", { body: "Welcome", parentID: reply }, 201);
  assert.deepEqual((await mia.request("notifications")).notifications.map(({ kind, postID, rootID }) => [kind, postID, rootID]), [["reply", reply, mention]]);
  assert.deepEqual((await noah.request("notifications")).notifications.map(({ kind }) => kind), ["reply", "mention", "mention"]);
  const { id: both } = await noah.request("social/posts/" + mention + "/comments", "POST", { body: "@mia see this", parentID: nested }, 201);
  const miaInbox = (await mia.request("notifications")).notifications;
  assert.deepEqual(miaInbox.filter(({ postID }) => postID === both).map(({ kind }) => kind).sort(), ["mention", "reply"]);
  assert.ok(miaInbox.every(({ title }) => typeof title === "string" && !title.includes("see this")), "titles are generic");

  const unreadBefore = (await noah.request("notifications/unread")).unreadCount;
  const [latest] = (await noah.request("notifications")).notifications;
  await noah.request("notifications/" + latest.id + "/read", "PUT");
  await noah.request("notifications/" + latest.id + "/read", "PUT");
  await mia.request("notifications/" + latest.id + "/read", "PUT", undefined, 404);
  assert.equal((await noah.request("notifications/unread")).unreadCount, unreadBefore - 1);
  assert.equal((await noah.request("notifications?unread=true")).notifications.length, unreadBefore - 1);
  assert.equal((await noah.request("notifications/read-all", "POST")).marked, unreadBefore - 1);
  assert.equal((await noah.request("notifications/unread")).unreadCount, 0);

  await noah.request("me/notifications/settings", "PATCH", { mentions: "off" }, 400);
  await noah.request("me/notifications/settings", "PATCH", {}, 400);
  assert.deepEqual(await noah.request("me/notifications/settings", "PATCH", { mentions: false }), { replies: true, mentions: false, follows: true, clubs: true, mutedClubs: [] });
  await post(mia, "Again @noah", "instance");
  assert.equal((await noah.request("notifications/unread")).unreadCount, 0, "a muted category is not delivered");
  await noah.request("me/notifications/settings", "PATCH", { mentions: true });

  await host.request(club.path + "/nominations", "POST", { name: "Emma", author: "Jane Austen" }, 201);
  await host.request(club.path + "/nominations", "POST", { name: "Persuasion", author: "Jane Austen" }, 201);
  const options = (await host.request(club.path + "/next")).nominations.map(({ id }) => id);
  await host.request(club.path + "/polls", "POST", { name: "Next book", optionIDs: options }, 201);
  assert.deepEqual((await mia.request("notifications")).notifications.filter(({ kind }) => kind === "club_poll").map(({ clubName }) => clubName), ["Evening"]);
  assert.equal((await noah.request("notifications?unread=true")).notifications.filter(({ kind }) => kind === "club_poll").length, 1);
  assert.equal((await host.request("notifications")).notifications.filter(({ kind }) => kind === "club_poll").length, 0, "the actor is skipped");
  assert.equal((await outsider.request("notifications")).notifications.filter(({ kind }) => kind === "club_poll").length, 0);
  await noah.request("me/notifications/mutes/" + crypto.randomUUID(), "PUT", undefined, 404);
  await outsider.request("me/notifications/mutes/" + club.id, "PUT", undefined, 404);
  await noah.request("me/notifications/mutes/" + club.id, "PUT");
  assert.deepEqual((await noah.request("me/notifications/settings")).mutedClubs, [{ id: club.id, name: "Evening" }]);
  await host.request(club.path + "/reads", "POST", { title: "Persuasion", checkpoints: [] }, 201);
  assert.equal((await mia.request("notifications")).notifications.filter(({ kind }) => kind === "club_read").length, 1);
  assert.equal((await noah.request("notifications")).notifications.filter(({ kind }) => kind === "club_read").length, 0, "a muted club is silent");
  await noah.request("me/notifications/mutes/" + club.id, "DELETE");
  assert.deepEqual((await noah.request("me/notifications/settings")).mutedClubs, []);

  const digest = await mia.request("notifications/digest");
  assert.ok(digest.groups.some(({ kind, count, latest: sample }) => kind === "reply" && count === 2 && sample.length === 2));
  assert.ok(digest.groups.every(({ latest: sample }) => sample.length <= 3));
  assert.equal(digest.groups.reduce((total, { count }) => total + count, 0), (await mia.request("notifications")).notifications.length);
  await mia.request("notifications/digest?days=0", "GET", undefined, 400);
  await mia.request("notifications/digest?days=31", "GET", undefined, 400);

  await noah.request("social/posts/" + reply, "DELETE");
  assert.ok(!(await mia.request("notifications")).notifications.some(({ postID }) => postID === reply), "a deleted comment takes its notification with it");
  await mia.request("social/posts/" + clubMention, "PATCH", { audience: "private" });
  assert.ok(!(await noah.request("notifications")).notifications.some(({ postID }) => postID === clubMention), "a narrowed post hides its mention");
  await mia.request(club.path + "/leave", "POST");
  assert.ok(!(await mia.request("notifications")).notifications.some(({ kind }) => kind.startsWith("club_")), "leaving a club hides its notifications");
  assert.equal((await mia.request("notifications/unread")).unreadCount, (await mia.request("notifications?unread=true")).notifications.length);
  await noah.request("me/notifications/mutes/" + club.id, "PUT");
  await noah.request(club.path + "/leave", "POST");
  assert.deepEqual((await noah.request("me/notifications/settings")).mutedClubs, [], "a former member no longer reads the club's name through mutes");
  await outsider.request("blocks/" + mia.id, "PUT");
  assert.deepEqual((await outsider.request("notifications")).notifications, [], "blocking removes the other party's notifications");
  assert.equal(site.direct.prepare("SELECT count(*) AS n FROM notifications WHERE recipient_id = ? AND actor_id = ?").get(outsider.id, mia.id).n, 0);
});

test("a narrowing that lands mid-request is never widened back by a stale edit, and moderators lose a post that turned private", async (t) => {
  const site = await lab(t);
  const { admin, database, direct } = site;
  const host = await site.host("Host");
  const mia = await site.member("Mia");
  const club = await clubOf(host, "Evening");
  await club.join(mia);
  const narrow = (id) => () => mia.request("social/posts/" + id, "PATCH", { audience: "private" });
  const lookup = "FROM social_posts p JOIN social_posts r ON r.id = COALESCE(p.root_id, p.id) WHERE p.id = ?";

  const { id: open } = await post(mia, "Public thoughts", "instance");
  const stale = await interleaved(database, mia.token, "social/posts/" + open, "PATCH", { body: "Just fixing a typo" }, lookup, narrow(open));
  assert.deepEqual([stale.status, stale.body.code], [409, "post_changed"]);
  assert.deepEqual({ ...direct.prepare("SELECT audience, body FROM social_posts WHERE id = ?").get(open) }, { audience: "private", body: "Public thoughts" });
  await mia.request("social/posts/" + open, "PATCH", { body: "Just fixing a typo" });
  assert.equal((await mia.request("social/posts/" + open)).post.audience, "private", "a fresh edit keeps the narrowed audience");

  const { id: clubPost } = await post(mia, "Club thoughts", "club", { clubID: club.id });
  const { id: comment } = await host.request("social/posts/" + clubPost + "/comments", "POST", { body: "Reply" }, 201);
  const widened = await interleaved(database, mia.token, "social/posts/" + clubPost, "PATCH", { body: "Still for the club" }, lookup, narrow(clubPost));
  assert.equal(widened.status, 409);
  assert.deepEqual(direct.prepare("SELECT audience, club_id AS clubID FROM social_posts WHERE id IN (?, ?) ORDER BY root_id IS NOT NULL").all(clubPost, comment).map((row) => ({ ...row })),
    [{ audience: "private", clubID: null }, { audience: "private", clubID: null }], "comments follow the narrowing that actually landed");

  const { id: moderated } = await post(mia, "Instance post", "instance");
  const removal = await interleaved(database, admin.token, "social/posts/" + moderated, "DELETE", undefined, lookup, narrow(moderated));
  assert.deepEqual([removal.status, removal.body.code], [409, "post_changed"]);
  assert.ok(direct.prepare("SELECT 1 FROM social_posts WHERE id = ?").get(moderated), "a post that turned private is no longer the administrator's to remove");
  const { id: hosted } = await post(mia, "Club post", "club", { clubID: club.id });
  const hostRemoval = await interleaved(database, host.token, "social/posts/" + hosted, "DELETE", undefined, lookup, narrow(hosted));
  assert.equal(hostRemoval.status, 409);
  assert.ok(direct.prepare("SELECT 1 FROM social_posts WHERE id = ?").get(hosted));
  const { id: plain } = await post(mia, "Removable", "club", { clubID: club.id });
  const normal = await interleaved(database, host.token, "social/posts/" + plain, "DELETE", undefined, lookup, async () => {});
  assert.equal(normal.status, 200, "the proxy itself does not change a normal removal");
  const { id: own } = await post(mia, "Mine", "club", { clubID: club.id });
  const self = await interleaved(database, mia.token, "social/posts/" + own, "DELETE", undefined, lookup, narrow(own));
  assert.equal(self.status, 200, "authors remove their own post whatever its audience became");
});

test("the schema migrates, deletion cascades through social data, and a dying session cannot finish a social write", async (t) => {
  const site = await lab(t);
  const { direct, server, admin } = site;
  assert.ok(direct.prepare("SELECT 1 FROM book_club_migrations WHERE name = '0007_social.sql'").get());
  const host = await site.host("Host");
  const mia = await site.member("Mia");
  const noah = await site.member("Noah");
  const club = await clubOf(host, "Evening");
  await club.join(mia);
  await mia.request("me/profile", "PATCH", { bio: "Here" });
  await noah.request("profiles/" + mia.id + "/follow", "POST");
  const book = await mia.request("books", "POST", { title: "Dune", author: "Frank Herbert" }, 201);
  await mia.request("me/shelf/" + book.id, "PUT", { status: "want" });
  const { id: clubPost } = await post(mia, "Club post", "club", { clubID: club.id });
  const { id: own } = await post(mia, "Hello @noah", "instance");
  await noah.request("social/posts/" + own + "/comments", "POST", { body: "Hi" }, 201);
  await noah.request("social/posts/" + own + "/reaction", "PUT", { emoji: "❤️", enabled: true });
  await host.request(club.readPath + "/book", "PUT", { bookID: book.id });

  await host.request(club.path, "DELETE");
  assert.equal(direct.prepare("SELECT count(*) AS n FROM social_posts WHERE id = ?").get(clubPost).n, 0, "club posts go with the club");
  assert.equal(direct.prepare("SELECT count(*) AS n FROM read_books").get().n, 0);
  await mia.request("me", "DELETE", { currentPassword: "Mia has a passphrase" });
  const counts = (table) => direct.prepare(`SELECT count(*) AS n FROM ${table}`).get().n;
  assert.deepEqual([counts("profiles"), counts("follows"), counts("shelves"), counts("social_posts"), counts("social_reactions"), counts("notifications")], [0, 0, 0, 0, 0, 0]);
  assert.equal(direct.prepare("SELECT created_by FROM books WHERE id = ?").get(book.id).created_by, null, "books outlive their creator");
  await noah.request("books/" + book.id);

  const target = await site.member("Target");
  const written = () => direct.prepare("SELECT COALESCE(sum(count), 0) AS n FROM request_limits WHERE key LIKE ?").get("write:" + target.id + ":%").n;
  const before = written();
  let pending;
  const finished = new Promise((resolve, reject) => {
    pending = httpRequest(origin(server) + "/v1/me/profile", { method: "PATCH", headers: { "Content-Type": "application/json", Authorization: "Bearer " + target.token } }, (response) => {
      let body = "";
      response.on("data", (chunk) => { body += chunk; });
      response.on("end", () => resolve({ status: response.statusCode, body: JSON.parse(body) }));
    });
    pending.on("error", reject);
    pending.write("{");
  });
  for (let attempt = 0; written() === before; attempt++) {
    assert.ok(attempt < 400, "the pending request did not reach the authenticated route");
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  await admin.request("admin/accounts/" + target.id, "PATCH", { disabled: true });
  pending.end("\"bio\":\"Sneaky\"}");
  const outcome = await finished;
  assert.deepEqual([outcome.status, outcome.body.code], [409, "credentials_changed"]);
  assert.equal(direct.prepare("SELECT count(*) AS n FROM profiles WHERE account_id = ?").get(target.id).n, 0);
});
