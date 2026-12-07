import assert from "node:assert/strict";
import { createServer, request as httpRequest } from "node:http";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { DatabaseSync } from "node:sqlite";
import { startServer } from "../src/homelab/server.mjs";
import { createPasswordService } from "../src/homelab/passwords.mjs";
import { bootstrapAdministrator } from "../src/homelab/setup.mjs";
import { openDatabase } from "../src/homelab/sqlite.mjs";
import { loadCatalogs } from "../src/homelab/catalogs.mjs";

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

// The seed is explicit: an administrator is bootstrapped on the host and promotes hosts through the admin API.
async function lab(t, options = {}) {
  const directory = await mkdtemp(join(tmpdir(), "book-club-roles-"));
  const database = join(directory, "club.sqlite");
  const setup = openDatabase(database);
  const bootstrap = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const server = await startServer({ port: 0, database, passwords, registration: "open", ...options });
  const admin = await signIn(server, operator);
  t.after(async () => {
    if (server.listening) await close(server);
    await rm(directory, { recursive: true, force: true });
  });
  const member = async (name) => {
    const created = await client(server)("accounts", "POST", { name, username: name.toLowerCase().replace(/[^a-z0-9]/gu, "-"), password: name + " has a passphrase" }, 201);
    return { ...created, id: created.account.id, request: client(server, created.token) };
  };
  const host = async (name, patch = {}) => {
    const account = await member(name);
    await admin.request("admin/accounts/" + account.id, "PATCH", { role: "host", ...patch });
    return account;
  };
  return { server, database, directory, admin: { ...admin, id: bootstrap.id }, member, host };
}

async function signIn(server, credentials) {
  const result = await client(server)("sessions", "POST", credentials, 201);
  return { ...result, id: result.account.id, request: client(server, result.token) };
}

async function clubOf(host, name = "Readers") {
  const { id } = await host.request("clubs", "POST", { name, read: { title: name + " Book", checkpoints: [{ label: "Part 1" }] } }, 201);
  const detail = await host.request("clubs/" + id);
  const read = detail.reads[0].id;
  const checkpoint = (await host.request("clubs/" + id + "/reads/" + read)).checkpoints[0].id;
  const join = async (account) => account.request("clubs/join", "POST", { code: (await host.request("clubs/" + id + "/invite", "POST")).code });
  return { id, path: "clubs/" + id, read, readPath: "clubs/" + id + "/reads/" + read, checkpoint, join };
}

