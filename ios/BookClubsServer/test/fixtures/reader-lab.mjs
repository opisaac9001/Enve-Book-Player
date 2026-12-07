// Throwaway instance plus fixture library for reader checks. Run: node test/fixtures/reader-lab.mjs [--port 8799]

import { createServer } from "node:http";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join as joinPath } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { startServer } from "../../src/homelab/server.mjs";
import { loadCatalogs } from "../../src/homelab/catalogs.mjs";
import { createPasswordService } from "../../src/homelab/passwords.mjs";
import { bootstrapAdministrator } from "../../src/homelab/setup.mjs";
import { openDatabase } from "../../src/homelab/sqlite.mjs";
import { harmlessEPUB, hostileEPUB, samplePDF, silentMP3 } from "./reader-fixtures.mjs";

export const origin = (server) => "http://127.0.0.1:" + server.address().port;
const close = (server) => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
const operator = { name: "Operator", username: "operator", password: "an operator passphrase" };
const passwords = createPasswordService({ cost: 12 });

const books = {
  epub: { title: "The Lantern Road", path: "/files/lantern.epub", type: "application/epub+zip", build: harmlessEPUB },
  hostile: { title: "Hostile Fixture", path: "/files/hostile.epub", type: "application/epub+zip", build: hostileEPUB },
  pdf: { title: "Lantern Notes", path: "/files/lantern.pdf", type: "application/pdf", build: () => samplePDF({ hostile: true }) },
};

