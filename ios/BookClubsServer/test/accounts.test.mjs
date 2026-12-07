import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { DatabaseSync } from "node:sqlite";
import { startServer } from "../src/homelab/server.mjs";
import { createPasswordService } from "../src/homelab/passwords.mjs";
import { bootstrapAdministrator, SetupError } from "../src/homelab/setup.mjs";
import { openDatabase } from "../src/homelab/sqlite.mjs";
import { cookieName } from "../src/homelab/browser.mjs";

const sessionCookie = cookieName(false);

const origin = (server) => "http://127.0.0.1:" + server.address().port;
const close = (server) => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
// Club and session behavior does not depend on the key-derivation cost, so these suites use a cheaper scrypt setting.
// The production default is asserted separately below.
const passwords = createPasswordService({ cost: 12 });
const operator = { name: "Operator", username: "operator", password: "an operator passphrase" };

async function lab(t, options = {}) {
  const directory = await mkdtemp(join(tmpdir(), "book-club-accounts-"));
  const database = join(directory, "club.sqlite");
  const setup = openDatabase(database);
  const admin = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const server = await startServer({ port: 0, database, passwords, ...options });
  t.after(async () => {
    if (server.listening) await close(server);
    await rm(directory, { recursive: true, force: true });
  });
  return { server, database, directory, adminID: admin.id, base: origin(server) };
}

