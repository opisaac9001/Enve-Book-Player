// Release check for a clean install. Everything runs against a throwaway database in a new temporary folder (or a uniquely
// named Docker container, volume and image), on loopback only, with an environment built from scratch so no operator
// configuration, catalog or credential is ever read. Every fixture it creates is removed on success, failure or interrupt.
//
//   node scripts/verify-release.mjs            Node runtime: full walkthrough including hosted copies and a restored restart
//   node scripts/verify-release.mjs --docker   Built image: packaging, setup, walkthrough without catalogs, backup and restore

import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer, request as httpRequest } from "node:http";
import { tmpdir } from "node:os";
import { join, posix } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { publicAssets } from "../src/homelab/reader-assets.mjs";

const root = fileURLToPath(new URL("..", import.meta.url));
const publicRoot = join(root, "public");
const { values: options } = parseArgs({ options: { docker: { type: "boolean", default: false } } });
const run = randomBytes(4).toString("hex");
const temp = mkdtempSync(join(tmpdir(), "book-club-release-check-"));
const children = new Set();
const cleanups = [];

const sha256 = (bytes) => createHash("sha256").update(bytes).digest("hex");
const secret = () => randomBytes(18).toString("base64url");
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// Child processes inherit nothing from the operator's shell: BOOK_CLUB_*, catalog tokens and NODE_OPTIONS stay out.
function exec(command, args, { env = {}, input, cwd = root } = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { cwd, env: { PATH: process.env.PATH, ...env }, stdio: ["pipe", "pipe", "pipe"] });
    children.add(child);
    let stdout = "";
    let stderr = "";
    child.stdout.on("data", (chunk) => { stdout += chunk; });
    child.stderr.on("data", (chunk) => { stderr += chunk; });
    child.once("error", reject);
    child.once("close", (code) => {
      children.delete(child);
      resolve({ code, stdout, stderr });
    });
    child.stdin.end(input);
  });
}

function startProcess(command, args, env) {
  const child = spawn(command, args, { cwd: root, env: { PATH: process.env.PATH, ...env }, stdio: ["ignore", "pipe", "pipe"] });
  children.add(child);
  child.output = "";
  child.stdout.on("data", (chunk) => { child.output += chunk; });
  child.stderr.on("data", (chunk) => { child.output += chunk; });
  child.once("close", () => children.delete(child));
  return child;
}

async function stopProcess(child) {
  if (child.exitCode != null || child.signalCode != null) return;
  const closed = new Promise((resolve) => child.once("close", resolve));
  child.kill("SIGTERM");
  if (await Promise.race([closed.then(() => true), wait(5000).then(() => false)])) return;
  child.kill("SIGKILL");
  await closed;
}