async function startLibrary() {
  const files = new Map(Object.values(books).map((book) => [book.path, { type: book.type, data: book.build() }]));
  const tracks = [silentMP3(20), silentMP3(14)];
  const seconds = tracks.map((track) => track.length / 104 * 1152 / 44_100);
  const entries = Object.values(books).map((book, index) => `<entry><id>fixture-${index}</id><title>${book.title}</title>` +
    `<author><name>Fixture Author</name></author><link rel="http://opds-spec.org/acquisition" type="${book.type}" href="${book.path}"/></entry>`);
  const server = createServer((request, response) => {
    const url = new URL(request.url, "http://library.invalid");
    const send = (type, contents) => response.writeHead(200, { "Content-Type": type, "Content-Length": Buffer.byteLength(contents) }).end(contents);
    const json = (value) => send("application/json", JSON.stringify(value));
    const file = files.get(url.pathname);
    if (file) return send(file.type, file.data);
    switch (url.pathname) {
      case "/opds": return send("application/atom+xml", '<feed xmlns="http://www.w3.org/2005/Atom">' + entries.join("") + "</feed>");
      case "/abs/api/libraries/lab/items": return json({ total: 1, results: [{ id: "lantern-audio", mediaType: "book",
        media: { numTracks: 2, duration: 34, metadata: { title: "Lantern Audio", authorName: "Fixture Author" } } }] });
      case "/abs/api/items/lantern-audio": return json({ mediaType: "book", libraryId: "lab", media: {
        audioFiles: [{ index: 1, ino: "101", duration: seconds[0], metadata: { filename: "Part 1.mp3" } },
          { index: 2, ino: "102", duration: seconds[1], metadata: { filename: "Part 2.mp3" } }],
        chapters: [{ id: 0, start: 0, end: 12, title: "Setting out" }, { id: 1, start: 12, end: 26, title: "The long middle" },
          { id: 2, start: 26, end: seconds[0] + seconds[1], title: "Arrival" }] } });
      case "/abs/api/items/lantern-audio/file/101/download": return send("audio/mpeg", tracks[0]);
      case "/abs/api/items/lantern-audio/file/102/download": return send("audio/mpeg", tracks[1]);
      default: return response.writeHead(404).end();
    }
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  return server;
}

function client(server, token) {
  return async (path, method = "GET", body, expected) => {
    const response = await fetch(origin(server) + "/v1/" + path, {
      method,
      headers: { ...(token ? { Authorization: "Bearer " + token } : {}), ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const json = await response.json();
    if (expected !== undefined && response.status !== expected) {
      throw new Error(`${method} ${path} answered ${response.status}, expected ${expected}: ${JSON.stringify(json)}`);
    }
    return json;
  };
}

export async function startLab({ port = 0, ...options } = {}) {
  const directory = await mkdtemp(joinPath(tmpdir(), "book-club-reader-lab-"));
  const database = joinPath(directory, "club.sqlite");
  const setup = openDatabase(database);
  const bootstrap = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const library = await startLibrary();
  const config = joinPath(directory, "catalogs.json");
  await writeFile(config, JSON.stringify([
    { id: "books", name: "Fixture books", type: "opds", url: origin(library) + "/opds", shareFiles: true },
    { id: "audio", name: "Fixture audio", type: "audiobookshelf", url: origin(library) + "/abs", shareFiles: true, libraryId: "lab", tokenEnv: "LAB_TOKEN" },
  ]));
  const catalogs = loadCatalogs(config, { LAB_TOKEN: "fixture-token" });
  const server = await startServer({ port, database, passwords, registration: "open", catalogs, ...options });
  const anonymous = client(server);
  const admin = { id: bootstrap.id, request: client(server, (await anonymous("sessions", "POST", operator, 201)).token) };

  const account = async (name, { host = false } = {}) => {
    const username = name.toLowerCase().replace(/[^a-z0-9]/gu, "-");
    const password = name + " reads by lantern light";
    const created = await anonymous("accounts", "POST", { name, username, password }, 201);
    if (host) {
      await admin.request("admin/accounts/" + created.account.id, "PATCH", { role: "host", canHost: true }, 200);
      for (const catalog of ["books", "audio"]) await admin.request(`admin/catalogs/${catalog}/grants/${created.account.id}`, "PUT", undefined, 200);
    }
    return { id: created.account.id, name, username, password, token: created.token, recoveryKey: created.recoveryKey, request: client(server, created.token) };
  };

  const clubWithCopy = async (host, kind) => {
    const title = kind === "audio" ? "Lantern Audio" : books[kind].title;
    const { id: clubID } = await host.request("clubs", "POST", { name: title + " Readers",
      read: { title, checkpoints: [{ label: "Halfway", trackPosition: 0.5 }, { label: "The end", trackPosition: 1 }] } }, 201);
    const club = "clubs/" + clubID;
    const readID = (await host.request(club, "GET", undefined, 200)).reads[0].id;
    const read = club + "/reads/" + readID;
    const copy = await importCopy(host, club, read, kind);
    return { clubID, readID, club, read, copy };
  };

  const importCopy = async (host, club, read, kind) => {
    const source = kind === "audio" ? "audio" : "books";
    const title = kind === "audio" ? "Lantern Audio" : books[kind].title;
    const { publications } = await host.request(`${club}/catalog/${source}`, "GET", undefined, 200);
    const publication = publications.find((entry) => entry.title === title);
    await host.request(read + "/copy", "POST", { sourceID: source, publicationID: publication.id, format: kind === "audio" ? "audiobook" : "ebook" }, 202);
    for (let attempt = 0; attempt < 400; attempt++) {
      const status = await host.request(read + "/copy", "GET", undefined, 200);
      if (!status.importing) {
        if (status.error || !status.copy) throw new Error("The fixture copy was not imported: " + status.error);
        return status.copy;
      }
      await new Promise((resolve) => setTimeout(resolve, 15));
    }
    throw new Error("The fixture import did not finish.");
  };

  const join = async (member, host, club) => {
    const { code } = await host.request(club + "/invite", "POST", undefined, 200);
    await member.request("clubs/join", "POST", { code }, 200);
  };

  const stop = async () => {
    if (server.listening) await close(server);
    if (library.listening) await close(library);
    await rm(directory, { recursive: true, force: true });
  };
  return { server, library, directory, database, admin, anonymous, account, clubWithCopy, importCopy, join, stop };
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  const { values } = parseArgs({ options: { port: { type: "string", default: "8799" } } });
  const lab = await startLab({ port: Number(values.port) });
  const host = await lab.account("Lab Host", { host: true });
  const reader = await lab.account("Lab Reader");
  const lines = [];
  for (const kind of ["epub", "hostile", "pdf", "audio"]) {
    const club = await lab.clubWithCopy(host, kind);
    await lab.join(reader, host, club.club);
    lines.push(`  ${kind.padEnd(8)} ${origin(lab.server)}/reader/#club=${club.clubID}&read=${club.readID}`);
  }
  console.log(`Reader lab is running at ${origin(lab.server)}\n` +
    `  administrator  ${operator.username} / ${operator.password}\n  host           ${host.username} / ${host.password}\n` +
    `  member         ${reader.username} / ${reader.password}\nSign in at the address above first, then open:\n${lines.join("\n")}\n` +
    "The hostile book must show its HOSTILE-FIXTURE lines, leave window.__bookProbe undefined and request nothing from attacker.invalid or /v1/me.");
  for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, () => lab.stop().then(() => process.exit(0)));
}