test("members participate but cannot manage, hosts manage only their own club, administrators manage every club without joining", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const injected = await client(site.server)("accounts", "POST", { name: "Sneaky", username: "sneaky", password: "Sneaky has a passphrase", role: "admin", canHost: true }, 201);
  assert.deepEqual([(await client(site.server, injected.token)("me")).role, (await client(site.server, injected.token)("me")).canHost], ["member", false], "request bodies cannot choose a role");
  const host = await site.host("Host One");
  const otherHost = await site.host("Host Two");
  const member = await site.member("Reader");
  const stranger = await site.member("Stranger");
  assert.equal((await member.request("clubs", "POST", { name: "Nope" }, 403)).code, "host_required");
  assert.equal((await member.request("me")).role, "member");
  const club = await clubOf(host, "Evening");
  const foreign = await clubOf(otherHost, "Morning");
  await club.join(member);

  await member.request(club.path + "/reads", "POST", { title: "Hijack", checkpoints: [] }, 403);
  await member.request(club.readPath + "/checkpoints", "POST", { label: "Part 2" }, 403);
  await member.request(club.readPath + "/checkpoints/" + club.checkpoint, "PATCH", { label: "Renamed" }, 403);
  await member.request(club.path + "/invite", "POST", undefined, 403);
  await member.request(club.path + "/members/" + host.id, "DELETE", undefined, 403);
  await member.request(club.path + "/host", "PUT", { memberID: member.id }, 403);
  await member.request(club.path + "/polls", "POST", { name: "Vote", optionIDs: [] }, 403);
  await member.request(club.readPath + "/threads/general/prompt", "PUT", { body: "Prompt" }, 403);
  await member.request(club.path + "/reports", "GET", undefined, 403);
  await member.request(club.path + "/catalog", "GET", undefined, 403);
  await member.request(club.path, "DELETE", undefined, 403);
  await member.request(club.readPath + "/checkpoints/" + club.checkpoint + "/complete", "PUT", {});
  await member.request(club.path + "/nominations", "POST", { name: "Emma", author: "Jane Austen" }, 201);
  const { id: post } = await member.request(club.readPath + "/threads/general", "POST", { body: "Hello" }, 201);
  assert.equal((await member.request(club.readPath + "/threads/general")).posts[0].id, post);

  await otherHost.request(club.path, "GET", undefined, 404);
  await otherHost.request(club.path + "/reads", "POST", { title: "Hijack", checkpoints: [] }, 404);
  await otherHost.request(club.path + "/invite", "POST", undefined, 404);
  await otherHost.request(club.readPath + "/posts/" + post, "DELETE", undefined, 404);
  await club.join(otherHost);
  await otherHost.request(club.path + "/reads", "POST", { title: "Hijack", checkpoints: [] }, 403);
  await otherHost.request(club.readPath + "/posts/" + post, "DELETE", undefined, 403);
  await otherHost.request(club.path + "/reports", "GET", undefined, 403);
  await otherHost.request(foreign.path + "/reads", "POST", { title: "Own club", checkpoints: [] }, 201);

  assert.equal((await admin.request(club.path)).ownerID, host.id);
  assert.equal((await admin.request("clubs")).length, 0, "administrators observe without membership");
  await admin.request(club.readPath + "/checkpoints", "POST", { label: "Part 2" }, 201);
  await admin.request(club.readPath + "/threads/general/prompt", "PUT", { body: "Admin prompt" });
  assert.equal((await admin.request(club.readPath + "/threads/general")).prompt.body, "Admin prompt");
  const invitation = await admin.request(club.path + "/invite", "POST");
  await stranger.request("clubs/join", "POST", { code: invitation.code });
  await admin.request(club.path + "/members/" + stranger.id, "DELETE");
  assert.equal((await admin.request(club.readPath + "/threads/general", "POST", { body: "Not a member" }, 403)).code, "membership_required");
  await admin.request(club.path + "/nominations", "POST", { name: "Admin pick" }, 403);
  const polls = await admin.request(club.path + "/next");
  assert.equal(polls.nominations.length, 1);
  await admin.request(club.readPath + "/notes", "POST", { body: "Admin note" }, 403);
  await member.request(club.readPath + "/notes", "POST", { body: "Private thought" }, 201);
  assert.deepEqual((await admin.request(club.readPath + "/notes")).notes, [], "private notes stay private from administrators");
  const overview = await admin.request("admin");
  assert.deepEqual(overview.clubs.map(({ id }) => id).sort(), [club.id, foreign.id].sort());
  assert.equal(overview.clubs.find(({ id }) => id === club.id).members, 3);
  await admin.request(foreign.path, "DELETE");
  await otherHost.request(foreign.path, "GET", undefined, 404);
});