function freePort() {
  return new Promise((resolve, reject) => {
    const probe = createServer();
    probe.once("error", reject);
    probe.listen(0, "127.0.0.1", () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
  });
}

async function waitForHealth(base, child) {
  for (let attempt = 0; attempt < 300; attempt++) {
    if (child && child.exitCode != null) throw new Error("The service exited during startup:\n" + child.output.trim());
    try {
      if ((await fetch(base + "/v1/health")).ok) return;
    } catch {}
    await wait(100);
  }
  throw new Error("The service did not answer /v1/health within 30 seconds.");
}

function client(base, token) {
  return async (path, method = "GET", body, expected = 200) => {
    const response = await fetch(base + "/v1/" + path, {
      method,
      headers: { ...(token ? { Authorization: "Bearer " + token } : {}), ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const text = await response.text();
    const json = text ? JSON.parse(text) : null;
    assert.equal(response.status, expected, `${method} /v1/${path} returned ${response.status} ${json?.code ?? ""} ${json?.error ?? ""}`.trim());
    return json;
  };
}

// Raw requests keep the exact path and Host header that fetch would normalize or refuse.
function raw(base, { path, method = "GET", headers = {}, body }) {
  const target = new URL(base);
  return new Promise((resolve, reject) => {
    const request = httpRequest({ host: target.hostname, port: target.port, path, method, headers }, (response) => {
      const chunks = [];
      response.on("data", (chunk) => chunks.push(chunk));
      response.on("end", () => {
        const text = Buffer.concat(chunks).toString("utf8");
        resolve({ status: response.statusCode, headers: response.headers, json: text.startsWith("{") ? JSON.parse(text) : null });
      });
    });
    request.once("error", reject);
    request.end(body);
  });
}

let failures = 0;
async function step(name, operation) {
  try {
    const detail = await operation();
    console.log(`ok   ${name}${detail ? ` (${detail})` : ""}`);
  } catch (error) {
    failures++;
    console.log(`FAIL ${name}\n     ${String(error?.message ?? error).split("\n").join("\n     ")}`);
    throw error;
  }
}

let cleaning;
function cleanup() {
  if (cleaning) return cleaning;
  cleaning = (async () => {
    const failed = (error) => {
      failures++;
      console.log(`FAIL cleanup: ${error.message}`);
    };
    for (const child of [...children]) await stopProcess(child).catch(failed);
    for (const task of cleanups.reverse()) await task().catch(failed);
    cleanups.length = 0;
    try { rmSync(temp, { recursive: true, force: true }); } catch (error) { failed(error); }
  })();
  return cleaning;
}

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.once(signal, () => {
    console.log(`\nInterrupted; removing fixtures from run ${run}.`);
    cleanup().finally(() => process.exit(130));
  });
}

// A same-origin OPDS 2 feed with one open-access PDF, so hosting is exercised without any real library server.
async function startCatalogFixture() {
  const book = Buffer.concat([Buffer.from("%PDF-1.4\n% release check\n"), randomBytes(4096), Buffer.from("\n%%EOF\n")]);
  const feed = JSON.stringify({
    metadata: { title: "Release check catalog" },
    links: [{ rel: "self", href: "/opds", type: "application/opds+json" }],
    publications: [{
      metadata: { identifier: "urn:release-check:" + run, title: "Release Check Edition", author: "Fixture Author" },
      links: [{ rel: "http://opds-spec.org/acquisition/open-access", href: "/files/release-check.pdf", type: "application/pdf" }],
    }],
  });
  const server = createServer((request, response) => {
    if (request.url === "/opds") response.writeHead(200, { "Content-Type": "application/opds+json" }).end(feed);
    else if (request.url === "/files/release-check.pdf") response.writeHead(200, { "Content-Type": "application/pdf", "Content-Length": book.length }).end(book);
    else response.writeHead(404).end();
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const close = () => new Promise((resolve) => server.close(() => resolve()));
  cleanups.push(() => server.listening ? close() : Promise.resolve());
  return { url: `http://127.0.0.1:${server.address().port}/opds`, book, close };
}

function localTarget(catalog) {
  const database = join(temp, "data", "book-club.sqlite");
  const config = join(temp, "catalogs.json");
  writeFileSync(config, JSON.stringify([{ id: "release-check", name: "Release check catalog", type: "opds", url: catalog.url, shareFiles: true }]));
  const node = (script, args, input) => exec(process.execPath, [join("src", "homelab", script), ...args], { input });
  return {
    name: "Node " + process.version,
    hosting: true,
    database,
    async start(path = database, withCatalog = true) {
      const port = await freePort();
      const child = startProcess(process.execPath, [join("src", "homelab", "server.mjs")], {
        BOOK_CLUB_HOST: "127.0.0.1", BOOK_CLUB_PORT: String(port), BOOK_CLUB_DATABASE: path,
        ...(withCatalog ? { BOOK_CLUB_CATALOG_CONFIG: config } : {}),
      });
      const base = `http://127.0.0.1:${port}`;
      await waitForHealth(base, child);
      return { base, stop: () => stopProcess(child) };
    },
    setup: (args, input) => node("setup.mjs", [...args, "--database", database], input),
    maintenance: (command, args) => node("maintenance.mjs", [command, ...args]),
    path: (...parts) => join(temp, ...parts),
    fetchBackup: async (path) => path,
  };
}

async function dockerTarget() {
  // The Docker client keeps its own context and config; nothing Book Club-specific is passed through.
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) => key === "HOME" || key.startsWith("DOCKER_")));
  const docker = (...args) => exec("docker", args, { env });
  const required = async (...args) => {
    const result = await docker(...args);
    if (result.code !== 0) throw new Error(`docker ${args[0]} failed:\n${result.stderr.trim()}`);
    return result.stdout.trim();
  };
  const name = "enve-book-club-verify-" + run;
  const image = "enve-book-club-verify:" + run;
  await step("Docker daemon reachable", async () => "server " + await required("version", "--format", "{{.Server.Version}}"));
  await step("Image builds from BookClubsServer", async () => {
    await required("build", "--label", "org.enve.verify-run=" + run, "-t", image, ".");
    cleanups.push(() => required("image", "rm", image));
    return image;
  });
  await step("Image carries its licence and source label", async () => {
    const labels = JSON.parse(await required("image", "inspect", "--format", "{{json .Config.Labels}}", image));
    assert.equal(labels["org.opencontainers.image.licenses"], "AGPL-3.0-only");
    assert.match(labels["org.opencontainers.image.source"] ?? "", /^https:\/\//u);
  });
  const port = await freePort();
  cleanups.push(() => required("rm", "-f", "-v", name));
  // An anonymous volume for /data goes away with `rm -v`; no named volume or compose project is created.
  await required("run", "-d", "--name", name, "--label", "org.enve.verify-run=" + run, "-p", `127.0.0.1:${port}:8794`, "-v", "/data", image);
  const base = `http://127.0.0.1:${port}`;
  const inContainer = (args, input) => exec("docker", ["exec", "-i", name, "node", ...args], { input, env });
  return {
    name: "Docker image " + image,
    hosting: false,
    database: "/data/book-club.sqlite",
    async start() {
      try {
        await waitForHealth(base);
      } catch (error) {
        throw new Error(error.message + "\n" + (await docker("logs", "--tail", "40", name)).stderr.trim());
      }
      return { base, stop: async () => {} };
    },
    setup: (args, input) => inContainer(["src/homelab/setup.mjs", ...args], input),
    maintenance: (command, args) => inContainer(["src/homelab/maintenance.mjs", command, ...args]),
    path: (...parts) => posix.join("/data", "release-check", ...parts),
    async fetchBackup(path) {
      const local = join(temp, "copied-" + posix.basename(path));
      await required("cp", `${name}:${path}`, local);
      return local;
    },
  };
}

function verifyBundle(bundle) {
  const manifest = JSON.parse(readFileSync(join(bundle, "manifest.json"), "utf8"));
  assert.equal(manifest.format, "enve-book-club-backup");
  for (const file of manifest.files) {
    const bytes = readFileSync(join(bundle, ...file.path.split("/")));
    assert.equal(bytes.length, file.bytes, file.path + " size");
    assert.equal(sha256(bytes), file.sha256, file.path + " hash");
  }
  return manifest;
}

// References a browser follows: static imports everywhere, plus literal dynamic imports, URLs and HTML/CSS links in first-party
// files. Vendor dynamic imports name optional Foliate formats that are deliberately not shipped.
function bundledReferences(served) {
  const missing = [];
  const firstParty = (path) => !path.startsWith("/vendor/");
  const resolveFrom = (from, specifier) => specifier.startsWith("/") ? specifier : posix.join(posix.dirname(from), specifier);
  const require = (from, specifier) => {
    if (!/^(?:\.{1,2}\/|\/(?!\/))/u.test(specifier)) return;
    const path = resolveFrom(from, specifier.split(/[?#]/u)[0]);
    const present = path.endsWith("/") ? [...served].some((asset) => asset.startsWith(path) && asset !== path) : served.has(path);
    if (!present) missing.push(`${from} -> ${specifier}`);
  };
  for (const [path, [file]] of publicAssets()) {
    const source = readFileSync(file, "utf8");
    const from = path.endsWith("/") ? path + "index.html" : path;
    if (/\.(?:m?js)$/u.test(from)) {
      for (const match of source.matchAll(/(?:^|[;\n])\s*(?:import|export)\s*(?:[\w$*\s,]*\{[^}]*\}|[\w$*\s,]+?)\s*from\s*(["'])([^"'\n]+)\1/gu)) require(from, match[2]);
      for (const match of source.matchAll(/(?:^|[;\n])\s*import\s*(["'])([^"'\n]+)\1/gu)) require(from, match[2]);
      if (firstParty(path)) {
        for (const match of source.matchAll(/\bimport\(\s*(["'])([^"'\n]+)\1\s*\)/gu)) require(from, match[2]);
        for (const match of source.matchAll(/new URL\(\s*(["'])([^"'\n]+)\1\s*[,+]/gu)) require(from, match[2]);
      }
    } else if (from.endsWith(".html")) {
      for (const match of source.matchAll(/\b(?:src|href)="([^"]+)"/gu)) require(from, match[1]);
    } else if (from.endsWith(".css") && firstParty(path)) {
      for (const match of source.matchAll(/url\(\s*["']?([^"')]+)["']?\s*\)/gu)) if (!match[1].startsWith("data:")) require(from, match[1]);
    }
  }
  // PDF.js loads these by URL at runtime (see reader/pdf-view.mjs), so no import names them.
  for (const path of ["pdf.worker.mjs", "text_layer_builder.css", "cmaps/", "standard_fonts/"]) require("/vendor/pdfjs/pdf.mjs", "./" + path);
  return missing;
}

async function verifyAssets(base) {
  const assets = publicAssets().set("/openapi.json", [new URL("../protocol/openapi.json", import.meta.url), "application/json; charset=utf-8"]);
  await step("Every bundled asset reference resolves", async () => {
    const missing = bundledReferences(new Set(assets.keys()));
    assert.deepEqual(missing, [], "Unresolved references:\n" + missing.join("\n"));
    return assets.size + " files";
  });
  await step("Every bundled asset is served with its bytes, type and policy", async () => {
    for (const [path, [file, type, policy]] of assets) {
      const response = await fetch(base + path);
      const body = Buffer.from(await response.arrayBuffer());
      assert.equal(response.status, 200, path);
      assert.equal(response.headers.get("content-type"), type, path);
      assert.equal(sha256(body), sha256(readFileSync(file)), path + " differs from the source tree");
      assert.equal(response.headers.get("x-content-type-options"), "nosniff", path);
      assert.match(response.headers.get("content-security-policy") ?? "", policy ? /frame-ancestors 'self'/u : /frame-ancestors 'none'/u, path);
    }
    const tag = (await fetch(base + "/", { method: "HEAD" })).headers.get("etag");
    assert.equal((await fetch(base + "/", { headers: { "If-None-Match": tag } })).status, 304);
  });
  await step("Server source, configuration and traversal paths are not served", async () => {
    for (const path of ["/package.json", "/src/worker.mjs", "/src/homelab/server.mjs", "/migrations/0001_clubs.sql", "/protocol/openapi.json",
      "/config/catalogs.example.json", "/.env", "/reader/../../package.json", "/%2e%2e/package.json", "/vendor/../../src/worker.mjs", "/index.html"]) {
      const { status } = await raw(base, { path });
      assert.ok(status === 404 || status === 400, `${path} returned ${status}`);
    }
    assert.equal((await raw(base, { path: "/", method: "POST" })).status, 404);
  });
}

async function scenario(target, catalog) {
  const service = await target.start();
  const { base } = service;
  const anonymous = client(base);
  const people = {
    admin: { name: "Release Admin", username: "release-admin", password: secret() },
    host: { name: "Release Host", username: "release-host", password: secret() },
    member: { name: "Release Member", username: "release-member", password: secret() },
    outsider: { name: "Release Outsider", username: "release-outsider", password: secret() },
  };
  const secrets = Object.values(people).map(({ password }) => password);
  const signIn = async ({ username, password }) => {
    const session = await anonymous("sessions", "POST", { username, password }, 201);
    secrets.push(session.token);
    return { id: session.account.id, token: session.token, request: client(base, session.token) };
  };

  let advertised = [];
  await step("Fresh instance defaults: invitation-only, no administrator", async () => {
    const discovery = await anonymous("discovery");
    advertised = discovery.features;
    assert.equal(discovery.registration, "invite");
    assert.match(discovery.source, /^https?:\/\//u);
    const features = ["clubs", "roles", "signup-invitations", "welcome-invitations", "instance-diagnostics", "password-accounts", "browser-sessions",
      ...(target.hosting ? ["catalogs", "hosted-copies", "reader-positions"] : [])];
    for (const feature of features) assert.ok(discovery.features.includes(feature), "discovery lacks " + feature);
    assert.equal((await anonymous("accounts", "POST", { name: "Visitor", username: "visitor", password: secret() }, 403)).code, "invitation_required");
    assert.ok((await (await fetch(base + "/openapi.json")).json()).openapi, "openapi.json has no version");
    return target.hosting ? "catalog features advertised" : "no catalogs configured";
  });

  let recoveryKey;
  await step("Setup CLI creates the first administrator once", async () => {
    const args = ["--name", people.admin.name, "--username", people.admin.username, "--secrets-stdin"];
    const created = await target.setup(args, people.admin.password + "\n");
    assert.equal(created.code, 0, created.stderr);
    recoveryKey = /Recovery key[^:]*: ([A-Z0-9]+)/u.exec(created.stdout)?.[1];
    assert.ok(recoveryKey, "setup printed no recovery key");
    secrets.push(recoveryKey);
    const again = await target.setup(["--name", "Second", "--username", "second-admin", "--secrets-stdin"], secret() + "\n");
    assert.notEqual(again.code, 0);
    assert.match(again.stderr, /already has an administrator/u);
  });

  const admin = await signIn(people.admin);
  let host;
  let member;
  let outsider;
  await step("Administrator invites a host and grants hosting", async () => {
    assert.equal((await admin.request("me")).role, "admin");
    await admin.request("admin/registration", "PUT", { policy: "invite" });
    const invitation = await admin.request("admin/invitations", "POST", { expiresInDays: 1, maxUses: 1 }, 201);
    await anonymous("accounts", "POST", { ...people.host, invitation: invitation.code }, 201);
    assert.equal((await anonymous("accounts", "POST", { name: "Late", username: "late", password: secret(), invitation: invitation.code }, 404)).code, "invitation_invalid");
    host = await signIn(people.host);
    assert.equal((await host.request("me")).role, "member");
    await admin.request("admin/accounts/" + host.id, "PATCH", { role: "host", ...(target.hosting ? { canHost: true } : {}) });
    if (target.hosting) await admin.request("admin/catalogs/release-check/grants/" + host.id, "PUT");
    assert.equal((await host.request("me")).role, "host");
  });

  let club;
  await step("Host starts the first club and a welcome invitation signs a member up into it", async () => {
    const { id } = await host.request("clubs", "POST", { name: "Release Check Club",
      read: { title: "Release Check Edition", checkpoints: [{ label: "Part 1" }, { label: "Part 2" }] } }, 201);
    const read = (await host.request("clubs/" + id)).reads[0].id;
    const readPath = `clubs/${id}/reads/${read}`;
    club = { id, path: "clubs/" + id, read, readPath, checkpoint: (await host.request(readPath)).checkpoints[0].id };
    const { code: clubCode } = await host.request(club.path + "/invite", "POST");
    const welcome = await admin.request("admin/invitations", "POST", { expiresInDays: 1, maxUses: 1, clubCode }, 201);
    assert.equal(welcome.clubID, id);
    const created = await anonymous("accounts", "POST", { ...people.member, invitation: welcome.code, clubCode }, 201);
    assert.equal(created.joinedClubID, id);
    member = await signIn(people.member);
    assert.ok((await member.request("clubs")).some((entry) => entry.id === id), "member is not in the club");
    const plain = await admin.request("admin/invitations", "POST", { expiresInDays: 1, maxUses: 1 }, 201);
    await anonymous("accounts", "POST", { ...people.outsider, invitation: plain.code }, 201);
    outsider = await signIn(people.outsider);
  });

  await step("Roles are enforced", async () => {
    await anonymous("me", "GET", undefined, 401);
    assert.equal((await member.request("clubs", "POST", { name: "Nope" }, 403)).code, "host_required");
    for (const account of [member, host]) {
      assert.equal((await account.request("admin", "GET", undefined, 403)).code, "admin_required");
      assert.equal((await account.request("admin/diagnostics", "GET", undefined, 403)).code, "admin_required");
      await account.request("admin/accounts/" + account.id, "PATCH", { role: "admin" }, 403);
    }
    await member.request(club.path + "/invite", "POST", undefined, 403);
    await member.request(club.path + "/reads", "POST", { title: "Hijack", checkpoints: [] }, 403);
    await member.request(club.path, "DELETE", undefined, 403);
    await outsider.request(club.path, "GET", undefined, 404);
    await outsider.request(club.readPath + "/threads/general", "GET", undefined, 404);
    if (target.hosting) {
      await member.request(club.path + "/catalog/release-check", "GET", undefined, 403);
      await member.request(club.readPath + "/copy", "POST", { sourceID: "release-check", publicationID: "x", format: "ebook" }, 403);
    }
  });

  await step("Members check in, share progress by choice and discuss", async () => {
    await member.request(`${club.readPath}/checkpoints/${club.checkpoint}/complete`, "PUT", {});
    const { epoch } = await member.request(club.readPath + "/sharing", "PUT", { enabled: true, presence: false });
    await member.request(club.readPath + "/progress", "PUT", { fraction: 0.42, observedAt: Date.now(), active: false, epoch });
    const shared = (await host.request(club.readPath)).progress.find(({ accountID }) => accountID === member.id);
    assert.equal(shared?.fraction, 0.42);
    const { id: post } = await member.request(club.readPath + "/threads/general", "POST", { body: "Release check discussion post" }, 201);
    assert.ok((await host.request(club.readPath + "/threads/general")).posts.some(({ id }) => id === post));
    await member.request(club.readPath + "/notes", "POST", { body: "Private release check note" }, 201);
    assert.deepEqual((await admin.request(club.readPath + "/notes")).notes, [], "a private note leaked to the administrator");
    club.post = post;
  });

  // Features from the "together" contract are checked only when the build advertises them.
  if (advertised.includes("reading-map")) {
    await step("Reading map shows check-ins and opted-in progress to members only", async () => {
      const map = await member.request(club.readPath + "/map");
      const me = map.readers.find(({ accountID }) => accountID === member.id);
      assert.equal(me?.checkpointID, club.checkpoint);
      assert.equal(me?.fraction, 0.42);
      assert.equal(map.viewer.sharing, true);
      await outsider.request(club.readPath + "/map", "GET", undefined, 404);
    });
  }
  if (advertised.includes("nomination-reasons")) {
    await step("Nominations carry reasons inside the club", async () => {
      await member.request(club.path + "/nominations", "POST", { name: "Release Check Sequel", author: "Fixture Author", reason: "Same author" }, 201);
      const next = await host.request(club.path + "/next");
      assert.equal(next.nominations.find(({ name }) => name === "Release Check Sequel")?.reason, "Same author");
      await outsider.request(club.path + "/next", "GET", undefined, 404);
    });
  }

  if (target.hosting) {
    await step("Host shares a copy from the granted catalog and members download it", async () => {
      const { publications } = await host.request(club.path + "/catalog/release-check");
      const [item] = publications;
      assert.ok(item?.shareableFormats?.includes("ebook"), "the fixture edition is not shareable");
      assert.equal(JSON.stringify(publications).includes("127.0.0.1"), false, "the catalog address reached the browser API");
      await host.request(club.readPath + "/copy", "POST", { sourceID: "release-check", publicationID: item.id, format: "ebook" }, 202);
      let status;
      for (let attempt = 0; attempt < 200 && (status = await host.request(club.readPath + "/copy")).importing; attempt++) await wait(50);
      assert.equal(status.error, null);
      club.copy = status.copy;
      const file = `${base}/v1/${club.readPath}/copy/${club.copy.id}/files/0`;
      assert.equal((await fetch(file)).status, 401);
      assert.equal((await fetch(file, { headers: { Authorization: "Bearer " + outsider.token } })).status, 404);
      const download = await fetch(file, { headers: { Authorization: "Bearer " + member.token } });
      assert.equal(download.status, 200);
      assert.equal(sha256(Buffer.from(await download.arrayBuffer())), sha256(catalog.book));
    });
  }

  await step("Browser sessions stay on loopback until a public origin is set", async () => {
    const body = JSON.stringify({ username: people.member.username, password: people.member.password });
    const json = { "Content-Type": "application/json" };
    const lan = new URL(base);
    lan.hostname = "club.lan";
    const remote = await raw(base, { path: "/v1/browser/sessions", method: "POST", body, headers: { ...json, Host: lan.host, Origin: lan.origin } });
    assert.equal(remote.json?.code, "origin_unconfigured");
    const signedIn = await raw(base, { path: "/v1/browser/sessions", method: "POST", body, headers: { ...json, Origin: base } });
    assert.equal(signedIn.status, 201);
    assert.equal(signedIn.json?.token, undefined, "a browser session exposed its token");
    const setCookie = signedIn.headers["set-cookie"]?.[0] ?? "";
    assert.match(setCookie, /HttpOnly/u);
    assert.match(setCookie, /SameSite=Strict/u);
    const cookie = setCookie.split(";")[0];
    secrets.push(cookie.split("=")[1]);
    const me = await raw(base, { path: "/v1/me", headers: { Cookie: cookie } });
    assert.ok(me.json?.csrfToken);
    const signOut = (headers) => raw(base, { path: "/v1/me/session", method: "DELETE", headers: { Cookie: cookie, ...headers } });
    assert.equal((await signOut({ Origin: base })).json?.code, "csrf_required");
    assert.equal((await signOut({ Origin: "http://evil.invalid", "X-CSRF-Token": me.json.csrfToken })).json?.code, "origin_mismatch");
    assert.equal((await signOut({ Origin: base, "X-CSRF-Token": me.json.csrfToken })).status, 200);
    assert.equal((await raw(base, { path: "/v1/me", headers: { Cookie: cookie } })).status, 401);
  });

  await step("Diagnostics report a complete, current setup without secrets or paths", async () => {
    await admin.request("admin/setup", "PUT", { completed: true });
    const diagnostics = await admin.request("admin/diagnostics");
    assert.equal(diagnostics.runtime, "homelab");
    assert.equal(diagnostics.schema.current, true);
    assert.deepEqual(diagnostics.schema.pending, []);
    assert.equal(diagnostics.counts.clubs, 1);
    assert.equal(diagnostics.counts.hosts, 1);
    const pending = diagnostics.setup.steps.filter(({ id, done }) => !done && (target.hosting || id !== "library")).map(({ id }) => id);
    assert.deepEqual(pending, [], "setup steps still open");
    assert.ok(diagnostics.setup.completedAt);
    assert.equal(diagnostics.checks.find(({ id }) => id === "schema")?.status, "ok");
    const text = JSON.stringify(diagnostics);
    for (const value of [...secrets, temp, target.database, catalog?.url].filter(Boolean)) {
      assert.equal(text.includes(value), false, "diagnostics expose a secret, path or catalog address");
    }
    return diagnostics.schema.applied.at(-1);
  });

  await verifyAssets(base);

  const backupPath = target.path("backups", "release-check");
  let bundle;
  await step("Online backup while the service runs", async () => {
    const result = await target.maintenance("backup", ["--database", target.database, "--output", backupPath]);
    assert.equal(result.code, 0, result.stderr);
    bundle = await target.fetchBackup(backupPath);
    const manifest = verifyBundle(bundle);
    assert.equal(manifest.files.length, target.hosting ? 2 : 1);
    return `${manifest.files.length} files, hashes verified`;
  });

  await step("Upgrade check reports the live database up to date", async () => {
    const result = await target.maintenance("check", ["--database", target.database]);
    assert.equal(result.code, 0, result.stdout + result.stderr);
    assert.match(result.stdout, /Up to date\./u);
  });

  if (!target.hosting) {
    await step("Restore into a fresh path and check it", async () => {
      const restored = target.path("restored", "book-club.sqlite");
      const result = await target.maintenance("restore", ["--from", backupPath, "--database", restored]);
      assert.equal(result.code, 0, result.stderr);
      const check = await target.maintenance("check", ["--database", restored]);
      assert.match(check.stdout, /Up to date\./u);
      const again = await target.maintenance("restore", ["--from", backupPath, "--database", restored]);
      assert.notEqual(again.code, 0, "restore replaced an existing database");
    });
    await service.stop();
    return;
  }

  await step("Restore refuses a tampered backup and an occupied path", async () => {
    const tampered = join(temp, "tampered");
    cpSync(bundle, tampered, { recursive: true });
    const media = verifyBundle(tampered).files.find(({ path }) => path.startsWith("media/"));
    const victim = join(tampered, ...media.path.split("/"));
    const bytes = readFileSync(victim);
    bytes[bytes.length - 1] ^= 0xff;
    writeFileSync(victim, bytes);
    const refused = join(temp, "refused", "book-club.sqlite");
    const result = await target.maintenance("restore", ["--from", tampered, "--database", refused]);
    assert.notEqual(result.code, 0);
    assert.match(result.stderr, /integrity/u);
    assert.equal(existsSync(refused), false, "a tampered restore left a database behind");
    const occupied = join(temp, "occupied", "book-club.sqlite");
    cpSync(join(bundle, "manifest.json"), occupied);
    const before = sha256(readFileSync(occupied));
    assert.notEqual((await target.maintenance("restore", ["--from", bundle, "--database", occupied])).code, 0);
    assert.equal(sha256(readFileSync(occupied)), before, "restore changed an existing file");
  });

  await service.stop();
  await catalog.close();
  const restoredDatabase = join(temp, "restored", "book-club.sqlite");
  await step("Restored instance starts with clubs, progress, posts and copies intact while the catalog is offline", async () => {
    const result = await target.maintenance("restore", ["--from", bundle, "--database", restoredDatabase]);
    assert.equal(result.code, 0, result.stderr);
    const restored = await target.start(restoredDatabase, false);
    try {
      const again = client(restored.base);
      const reader = await again("sessions", "POST", { username: people.member.username, password: people.member.password }, 201);
      const as = client(restored.base, reader.token);
      assert.ok((await as("clubs")).some(({ id }) => id === club.id));
      assert.equal((await as(club.readPath)).progress.find(({ accountID }) => accountID === member.id)?.fraction, 0.42);
      assert.ok((await as(club.readPath + "/threads/general")).posts.some(({ id }) => id === club.post));
      const download = await fetch(`${restored.base}/v1/${club.readPath}/copy/${club.copy.id}/files/0`, { headers: { Authorization: "Bearer " + reader.token } });
      assert.equal(download.status, 200);
      assert.equal(sha256(Buffer.from(await download.arrayBuffer())), sha256(catalog.book));
      const operator = await again("sessions", "POST", { username: people.admin.username, password: people.admin.password }, 201);
      const diagnostics = await client(restored.base, operator.token)("admin/diagnostics");
      assert.equal(diagnostics.schema.current, true);
    } finally {
      await restored.stop();
    }
  });
}

console.log(`book club release check ${run}; fixtures in ${temp}`);
try {
  const catalog = options.docker ? null : await startCatalogFixture();
  const target = options.docker ? await dockerTarget() : localTarget(catalog);
  console.log(`target: ${target.name}`);
  await scenario(target, catalog);
} catch (error) {
  if (!failures) console.log(`FAIL ${error?.message ?? error}`);
  failures ||= 1;
} finally {
  await cleanup();
}
console.log(failures ? "Release check failed." : "Release check passed. All fixtures were removed.");
process.exitCode = failures ? 1 : 0;