function bearer(server, token) {
  return async (path, method = "GET", body, expected = 200, headers = {}) => {
    const response = await fetch(origin(server) + "/v1/" + path, {
      method,
      headers: { ...(token ? { Authorization: "Bearer " + token } : {}), ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const json = await response.json();
    assert.equal(response.status, expected, method + " " + path + " " + JSON.stringify(json));
    return json;
  };
}

async function signIn(server, credentials) {
  const result = await bearer(server)("sessions", "POST", credentials, 201);
  return { ...result, request: bearer(server, result.token) };
}

function browser(server) {
  const state = { cookie: null, csrf: null };
  const request = async (path, method = "GET", body, expected = 200, headers = {}) => {
    const response = await fetch(origin(server) + "/v1/" + path, {
      method,
      headers: { Origin: origin(server), ...(state.cookie ? { Cookie: state.cookie } : {}), ...(state.csrf ? { "X-CSRF-Token": state.csrf } : {}),
        ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const cookies = response.headers.getSetCookie();
    if (cookies.length) {
      state.cookie = cookies[0].split(";")[0];
      state.cookies = cookies;
    }
    const json = await response.json();
    assert.equal(response.status, expected, method + " " + path + " " + JSON.stringify(json));
    if (json.csrfToken) state.csrf = json.csrfToken;
    return json;
  };
  return { request, state };
}

test("registration is invitation-only by default and legacy profile creation cannot bypass the policy", async (t) => {
  const { server, database, adminID } = await lab(t);
  const anonymous = bearer(server);
  const discovery = await anonymous("discovery");
  assert.equal(discovery.registration, "invite");
  for (const feature of ["password-accounts", "browser-sessions", "signup-invitations", "instance-admin"]) assert.ok(discovery.features.includes(feature), feature);
  assert.match(discovery.source, /^https:\/\//u);
  assert.equal((await anonymous("accounts", "POST", { name: "Walk-in" }, 403)).code, "invitation_required");
  await anonymous("accounts", "POST", { name: "Walk-in", invitation: "short" }, 400);
  assert.equal((await anonymous("accounts", "POST", { name: "Walk-in", invitation: "AAAAAAAAAAAA" }, 404)).code, "invitation_invalid");
  assert.equal((await anonymous("accounts", "POST", { name: "Walk-in", username: "walk.in", password: "a walk-in passphrase" }, 403)).code, "invitation_required");

  const admin = await signIn(server, operator);
  assert.equal(admin.account.id, adminID);
  assert.deepEqual((await admin.request("me")).role, "admin");
  const invitation = await admin.request("admin/invitations", "POST", { maxUses: 3 }, 201);
  assert.match(invitation.code, /^[A-HJ-NP-Z2-9]{12}$/u);
  const legacy = await anonymous("accounts", "POST", { name: "Legacy Member", invitation: invitation.code }, 201);
  assert.deepEqual(Object.keys(legacy).sort(), ["account", "recoveryKey", "token"]);
  assert.deepEqual(legacy.account, { id: legacy.account.id, name: "Legacy Member", username: null });
  const spaced = invitation.code.slice(0, 4) + "-" + invitation.code.slice(4).toLowerCase();
  const member = await anonymous("accounts", "POST", { name: "Reader", username: "Reader.One", password: "a reader passphrase", invitation: spaced }, 201);
  assert.equal(member.account.username, "reader.one");
  assert.equal((await anonymous("accounts", "POST", { name: "Dupe", username: "reader.one", password: "another passphrase", invitation: invitation.code }, 409)).code, "username_taken");
  await anonymous("accounts", "POST", { name: "Third", invitation: invitation.code }, 201);
  assert.equal((await anonymous("accounts", "POST", { name: "Fourth", invitation: invitation.code }, 404)).code, "invitation_invalid");

  const listed = (await admin.request("admin")).invitations;
  assert.ok(listed.every((entry) => entry.code === undefined));
  const revoked = await admin.request("admin/invitations", "POST", {}, 201);
  await admin.request("admin/invitations/" + revoked.id, "DELETE");
  assert.equal((await anonymous("accounts", "POST", { name: "Late", invitation: revoked.code }, 404)).code, "invitation_invalid");
  const expired = await admin.request("admin/invitations", "POST", { expiresInDays: 1 }, 201);
  const direct = new DatabaseSync(database);
  direct.prepare("UPDATE signup_invitations SET expires_at = ? WHERE id = ?").run(Date.now() - 1, expired.id);
  direct.close();
  assert.equal((await anonymous("accounts", "POST", { name: "Late", invitation: expired.code }, 404)).code, "invitation_invalid");
  assert.equal((await admin.request("admin")).invitations.some(({ id }) => id === expired.id), false);
  await admin.request("admin/invitations", "POST", { expiresInDays: 31 }, 400);

  const outsider = bearer(server, member.token);
  assert.equal((await outsider("admin", "GET", undefined, 403)).code, "admin_required");
  assert.equal((await outsider("admin/registration", "PUT", { policy: "open" }, 403)).code, "admin_required");
  await admin.request("admin/registration", "PUT", { policy: "nope" }, 400);
  await admin.request("admin/registration", "PUT", { policy: "closed" });
  assert.equal((await anonymous("discovery")).registration, "closed");
  const unused = await admin.request("admin/invitations", "POST", {}, 201);
  assert.equal((await anonymous("accounts", "POST", { name: "Blocked", invitation: unused.code }, 403)).code, "registration_closed");
  await admin.request("admin/registration", "PUT", { policy: "open" });
  const walkIn = await anonymous("accounts", "POST", { name: "Walk-in" }, 201);
  assert.ok(walkIn.token && walkIn.recoveryKey);
  const restored = await anonymous("sessions", "POST", { recoveryKey: walkIn.recoveryKey }, 201);
  assert.deepEqual(Object.keys(restored).sort(), ["account", "recoveryKey", "token"]);
  assert.equal(restored.recoveryKey, walkIn.recoveryKey);
  const walkInRequest = bearer(server, walkIn.token);
  assert.deepEqual(await walkInRequest("me"), { id: walkIn.account.id, name: "Walk-in", username: null, role: "member", canHost: false, hasPassword: false, recovered: false });
  assert.ok((await walkInRequest("me/recovery", "POST")).recoveryKey);
  await walkInRequest("me/session", "DELETE");
  await walkInRequest("me", "GET", undefined, 401);
  await close(server);
  const restarted = await startServer({ port: 0, database, passwords, registration: "closed" });
  t.after(() => restarted.listening && close(restarted));
  assert.equal((await bearer(restarted)("discovery")).registration, "open", "an administrator's choice outlives the environment seed");
});

test("setup creates exactly one administrator across racing processes and promotes an existing account only once", async (t) => {
  const directory = await mkdtemp(join(tmpdir(), "book-club-setup-"));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const database = join(directory, "club.sqlite");
  const setupScript = fileURLToPath(new URL("../src/homelab/setup.mjs", import.meta.url));
  const runSetup = (username) => new Promise((resolve) => {
    const child = spawn(process.execPath, [setupScript, "--database", database, "--name", "Operator " + username, "--username", username, "--secrets-stdin"],
      { stdio: ["pipe", "pipe", "pipe"] });
    let stdout = "";
    let stderr = "";
    child.stdout.on("data", (chunk) => { stdout += chunk; });
    child.stderr.on("data", (chunk) => { stderr += chunk; });
    child.on("close", (code) => resolve({ code, stdout, stderr }));
    child.stdin.end("a setup passphrase\n");
  });
  const results = await Promise.all([runSetup("first"), runSetup("second")]);
  const winners = results.filter(({ code }) => code === 0);
  assert.equal(winners.length, 1, JSON.stringify(results));
  assert.match(winners[0].stdout, /Recovery key \(shown once, store it privately\): [A-HJ-NP-Z2-9]{32}/u);
  assert.match(results.find(({ code }) => code !== 0).stderr, /already has an administrator/u);

  const database2 = join(directory, "existing.sqlite");
  let server = await startServer({ port: 0, database: database2, passwords, registration: "open" });
  const legacy = await bearer(server)("accounts", "POST", { name: "Early Adopter" }, 201);
  await close(server);
  const direct = openDatabase(database2);
  await assert.rejects(bootstrapAdministrator(direct, passwords, { username: "admin", password: "an admin passphrase", recoveryKey: "A".repeat(32) }),
    (error) => error instanceof SetupError && /No account matches/u.test(error.message));
  assert.deepEqual(await bootstrapAdministrator(direct, passwords, { username: "admin", password: "an admin passphrase", recoveryKey: legacy.recoveryKey }), { id: legacy.account.id, promoted: true });
  await assert.rejects(bootstrapAdministrator(direct, passwords, { name: "Another", username: "second", password: "another passphrase" }),
    (error) => error instanceof SetupError && /already has an administrator/u.test(error.message));
  direct.close();
  server = await startServer({ port: 0, database: database2, passwords });
  t.after(() => server.listening && close(server));
  const admin = await signIn(server, { username: "admin", password: "an admin passphrase" });
  assert.equal(admin.account.id, legacy.account.id);
  assert.deepEqual([(await admin.request("me")).role, (await admin.request("me")).canHost], ["admin", true]);
  await bearer(server, legacy.token)("me", "GET", undefined, 401);
});

test("password sign-in fails generically, throttles before key derivation, and binds tokens to their presentation", async (t) => {
  const { server } = await lab(t, { registration: "open" });
  const anonymous = bearer(server);
  const created = await anonymous("accounts", "POST", { name: "Reader", username: "reader", password: "a reader passphrase" }, 201);
  assert.ok(created.token && created.recoveryKey);
  await anonymous("accounts", "POST", { name: "Half", username: "half" }, 400);
  await anonymous("accounts", "POST", { name: "Short", username: "shorty", password: "short" }, 400);
  await anonymous("accounts", "POST", { name: "Bad", username: "no spaces here", password: "a valid passphrase" }, 400);
  const wrong = await anonymous("sessions", "POST", { username: "reader", password: "not the passphrase" }, 401);
  const unknown = await anonymous("sessions", "POST", { username: "nobody", password: "not the passphrase" }, 401);
  const malformed = await anonymous("sessions", "POST", { username: "!!", password: "not the passphrase" }, 401);
  assert.deepEqual([wrong, unknown, malformed], [wrong, wrong, wrong]);
  assert.equal(wrong.code, "invalid_login");
  for (let attempt = 0; attempt < 9; attempt++) await anonymous("sessions", "POST", { username: "reader", password: "still wrong" }, 401);
  await anonymous("sessions", "POST", { username: "reader", password: "a reader passphrase" }, 429);
  const session = await anonymous("sessions", "POST", { username: "READER ", password: "a reader passphrase" }, 429);
  assert.equal(session.error, "Too many requests. Try again later.");
  const other = await signIn(server, { username: "operator", password: operator.password });
  assert.equal(other.recoveryKey, undefined);
  await bearer(server)("me", "GET", undefined, 401, { Cookie: sessionCookie + "=" + other.token });
  const web = browser(server);
  await web.request("browser/sessions", "POST", operator, 201);
  const cookieToken = web.state.cookie.split("=")[1];
  await bearer(server, cookieToken)("me", "GET", undefined, 401);
  assert.equal((await web.request("me")).id, other.account.id);

  const production = createPasswordService();
  const stored = await production.hash("a reader passphrase");
  assert.match(stored, /^scrypt\$17\$8\$1\$[A-Za-z0-9_-]{22}\$[A-Za-z0-9_-]{43}$/u);
  assert.equal(await production.verify("a reader passphrase", stored), true);
  assert.equal(await production.verify("a reader passphrase ", stored), false);
  assert.equal(await production.verify("a reader passphrase", null), false);
  const tiny = createPasswordService({ cost: 10, concurrency: 1, queue: 1 });
  const outcomes = await Promise.allSettled([tiny.hash("one"), tiny.hash("two"), tiny.hash("three")]);
  assert.equal(outcomes.filter(({ status }) => status === "rejected").length, 1);
  assert.equal(outcomes.find(({ status }) => status === "rejected").reason.status, 503);
});

test("browser sessions use HttpOnly cookies with origin, CSRF and content-type checks and never expose a token", async (t) => {
  const { server, database } = await lab(t, { registration: "open" });
  const base = origin(server);
  const raw = (path, init) => fetch(base + "/v1/" + path, init);
  const payload = JSON.stringify({ name: "Web Reader", username: "web", password: "a browser passphrase" });
  assert.equal((await raw("browser/accounts", { method: "POST", headers: { "Content-Type": "application/json" }, body: payload })).status, 403);
  assert.equal((await raw("browser/accounts", { method: "POST", headers: { "Content-Type": "application/json", Origin: "https://evil.example" }, body: payload })).status, 403);
  assert.equal((await raw("browser/accounts", { method: "POST", headers: { Origin: base }, body: payload })).status, 415);
  assert.equal((await raw("browser/accounts", { method: "POST", headers: { Origin: base, "Content-Type": "text/plain" }, body: payload })).status, 415);
  const web = browser(server);
  const created = await web.request("browser/accounts", "POST", { name: "Web Reader", username: "web", password: "a browser passphrase" }, 201);
  assert.deepEqual(Object.keys(created).sort(), ["account", "recoveryKey"]);
  assert.equal(web.state.cookies.length, 1);
  const cookie = web.state.cookies[0];
  assert.match(cookie, new RegExp("^" + sessionCookie + "=[A-HJ-NP-Z2-9]{52}; Max-Age=2592000; Path=/; HttpOnly; SameSite=Strict$", "u"));
  await web.request("browser/accounts", "POST", { name: "No Password", username: "x" }, 400);
  const first = await web.request("me");
  await (await signIn(server, operator)).request("admin/accounts/" + first.id, "PATCH", { role: "host" });
  const me = await web.request("me");
  assert.match(me.csrfToken, /^[a-f0-9]{64}$/u);
  const token = web.state.cookie.split("=")[1];
  assert.notEqual(me.csrfToken, token);
  assert.equal((await raw("clubs", { method: "POST", headers: { Cookie: web.state.cookie, Origin: base, "Content-Type": "application/json" }, body: "{\"name\":\"Club\"}" })).status, 403);
  assert.equal((await raw("clubs", { method: "POST", headers: { Cookie: web.state.cookie, Origin: base, "Content-Type": "application/json", "X-CSRF-Token": "0".repeat(64) }, body: "{\"name\":\"Club\"}" })).status, 403);
  assert.equal((await raw("clubs", { method: "POST", headers: { Cookie: web.state.cookie, "Content-Type": "application/json", "X-CSRF-Token": me.csrfToken }, body: "{\"name\":\"Club\"}" })).status, 403);
  assert.equal((await raw("clubs", { method: "POST", headers: { Cookie: web.state.cookie, Origin: base, "X-CSRF-Token": me.csrfToken }, body: "{\"name\":\"Club\"}" })).status, 415);
  const club = await web.request("clubs", "POST", { name: "Cookie Club" }, 201);
  assert.ok((await web.request("clubs")).some(({ id }) => id === club.id));
  const probe = await raw("me", { headers: { Cookie: sessionCookie + "=" + token + "; other=1" } });
  assert.equal(probe.status, 200);
  const preflight = await raw("me", { method: "OPTIONS", headers: { Origin: base, "Access-Control-Request-Method": "POST" } });
  assert.equal(preflight.headers.get("Access-Control-Allow-Credentials"), null);

  const direct = new DatabaseSync(database);
  const other = browser(server);
  await other.request("browser/sessions", "POST", { username: "web", password: "a browser passphrase" }, 201);
  direct.prepare("UPDATE sessions SET expires_at = ? WHERE kind = 'browser' AND created_at = (SELECT max(created_at) FROM sessions WHERE kind = 'browser')").run(Date.now() - 1);
  direct.close();
  await other.request("me", "GET", undefined, 401);
  await web.request("me/session", "DELETE");
  assert.equal(web.state.cookies[0], sessionCookie + "=; Max-Age=0; Path=/; HttpOnly; SameSite=Strict");
  web.state.cookie = sessionCookie + "=" + token;
  await web.request("me", "GET", undefined, 401);

  const secure = await startServer({ port: 0, database: ":memory:", passwords, registration: "open", publicOrigin: "https://club.example.net" });
  t.after(() => close(secure));
  const secureBase = origin(secure);
  const home = await fetch(secureBase + "/");
  assert.equal(home.headers.get("Strict-Transport-Security"), "max-age=31536000");
  const loopback = await fetch(secureBase + "/v1/browser/accounts", { method: "POST", headers: { Origin: secureBase, "Content-Type": "application/json" }, body: payload });
  assert.equal(loopback.status, 403);
  const published = await fetch(secureBase + "/v1/browser/accounts", { method: "POST", headers: { Origin: "https://club.example.net", "Content-Type": "application/json" }, body: payload });
  assert.equal(published.status, 201);
  assert.match(published.headers.getSetCookie()[0], /^__Host-book_club_session=[A-HJ-NP-Z2-9]{52}; Max-Age=2592000; Path=\/; HttpOnly; SameSite=Strict; Secure$/u);
  await assert.rejects(startServer({ port: 0, database: ":memory:", publicOrigin: "https://club.example.net/" }), /BOOK_CLUB_PUBLIC_ORIGIN/u);
  await assert.rejects(startServer({ port: 0, database: ":memory:", registration: "anyone" }), /BOOK_CLUB_REGISTRATION/u);
});

test("password changes, recovery resets and deletion need proof of identity and revoke the other sessions", async (t) => {
  const site = await lab(t, { registration: "open" });
  const { server } = site;
  const anonymous = bearer(server);
  const credentials = { username: "reader", password: "the first passphrase" };
  const created = await anonymous("accounts", "POST", { name: "Reader", ...credentials }, 201);
  const first = bearer(server, created.token);
  const second = await signIn(server, credentials);
  const web = browser(server);
  await web.request("browser/sessions", "POST", credentials, 201);
  await web.request("me");
  const bystander = await signIn(server, operator);

  assert.equal((await first("me/password", "PUT", { currentPassword: "wrong", password: "the second passphrase" }, 403)).code, "reauthentication_failed");
  assert.equal((await first("me/password", "PUT", { password: "the second passphrase" }, 403)).code, "reauthentication_failed");
  await first("me/password", "PUT", { currentPassword: credentials.password, password: "short" }, 400);
  await first("me", "GET");
  await second.request("me", "GET");
  assert.equal((await web.request("me/password", "PUT", { currentPassword: "wrong", password: "the second passphrase" }, 403)).code, "reauthentication_failed");
  assert.equal((await web.request("me")).id, created.account.id, "a failed re-authentication keeps the browser session");
  await web.request("me/password", "PUT", { currentPassword: credentials.password, password: "the second passphrase" });
  await first("me", "GET", undefined, 401);
  await second.request("me", "GET", undefined, 401);
  assert.equal((await web.request("me")).hasPassword, true);
  await bystander.request("me");
  await anonymous("sessions", "POST", credentials, 401);
  const third = await signIn(server, { username: "reader", password: "the second passphrase" });

  const race = await Promise.all([1, 2, 3].map(() => fetch(origin(server) + "/v1/sessions", { method: "POST",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify({ recoveryKey: created.recoveryKey }) })));
  assert.deepEqual(race.map(({ status }) => status).sort(), [201, 401, 401], "only one concurrent recovery consumes the key");
  const recovered = await race.find(({ status }) => status === 201).json();
  assert.notEqual(recovered.recoveryKey, created.recoveryKey, "recovering a password account issues a fresh key");
  assert.equal((await bearer(server, recovered.token)("me")).recovered, true);
  const siteDB = new DatabaseSync(site.database);
  t.after(() => siteDB.close());
  const sessionCount = siteDB.prepare("SELECT count(*) AS n FROM sessions WHERE account_id = ?").get(created.account.id).n;
  assert.equal(sessionCount, 1, "losing requests create no session");
  await third.request("me", "GET", undefined, 401);
  await web.request("me", "GET", undefined, 401);
  await anonymous("sessions", "POST", { recoveryKey: created.recoveryKey }, 401);
  const recovery = bearer(server, recovered.token);
  assert.equal((await recovery("me")).recovered, true);
  await recovery("me/password", "PUT", { username: "reader.renamed", password: "the third passphrase" });
  assert.deepEqual([(await recovery("me")).username, (await recovery("me")).recovered], ["reader.renamed", false]);
  assert.equal((await recovery("me/password", "PUT", { password: "the fourth passphrase" }, 403)).code, "reauthentication_failed");
  const stale = await anonymous("sessions", "POST", { recoveryKey: recovered.recoveryKey }, 201);
  siteDB.prepare("UPDATE sessions SET created_at = created_at - 600000 WHERE recovered = 1").run();
  assert.equal((await bearer(server, stale.token)("me")).recovered, false, "recovery proof expires after five minutes");
  assert.equal((await bearer(server, stale.token)("me/password", "PUT", { password: "the fourth passphrase" }, 403)).code, "reauthentication_failed");
  const refreshed = await anonymous("sessions", "POST", { recoveryKey: stale.recoveryKey }, 201);
  const recovery2 = bearer(server, refreshed.token);
  await recovery2("me/password", "PUT", { password: "the third passphrase" });
  await anonymous("sessions", "POST", { username: "reader", password: "the third passphrase" }, 401);
  const renamed = await signIn(server, { username: "reader.renamed", password: "the third passphrase" });

  assert.equal((await renamed.request("me/recovery", "POST", {}, 403)).code, "reauthentication_failed");
  const rotated = await renamed.request("me/recovery", "POST", { currentPassword: "the third passphrase" });
  await recovery2("me", "GET", undefined, 401);
  await anonymous("sessions", "POST", { recoveryKey: refreshed.recoveryKey }, 401);
  const fourth = await signIn(server, { username: "reader.renamed", password: "the third passphrase" });
  await renamed.request("me/sessions", "DELETE");
  await fourth.request("me", "GET", undefined, 401);
  await renamed.request("me");
  await bystander.request("me");
  await bystander.request("me/password", "PUT", { currentPassword: operator.password, password: "a different operator passphrase" });
  await renamed.request("me");

  await renamed.request("me", "DELETE", undefined, 415);
  assert.equal((await renamed.request("me", "DELETE", { currentPassword: "wrong" }, 403)).code, "reauthentication_failed");
  await renamed.request("me");
  const viaRotated = await anonymous("sessions", "POST", { recoveryKey: rotated.recoveryKey }, 201);
  await renamed.request("me", "GET", undefined, 401);
  await bearer(server, viaRotated.token)("me", "DELETE", {});
  await anonymous("sessions", "POST", { username: "reader.renamed", password: "the third passphrase" }, 401);
  await anonymous("sessions", "POST", { recoveryKey: viaRotated.recoveryKey }, 401);
  await bystander.request("me");
});

test("existing databases keep their accounts, sessions and hosting rights, and legacy members can add a password", async (t) => {
  const directory = await mkdtemp(join(tmpdir(), "book-club-migrate-"));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const database = join(directory, "legacy.sqlite");
  const legacy = new DatabaseSync(database);
  legacy.exec("CREATE TABLE book_club_migrations (name TEXT PRIMARY KEY)");
  for (const name of ["0001_clubs.sql", "0002_member_display_name.sql", "0003_reader_notes.sql", "0004_hosted_copies.sql", "0005_discussion_tools.sql"]) {
    legacy.exec(await readFile(new URL("../migrations/" + name, import.meta.url), "utf8"));
    legacy.prepare("INSERT INTO book_club_migrations VALUES (?)").run(name);
  }
  const sha = async (value) => Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))), (byte) => byte.toString(16).padStart(2, "0")).join("");
  const owner = { id: crypto.randomUUID(), token: "A".repeat(52), recoveryKey: "B".repeat(32) };
  const member = { id: crypto.randomUUID(), token: "C".repeat(52), recoveryKey: "D".repeat(32) };
  for (const account of [owner, member]) {
    legacy.prepare("INSERT INTO accounts VALUES (?, ?, ?)").run(account.id, account === owner ? "Founder" : "Early Member", await sha(account.recoveryKey));
    legacy.prepare("INSERT INTO sessions VALUES (?, ?, ?)").run(await sha(account.token), account.id, Date.now() + 86_400_000);
  }
  const clubID = crypto.randomUUID();
  legacy.prepare("INSERT INTO clubs VALUES (?, ?, ?, ?)").run(clubID, "Founders", owner.id, Date.now());
  for (const account of [owner, member]) legacy.prepare("INSERT INTO memberships (club_id, account_id, joined_at, state) VALUES (?, ?, ?, 'active')").run(clubID, account.id, Date.now());
  legacy.close();

  const server = await startServer({ port: 0, database, passwords });
  t.after(() => server.listening && close(server));
  const anonymous = bearer(server);
  const founder = bearer(server, owner.token);
  const early = bearer(server, member.token);
  assert.deepEqual(await founder("me"), { id: owner.id, name: "Founder", username: null, role: "host", canHost: true, hasPassword: false, recovered: false });
  assert.deepEqual(await early("me"), { id: member.id, name: "Early Member", username: null, role: "member", canHost: false, hasPassword: false, recovered: false });
  assert.equal((await founder("clubs"))[0].id, clubID);
  const restored = await anonymous("sessions", "POST", { recoveryKey: member.recoveryKey }, 201);
  assert.deepEqual(Object.keys(restored).sort(), ["account", "recoveryKey", "token"]);

  assert.equal((await anonymous("accounts", "POST", { name: "Newcomer" }, 403)).code, "invitation_required");
  assert.equal((await early("clubs", "POST", { name: "Early Club" }, 403)).code, "host_required");
  const founderClub = await founder("clubs/" + clubID);
  assert.equal(founderClub.reads.length, 0);
  const { id: founderRead } = await founder("clubs/" + clubID + "/reads", "POST", { title: "Persuasion", checkpoints: [] }, 201);
  assert.equal((await early("clubs/" + clubID + "/reads/" + founderRead + "/copy", "POST", {}, 403)).code, "host_required");
  await founder("clubs/" + clubID + "/reads/" + founderRead + "/copy", "POST", {}, 400, undefined);

  assert.equal((await early("me/password", "PUT", { username: "early", password: "an early passphrase" }, 403)).code, "reauthentication_failed");
  const recoveredEarly = bearer(server, restored.token);
  assert.equal((await recoveredEarly("me/password", "PUT", { password: "an early passphrase" }, 400)).code, "invalid_username");
  await recoveredEarly("me/password", "PUT", { username: "early", password: "an early passphrase" });
  assert.equal((await early("me", "GET", undefined, 401)).error, "Your Clubs session ended. Use your recovery key to sign back in.");
  const signedIn = await signIn(server, { username: "early", password: "an early passphrase" });
  assert.equal(signedIn.account.id, member.id);
  assert.equal((await signedIn.request("me")).hasPassword, true);
  await signedIn.request("me/password", "PUT", { password: "a replacement passphrase" }, 403);

  await close(server);
  const setup = openDatabase(database);
  const admin = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const restarted = await startServer({ port: 0, database, passwords });
  t.after(() => close(restarted));
  const administrator = await signIn(restarted, operator);
  const overview = await administrator.request("admin");
  assert.deepEqual(overview.accounts.filter(({ role }) => role === "admin").map(({ id }) => id), [admin.id]);
  assert.deepEqual(overview.accounts.find(({ id }) => id === owner.id), { ...overview.accounts.find(({ id }) => id === owner.id), role: "host", canHost: true, ownedClubs: 1 });
  const granted = await administrator.request("admin/accounts/" + member.id, "PATCH", { role: "host", canHost: true });
  assert.deepEqual([granted.role, granted.canHost], ["host", true]);
  const earlyAgain = bearer(restarted, signedIn.token);
  assert.equal((await earlyAgain("me")).canHost, true);
  const { id: earlyClub } = await earlyAgain("clubs", "POST", { name: "Early Club", read: { title: "Emma", checkpoints: [] } }, 201);
  const earlyRead = (await earlyAgain("clubs/" + earlyClub)).reads[0].id;
  await earlyAgain("clubs/" + earlyClub + "/reads/" + earlyRead + "/copy", "POST", {}, 400);
});

test("administrators manage access without locking themselves out, and disabled accounts lose every session", async (t) => {
  const { server, adminID } = await lab(t, { registration: "open" });
  const anonymous = bearer(server);
  const admin = await signIn(server, operator);
  const reader = await anonymous("accounts", "POST", { name: "Reader", username: "reader", password: "a reader passphrase" }, 201);
  const readerRequest = bearer(server, reader.token);
  const helper = await anonymous("accounts", "POST", { name: "Helper", username: "helper", password: "a helper passphrase" }, 201);
  const helperRequest = bearer(server, helper.token);

  assert.equal((await readerRequest("admin/accounts/" + adminID, "PATCH", { disabled: true }, 403)).code, "admin_required");
  const { id: adminClub } = await admin.request("clubs", "POST", { name: "Operator's club" }, 201);
  assert.equal((await admin.request("me", "DELETE", { currentPassword: operator.password }, 409)).code, "last_admin");
  await admin.request("me");
  assert.equal((await admin.request("clubs/" + adminClub)).ownerID, adminID, "a refused deletion leaves clubs untouched");
  await readerRequest("admin/invitations", "POST", {}, 403);
  await admin.request("admin/accounts/" + adminID, "PATCH", { role: "member" }, 400);
  await admin.request("admin/accounts/" + adminID, "PATCH", { disabled: true }, 400);
  await admin.request("admin/accounts/" + adminID, "PATCH", {}, 400);
  await admin.request("admin/accounts/" + adminID, "PATCH", { canHost: "yes" }, 400);
  await admin.request("admin/accounts/" + crypto.randomUUID(), "PATCH", { canHost: true }, 404);
  assert.equal((await admin.request("admin/accounts/" + adminID, "PATCH", { canHost: true })).canHost, true);
  assert.equal((await admin.request("me")).canHost, true);

  const promoted = await admin.request("admin/accounts/" + helper.account.id, "PATCH", { role: "admin" });
  assert.equal(promoted.role, "admin");
  assert.equal((await helperRequest("me")).role, "admin");
  assert.equal((await helperRequest("admin/accounts/" + adminID, "PATCH", { role: "member" }, 409)).code, "owns_clubs");
  const demoted = await helperRequest("admin/accounts/" + adminID, "PATCH", { role: "host" });
  assert.equal(demoted.role, "host");
  assert.equal((await admin.request("admin", "GET", undefined, 403)).code, "admin_required");
  assert.equal((await admin.request("clubs/" + adminClub)).ownerID, adminID, "a demoted administrator keeps hosting its own club");
  await helperRequest("admin/accounts/" + helper.account.id, "PATCH", { role: "member" }, 400);
  await helperRequest("admin/accounts/" + adminID, "PATCH", { role: "admin" });
  assert.equal((await admin.request("admin/accounts/" + reader.account.id, "PATCH", { role: "owner" }, 400)).error, "Choose the member, host or administrator role.");

  const web = browser(server);
  await web.request("browser/sessions", "POST", { username: "reader", password: "a reader passphrase" }, 201);
  const disabled = await admin.request("admin/accounts/" + reader.account.id, "PATCH", { disabled: true });
  assert.ok(disabled.disabledAt);
  await readerRequest("me", "GET", undefined, 401);
  await web.request("me", "GET", undefined, 401);
  assert.equal((await anonymous("sessions", "POST", { username: "reader", password: "a reader passphrase" }, 403)).code, "account_disabled");
  assert.equal((await anonymous("sessions", "POST", { recoveryKey: reader.recoveryKey }, 403)).code, "account_disabled");
  assert.ok((await admin.request("admin")).accounts.find(({ id }) => id === reader.account.id).disabledAt);
  const enabled = await admin.request("admin/accounts/" + reader.account.id, "PATCH", { disabled: false });
  assert.equal(enabled.disabledAt, null);
  const back = await signIn(server, { username: "reader", password: "a reader passphrase" });
  assert.equal(back.account.id, reader.account.id);
  assert.equal((await back.request("me")).role, "member");
  await back.request("admin/accounts/" + helper.account.id, "PATCH", { disabled: true }, 403);
  assert.equal((await helperRequest("me")).role, "admin");
});

// hold() arms a one-shot gate: the next derivation of that kind reports when it is entered and waits until release().
function gatedPasswords() {
  const gates = { verify: null, hash: null };
  const pass = async (name, work) => {
    const gate = gates[name];
    gates[name] = null;
    const value = await work();
    if (gate) {
      gate.enter();
      await gate.released;
    }
    return value;
  };
  const hold = (name) => {
    const gate = {};
    gate.entered = new Promise((resolve) => { gate.enter = resolve; });
    gate.released = new Promise((resolve) => { gate.release = resolve; });
    gates[name] = gate;
    return gate;
  };
  return { hold, service: {
    hash: (secret) => pass("hash", () => passwords.hash(secret)),
    verify: (secret, stored) => pass("verify", () => passwords.verify(secret, stored)),
  } };
}

test("a sign-in or credential change that races a password change, revocation or disablement cannot commit stale proof", async (t) => {
  const { hold, service } = gatedPasswords();
  const { server, database } = await lab(t, { registration: "open", passwords: service });
  const anonymous = bearer(server);
  const post = (path, body) => fetch(origin(server) + "/v1/" + path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  const created = await anonymous("accounts", "POST", { name: "Racer", username: "racer", password: "the original passphrase" }, 201);
  const first = bearer(server, created.token);
  const direct = new DatabaseSync(database);
  t.after(() => direct.close());
  const sessions = () => direct.prepare("SELECT count(*) AS n FROM sessions WHERE account_id = ?").get(created.account.id).n;

  let gate = hold("verify");
  const pendingLogin = post("sessions", { username: "racer", password: "the original passphrase" });
  await gate.entered;
  await first("me/password", "PUT", { currentPassword: "the original passphrase", password: "the replacement passphrase" });
  gate.release();
  const login = await pendingLogin;
  assert.equal(login.status, 401);
  assert.equal((await login.json()).code, "invalid_login");
  assert.equal(sessions(), 1, "the stale sign-in opened no session");

  const second = await signIn(server, { username: "racer", password: "the replacement passphrase" });
  gate = hold("hash");
  const pendingChange = fetch(origin(server) + "/v1/me/password", { method: "PUT", headers: { "Content-Type": "application/json", Authorization: "Bearer " + created.token },
    body: JSON.stringify({ currentPassword: "the replacement passphrase", password: "the third passphrase" }) });
  await gate.entered;
  await second.request("me/sessions", "DELETE");
  gate.release();
  const change = await pendingChange;
  assert.equal(change.status, 409);
  assert.equal((await change.json()).code, "credentials_changed");
  await second.request("me");
  await anonymous("sessions", "POST", { username: "racer", password: "the third passphrase" }, 401);
  const third = await signIn(server, { username: "racer", password: "the replacement passphrase" });

  const admin = await signIn(server, operator);
  gate = hold("verify");
  const pendingDisabled = post("sessions", { username: "racer", password: "the replacement passphrase" });
  await gate.entered;
  await admin.request("admin/accounts/" + created.account.id, "PATCH", { disabled: true });
  gate.release();
  const disabled = await pendingDisabled;
  assert.equal(disabled.status, 403);
  assert.equal((await disabled.json()).code, "account_disabled");
  assert.equal(sessions(), 0);
  await third.request("me", "GET", undefined, 401);
});