test("authors edit and delete their own posts, managers remove any post, reports are scoped to the club", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const other = await site.host("Other host");
  const member = await site.member("Member");
  const second = await site.member("Second");
  const club = await clubOf(host, "Readers");
  const elsewhere = await clubOf(other, "Elsewhere");
  await club.join(member);
  await club.join(second);
  const thread = club.readPath + "/threads/general";
  const { id: post } = await member.request(thread, "POST", { body: "First draft", isSpoiler: false }, 201);
  const { id: spoiler } = await host.request(thread, "POST", { body: "The ending", isSpoiler: true }, 201);
  const { id: reply } = await member.request(thread, "POST", { body: "A reply", parentID: spoiler, isSpoiler: false }, 201);
  const postPath = (id) => club.readPath + "/posts/" + id;

  await member.request(postPath(post), "PATCH", { body: "Second draft", passage: "A line", passageChapter: "One" });
  const edited = (await member.request(thread)).posts.find(({ id }) => id === post);
  assert.deepEqual([edited.body, edited.passage, edited.passageChapter, typeof edited.editedAt], ["Second draft", "A line", "One", "number"]);
  assert.equal((await second.request(postPath(post), "PATCH", { body: "Vandalism" }, 403)).code, "author_required");
  assert.equal((await host.request(postPath(post), "PATCH", { body: "Host rewrite" }, 403)).code, "author_required");
  assert.equal((await admin.request(postPath(post), "PATCH", { body: "Admin rewrite" }, 403)).code, "membership_required");
  await member.request(postPath(reply), "PATCH", { body: "Still hidden", isSpoiler: false });
  assert.equal((await second.request(thread)).posts.find(({ id }) => id === reply).concealed, true, "a reply to a spoiler stays a spoiler");
  await member.request(postPath(post), "PATCH", { body: "" }, 400);
  await member.request(postPath(post), "PATCH", { body: "x".repeat(3001) }, 400);

  await second.request(postPath(post), "DELETE", undefined, 403);
  await second.request(postPath(spoiler) + "/report", "POST", { reason: "Unmarked spoiler" });
  await member.request(postPath(spoiler) + "/report", "POST", { reason: "Rude" });
  await other.request(club.path + "/reports", "GET", undefined, 404);
  const reports = await host.request(club.path + "/reports");
  assert.equal(reports.length, 2);
  assert.deepEqual(reports.map(({ reporterName }) => reporterName).sort(), ["Member", "Second"]);
  assert.equal(reports[0].body, "The ending", "moderators see the reported text");
  assert.deepEqual(await host.request(elsewhere.path + "/reports", "GET", undefined, 404), { error: "This club is unavailable." });
  await other.request(club.path + "/reports/" + reports[0].id, "POST", { removePost: true }, 404);
  await host.request(club.path + "/reports/" + reports[0].id, "POST", { removePost: false });
  assert.equal((await host.request(club.path + "/reports")).length, 1);
  assert.ok((await member.request(thread)).posts.some(({ id }) => id === spoiler));
  await admin.request(club.path + "/reports/" + reports[1].id, "POST", { removePost: true });
  assert.ok(!(await member.request(thread)).posts.some(({ id }) => id === spoiler));
  assert.ok((await member.request(thread)).posts.some(({ id }) => id === reply), "replies survive their parent's removal");
  await host.request(club.path + "/reports/" + reports[1].id, "POST", { removePost: true }, 404);
  const direct = new DatabaseSync(site.database);
  t.after(() => direct.close());
  assert.deepEqual(direct.prepare("SELECT resolution, resolved_by AS by FROM reports ORDER BY resolution").all().map(({ resolution, by }) => [resolution, by]),
    [["kept", host.id], ["removed", admin.id]]);

  await member.request("blocks/" + host.id, "PUT");
  await host.request(postPath(post), "DELETE");
  assert.ok(!(await second.request(thread)).posts.some(({ id }) => id === post), "a member cannot shield a post from the host by blocking");
  const { id: later } = await member.request(thread, "POST", { body: "Later" }, 201);
  await admin.request(postPath(later), "DELETE");
  const { id: mine } = await member.request(thread, "POST", { body: "Mine" }, 201);
  await member.request(postPath(mine), "DELETE");
  assert.deepEqual((await second.request(thread)).posts.map(({ id }) => id), [reply]);
});

test("library browsing and imports need an administrator's per-library grant, and a revoked grant stops a running import", async (t) => {
  const data = await mkdtemp(join(tmpdir(), "book-club-library-"));
  let releaseDownload;
  const downloadStarted = new Promise((resolve) => { releaseDownload = resolve; });
  let finishDownload;
  const holdDownload = new Promise((resolve) => { finishDownload = resolve; });
  const upstream = createServer(async (request, response) => {
    const url = new URL(request.url, "http://provider.invalid");
    const feed = '<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>book</id><title>Persuasion</title>' +
      '<link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/download"/></entry></feed>';
    if (url.pathname === "/first" || url.pathname === "/second") return response.writeHead(200, { "Content-Type": "application/atom+xml" }).end(feed);
    if (url.pathname === "/download") {
      releaseDownload();
      await holdDownload;
      return response.writeHead(200, { "Content-Type": "application/epub+zip" }).end("An ebook");
    }
    response.writeHead(404).end();
  });
  await new Promise((resolve) => upstream.listen(0, "127.0.0.1", resolve));
  const config = join(data, "catalogs.json");
  await writeFile(config, JSON.stringify([
    { id: "first", name: "First library", type: "opds", url: origin(upstream) + "/first", shareFiles: true },
    { id: "second", name: "Second library", type: "opds", url: origin(upstream) + "/second", shareFiles: true },
  ]));
  const site = await lab(t, { catalogs: loadCatalogs(config) });
  t.after(async () => {
    await close(upstream);
    await rm(data, { recursive: true, force: true });
  });
  const { admin } = site;
  const host = await site.host("Host", { canHost: true });
  const otherHost = await site.host("Other", { canHost: true });
  const member = await site.member("Member");
  const club = await clubOf(host, "Readers");
  await club.join(member);

  assert.deepEqual((await host.request(club.path + "/catalog")).sources, []);
  await host.request(club.path + "/catalog/first", "GET", undefined, 404);
  await member.request(club.path + "/catalog", "GET", undefined, 403);
  assert.equal((await admin.request(club.path + "/catalog")).sources.length, 2, "administrators see every configured library");
  const safe = JSON.stringify(await admin.request("admin"));
  assert.ok(!safe.includes(origin(upstream)), "connection addresses never leave the operator configuration");
  assert.equal((await admin.request("admin/catalogs/first/grants/" + member.id, "PUT", undefined, 409)).code, "host_required");
  await admin.request("admin/catalogs/missing/grants/" + host.id, "PUT", undefined, 404);
  await host.request("admin/catalogs/first/grants/" + host.id, "PUT", undefined, 403);
  await admin.request("admin/catalogs/first/grants/" + host.id, "PUT");
  assert.deepEqual((await admin.request("admin")).catalogs.find(({ id }) => id === "first").grantedTo, [host.id]);
  assert.deepEqual((await host.request(club.path + "/catalog")).sources.map(({ id }) => id), ["first"]);
  const page = await host.request(club.path + "/catalog/first");
  assert.equal(page.publications[0].title, "Persuasion");
  await host.request(club.path + "/catalog/second", "GET", undefined, 404);
  await otherHost.request(club.path + "/catalog/first", "GET", undefined, 404);
  const selection = { sourceID: "first", publicationID: page.publications[0].id, format: "ebook" };
  await member.request(club.readPath + "/copy", "POST", selection, 403);
  await otherHost.request(club.readPath + "/copy", "POST", selection, 404);
  await host.request(club.readPath + "/copy", "POST", { ...selection, sourceID: "second" }, 404);

  await host.request(club.readPath + "/copy", "POST", selection, 202);
  await downloadStarted;
  await admin.request("admin/catalogs/first/grants/" + host.id, "DELETE");
  finishDownload();
  let status;
  for (let attempt = 0; attempt < 200 && (status = await host.request(club.readPath + "/copy")).importing; attempt++) await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(status.copy, null, "a copy is not published after the grant was revoked");
  assert.match(status.error, /library permission/u);
  await host.request(club.path + "/catalog/first", "GET", undefined, 404);
  await host.request(club.readPath + "/copy", "POST", selection, 404);

  await admin.request("admin/catalogs/first/grants/" + host.id, "PUT");
  const imported = await admin.request(club.readPath + "/copy", "POST", { ...selection, publicationID: (await admin.request(club.path + "/catalog/first")).publications[0].id }, 202);
  assert.equal(imported.importing, true);
  for (let attempt = 0; attempt < 200 && (status = await admin.request(club.readPath + "/copy")).importing; attempt++) await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(status.copy.title, "Persuasion", "administrators import without a grant or the sharing permission");
  assert.equal((await member.request(club.readPath)).hostedCopy.title, "Persuasion", "members still see copies shared into their club");
  await admin.request("admin/catalogs/first/grants/" + host.id, "DELETE");
  assert.equal((await member.request(club.readPath)).hostedCopy.title, "Persuasion", "revoking a grant does not remove shared copies");
});

test("ownership transfer, demotion, disablement and deletion keep every club with an eligible enabled host", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const helper = await site.host("Helper");
  const member = await site.member("Member");
  const club = await clubOf(host, "Readers");
  await club.join(member);
  await club.join(helper);

  assert.equal((await host.request(club.path + "/host", "PUT", { memberID: member.id }, 409)).code, "host_required");
  assert.equal((await host.request(club.path + "/leave", "POST", undefined, 409)).code, "transfer_required");
  assert.equal((await admin.request(club.path + "/members/" + host.id, "DELETE", undefined, 409)).code, "transfer_required");
  assert.equal((await admin.request("admin/accounts/" + host.id, "PATCH", { role: "member" }, 409)).code, "owns_clubs");
  assert.equal((await host.request("me")).role, "host", "a refused demotion changes nothing");
  await admin.request("admin/accounts/" + host.id, "PATCH", { role: "member", canHost: true }, 409);
  assert.equal((await host.request("me")).canHost, false, "a multi-field change is all or nothing");
  await host.request(club.path + "/host", "PUT", { memberID: helper.id });
  assert.equal((await member.request(club.path)).ownerID, helper.id);
  await host.request(club.path + "/reads", "POST", { title: "Still mine?", checkpoints: [] }, 403);
  await host.request(club.path + "/leave", "POST");
  await admin.request("admin/accounts/" + host.id, "PATCH", { role: "member" });
  await helper.request(club.path + "/host", "PUT", { memberID: member.id }, 409);

  await admin.request("admin/accounts/" + helper.id, "PATCH", { disabled: true });
  assert.equal((await member.request(club.readPath + "/threads/general", "POST", { body: "Still here" }, 201)).id.length, 36);
  const overview = await admin.request("admin");
  assert.equal(overview.clubs.find(({ id }) => id === club.id).ownerDisabled, true);
  assert.equal((await admin.request("admin/clubs/" + club.id + "/host", "PUT", { accountID: member.id }, 409)).code, "host_required");
  await admin.request("admin/accounts/" + member.id, "PATCH", { role: "host" });
  await admin.request("admin/clubs/" + club.id + "/host", "PUT", { accountID: member.id });
  assert.equal((await member.request(club.path)).ownerID, member.id);
  await admin.request("admin/clubs/" + crypto.randomUUID() + "/host", "PUT", { accountID: member.id }, 404);
  await admin.request("admin/clubs/" + club.id + "/host", "PUT", { accountID: admin.id });
  assert.ok((await admin.request(club.path)).members.some(({ id }) => id === admin.id), "repair makes the administrator an active member");
  await admin.request("admin/clubs/" + club.id + "/host", "PUT", { accountID: member.id });

  const second = await clubOf(member, "Second");
  const successor = await site.host("Successor");
  await successor.request("clubs/join", "POST", { code: (await admin.request(club.path + "/invite", "POST")).code });
  await member.request("me", "DELETE", { currentPassword: "Member has a passphrase" });
  assert.equal((await admin.request(club.path)).ownerID, admin.id, "a deleted host's club passes to the earliest eligible active member, here the administrator who joined during repair");
  await admin.request(club.path + "/host", "PUT", { memberID: successor.id });
  assert.equal((await successor.request(club.path)).ownerID, successor.id);
  assert.equal((await admin.request(second.path)).ownerID, admin.id, "with no eligible member the club passes to an administrator");
  assert.equal((await successor.request("clubs")).length, 1);
});

test("an administrator whose authority ends mid-request cannot finish granting roles, and concurrent admin changes keep one administrator", async (t) => {
  const site = await lab(t);
  const { admin, server } = site;
  const target = await site.member("Target");
  const second = await site.member("Second Admin");
  await admin.request("admin/accounts/" + second.id, "PATCH", { role: "admin" });
  const secondAdmin = await signIn(server, { username: "second-admin", password: "Second Admin has a passphrase" });
  const direct = new DatabaseSync(site.database);
  t.after(() => direct.close());
  const written = () => direct.prepare("SELECT COALESCE(sum(count), 0) AS n FROM request_limits WHERE key LIKE ?").get("write:" + admin.id + ":%").n;
  const before = written();
  let pending;
  const finished = new Promise((resolve, reject) => {
    pending = httpRequest(origin(server) + "/v1/admin/accounts/" + target.id, { method: "PATCH",
      headers: { "Content-Type": "application/json", Authorization: "Bearer " + admin.token } }, (response) => {
      let text = "";
      response.on("data", (chunk) => { text += chunk; });
      response.on("end", () => resolve({ status: response.statusCode, body: JSON.parse(text) }));
    });
    pending.on("error", reject);
    pending.write("{");
  });
  for (let attempt = 0; written() === before; attempt++) {
    assert.ok(attempt < 400, "the pending request did not reach the authenticated route");
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
  await secondAdmin.request("admin/accounts/" + admin.id, "PATCH", { disabled: true });
  pending.end("\"role\":\"admin\"}");
  const outcome = await finished;
  assert.deepEqual([outcome.status, outcome.body.code], [403, "admin_required"]);
  assert.equal((await secondAdmin.request("admin")).accounts.find(({ id }) => id === target.id).role, "member");
  await secondAdmin.request("admin/accounts/" + admin.id, "PATCH", { disabled: false });

  const first = await signIn(server, operator);
  const outcomes = await Promise.all([
    first.request("admin/accounts/" + second.id, "PATCH", { role: "host" }, undefined).catch((error) => error),
    secondAdmin.request("me", "DELETE", { currentPassword: "Second Admin has a passphrase" }, undefined).catch((error) => error),
  ]);
  const admins = direct.prepare("SELECT count(*) AS n FROM accounts WHERE role = 'admin' AND disabled_at IS NULL").get().n;
  assert.ok(admins >= 1, "concurrent demotion and deletion left " + admins + " administrators: " + JSON.stringify(outcomes.map(String)));
});
