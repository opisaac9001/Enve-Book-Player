import { createHash } from "node:crypto";
import { constants, createWriteStream, existsSync, linkSync, lstatSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, renameSync, rmSync, rmdirSync, statSync,
  unlinkSync, writeFileSync } from "node:fs";
import { open as openFile, statfs } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { backup, DatabaseSync } from "node:sqlite";

export class MaintenanceError extends Error {}

const format = "enve-book-club-backup";
const version = 1;
const migrationName = /^\d+_[a-z_]+\.sql$/u;
const copyID = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/u;
const mediaPath = /^media\/copy-([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})\/(\d{1,3})$/u;
const databaseFile = "database.sqlite";

export const availableMigrations = () => readdirSync(new URL("../../migrations/", import.meta.url)).filter((name) => migrationName.test(name)).sort();

function schema(applied) {
  const available = availableMigrations();
  const known = new Set(available);
  const unknown = applied.filter((name) => !known.has(name));
  const pending = available.filter((name) => !applied.includes(name));
  return { applied, available, pending, unknown, current: !pending.length && !unknown.length };
}

// Inspection and online backup only read: the operator's database is never migrated or written by these tools.
function openReadOnly(path) {
  if (!existsSync(path) || !lstatSync(path).isFile()) throw new MaintenanceError("No database file was found at that path.");
  const database = new DatabaseSync(path, { readOnly: true });
  database.exec("PRAGMA busy_timeout = 5000");
  return database;
}

function appliedIn(database) {
  const table = database.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'book_club_migrations'").get();
  return table ? database.prepare("SELECT name FROM book_club_migrations ORDER BY name").all().map(({ name }) => name) : [];
}

const healthy = (database, pragma = "quick_check") => database.prepare(`PRAGMA ${pragma}`).all().every((row) => Object.values(row)[0] === "ok");

// Read-only upgrade readiness for the operator: what this build would apply on start, and whether the database is newer than the build.
export function inspectDatabase(path) {
  const database = openReadOnly(path);
  try {
    const result = schema(appliedIn(database));
    const intact = healthy(database);
    return { ...result, intact, ready: intact && !result.unknown.length };
  } finally {
    database.close();
  }
}

export function createHostStatus({ database, mediaDirectory = null, publicOrigin = null, trustedProxies = 0, webOrigins = 0 }) {
  const fileBacked = database !== ":memory:";
  const size = (path) => existsSync(path) ? statSync(path).size : 0;
  return {
    async status(DB) {
      const applied = DB.prepare("SELECT name FROM book_club_migrations ORDER BY name").bind().all().results.map(({ name }) => name);
      const { unknown, ...current } = schema(applied);
      let freeBytes = null;
      if (fileBacked) {
        const space = await statfs(dirname(resolve(database)));
        freeBytes = space.bavail * space.bsize;
      }
      return {
        runtime: "homelab",
        publicOrigin: { configured: publicOrigin != null, https: publicOrigin?.startsWith("https://") ?? false },
        network: { trustedProxies, webOrigins },
        schema: current,
        newerThanBuild: unknown,
        storage: { databaseBytes: fileBacked ? size(database) + size(database + "-wal") : null, freeBytes, mediaEnabled: mediaDirectory != null },
      };
    },
  };
}

function hashing(digest, counter) {
  return new Transform({ transform(chunk, _, done) { digest.update(chunk); counter.bytes += chunk.length; done(null, chunk); } });
}

// Opens without following a final symbolic link and insists on a regular file, so a planted link is never read through.
async function openRegular(path) {
  let handle;
  try {
    handle = await openFile(path, constants.O_RDONLY | constants.O_NOFOLLOW);
  } catch {
    throw new MaintenanceError("A file in the backup set is missing or is not a regular file. Nothing was written; try again.");
  }
  if (!(await handle.stat()).isFile()) {
    await handle.close();
    throw new MaintenanceError("A file in the backup set is not a regular file.");
  }
  return handle;
}

async function fileDigest(path) {
  const handle = await openRegular(path);
  const digest = createHash("sha256");
  let bytes = 0;
  for await (const chunk of handle.createReadStream()) {
    digest.update(chunk);
    bytes += chunk.length;
  }
  return { bytes, sha256: digest.digest("hex") };
}

async function copyHashed(source, target) {
  const handle = await openRegular(source);
  const digest = createHash("sha256");
  const counter = { bytes: 0 };
  await pipeline(handle.createReadStream(), hashing(digest, counter), createWriteStream(target, { flags: "wx", mode: 0o600 }));
  return { bytes: counter.bytes, sha256: digest.digest("hex") };
}

const isDirectory = (path) => lstatSync(path, { throwIfNoEntry: false })?.isDirectory() ?? false;

function hostedFiles(database) {
  return database.prepare("SELECT manifest FROM hosted_copies ORDER BY id").all().flatMap(({ manifest }) => {
    const copy = JSON.parse(manifest);
    if (!copyID.test(copy.id) || !Array.isArray(copy.files)) throw new MaintenanceError("A hosted copy record is malformed.");
    return copy.files.map(({ index, bytes }) => {
      if (!Number.isInteger(index) || index < 0 || index > 999 || !Number.isSafeInteger(bytes)) throw new MaintenanceError("A hosted copy record is malformed.");
      return { path: `media/copy-${copy.id}/${index}`, id: copy.id, index, bytes };
    });
  });
}

function emptyOrMissing(path) {
  const stat = lstatSync(path, { throwIfNoEntry: false });
  return !stat || (stat.isDirectory() && readdirSync(path).length === 0);
}

// The live database is snapshotted first with SQLite's online backup, so the service can keep running. The hosted copies to
// include come from that snapshot alone; they are immutable once recorded, and if one is collected mid-backup the whole bundle
// is discarded. The bundle appears under its final name only when complete.
export async function createBackup({ database, mediaDirectory = database + ".hosted-books", output }) {
  const target = resolve(output);
  if (lstatSync(target, { throwIfNoEntry: false })) throw new MaintenanceError("Choose a backup folder that does not exist yet.");
  if (!existsSync(database)) throw new MaintenanceError("No database file was found at that path.");
  mkdirSync(dirname(target), { recursive: true, mode: 0o700 });
  const staging = mkdtempSync(join(dirname(target), ".book-club-backup-"));
  try {
    const source = openReadOnly(database);
    try {
      await backup(source, join(staging, databaseFile));
    } finally {
      source.close();
    }
    const snapshot = new DatabaseSync(join(staging, databaseFile));
    let migrations;
    let media;
    try {
      snapshot.exec("PRAGMA journal_mode = DELETE");
      if (!healthy(snapshot, "integrity_check")) throw new MaintenanceError("The database failed its integrity check. Nothing was backed up.");
      migrations = appliedIn(snapshot);
      if (schema(migrations).unknown.length) throw new MaintenanceError("This database is newer than this build. Back it up with the newer build.");
      snapshot.exec("DELETE FROM request_limits");
      media = hostedFiles(snapshot);
      snapshot.exec("VACUUM");
    } finally {
      snapshot.close();
    }
    const files = [{ path: databaseFile, ...await fileDigest(join(staging, databaseFile)) }];
    for (const file of media) {
      if (!isDirectory(join(mediaDirectory, `copy-${file.id}`))) throw new MaintenanceError("A hosted copy is missing or was removed during the backup. Try again.");
      mkdirSync(join(staging, "media", `copy-${file.id}`), { recursive: true, mode: 0o700 });
      const copied = await copyHashed(join(mediaDirectory, `copy-${file.id}`, String(file.index)), join(staging, file.path));
      if (copied.bytes !== file.bytes) throw new MaintenanceError("A hosted copy changed size during the backup. Try again.");
      files.push({ path: file.path, ...copied });
    }
    writeFileSync(join(staging, "manifest.json"), JSON.stringify({ format, version, createdAt: Date.now(), migrations, files }, null, 2) + "\n", { mode: 0o600 });
    if (lstatSync(target, { throwIfNoEntry: false })) throw new MaintenanceError("Something was created at the backup folder during the backup. Choose another folder.");
    renameSync(staging, target);
    return { migrations, copies: new Set(media.map(({ id }) => id)).size, files: files.length, bytes: files.reduce((total, { bytes }) => total + bytes, 0) };
  } catch (error) {
    rmSync(staging, { recursive: true, force: true });
    throw error;
  }
}

function readManifest(bundle) {
  const path = join(bundle, "manifest.json");
  const stat = lstatSync(path, { throwIfNoEntry: false });
  if (!stat?.isFile() || stat.size > 16_777_216) throw new MaintenanceError("This folder is not a Book Club backup.");
  let manifest;
  try {
    manifest = JSON.parse(readFileSync(path, "utf8"));
  } catch {
    throw new MaintenanceError("The backup manifest is unreadable.");
  }
  if (manifest?.format !== format) throw new MaintenanceError("This folder is not a Book Club backup.");
  if (manifest.version !== version) throw new MaintenanceError("This backup format is not supported by this build.");
  if (!Array.isArray(manifest.migrations) || !manifest.migrations.every((name) => typeof name === "string" && migrationName.test(name))) {
    throw new MaintenanceError("The backup manifest is malformed.");
  }
  if (schema(manifest.migrations).unknown.length) throw new MaintenanceError("This backup comes from a newer build. Upgrade before restoring it.");
  const paths = new Set();
  if (!Array.isArray(manifest.files)) throw new MaintenanceError("The backup manifest is malformed.");
  for (const file of manifest.files) {
    const valid = file && typeof file.path === "string" && (file.path === databaseFile || mediaPath.test(file.path))
      && Number.isSafeInteger(file.bytes) && file.bytes >= 0 && typeof file.sha256 === "string" && /^[a-f0-9]{64}$/u.test(file.sha256);
    if (!valid || paths.has(file.path)) throw new MaintenanceError("The backup manifest is malformed.");
    paths.add(file.path);
  }
  if (!paths.has(databaseFile)) throw new MaintenanceError("The backup has no database.");
  return manifest;
}

// Every entry in the bundle must be the manifest, a listed regular file, or a directory leading to one; links are refused.
function verifyLayout(bundle, manifest) {
  const listed = new Set(manifest.files.map(({ path }) => path));
  const directories = new Set(["media", ...[...listed].filter((path) => path.startsWith("media/")).map((path) => path.slice(0, path.lastIndexOf("/")))]);
  const walk = (relative) => {
    for (const entry of readdirSync(join(bundle, relative), { withFileTypes: true })) {
      const path = relative ? `${relative}/${entry.name}` : entry.name;
      if (entry.isDirectory() && directories.has(path)) walk(path);
      else if (!entry.isFile() || !(listed.has(path) || path === "manifest.json")) throw new MaintenanceError("The backup folder contains unexpected entries.");
    }
  };
  walk("");
}

async function restoreFile(bundle, file, target) {
  const copied = await copyHashed(join(bundle, file.path), target);
  if (copied.bytes !== file.bytes || copied.sha256 !== file.sha256) throw new MaintenanceError("A backup file failed its integrity check. Nothing was restored.");
}

// Restores only into a fresh location, so a running service's files are never overwritten; the database lands last.
export async function restoreBackup({ from, database, mediaDirectory = database + ".hosted-books" }) {
  const bundle = resolve(from);
  const manifest = readManifest(bundle);
  verifyLayout(bundle, manifest);
  const databasePath = resolve(database);
  const mediaRoot = resolve(mediaDirectory);
  if ([databasePath, databasePath + "-wal", databasePath + "-shm"].some((path) => lstatSync(path, { throwIfNoEntry: false }))) {
    throw new MaintenanceError("A database already exists at the restore path. Move it aside or choose a new path.");
  }
  if (!emptyOrMissing(mediaRoot)) throw new MaintenanceError("The hosted-copy folder for the restore is not empty. Move it aside or choose a new path.");
  mkdirSync(dirname(databasePath), { recursive: true, mode: 0o700 });
  mkdirSync(dirname(mediaRoot), { recursive: true, mode: 0o700 });
  const databaseStage = mkdtempSync(join(dirname(databasePath), ".book-club-restore-"));
  const mediaStage = mkdtempSync(join(dirname(mediaRoot), ".book-club-restore-media-"));
  try {
    const stagedDatabase = join(databaseStage, databaseFile);
    await restoreFile(bundle, manifest.files.find(({ path }) => path === databaseFile), stagedDatabase);
    const staged = new DatabaseSync(stagedDatabase);
    try {
      if (!healthy(staged, "integrity_check")) throw new MaintenanceError("The backed-up database failed its integrity check. Nothing was restored.");
      const applied = appliedIn(staged);
      if (applied.join("\n") !== [...manifest.migrations].sort().join("\n")) throw new MaintenanceError("The backup manifest does not match its database.");
      const expected = hostedFiles(staged).map(({ path, bytes }) => `${path}:${bytes}`).sort().join("\n");
      const included = manifest.files.filter(({ path }) => path !== databaseFile).map(({ path, bytes }) => `${path}:${bytes}`).sort().join("\n");
      if (expected !== included) throw new MaintenanceError("The backup's hosted copies do not match its database.");
    } finally {
      staged.close();
    }
    for (const file of manifest.files.filter(({ path }) => path !== databaseFile)) {
      const directory = join(mediaStage, file.path.slice("media/".length, file.path.lastIndexOf("/")));
      mkdirSync(directory, { recursive: true, mode: 0o700 });
      await restoreFile(bundle, file, join(mediaStage, file.path.slice("media/".length)));
    }
    if (!emptyOrMissing(mediaRoot)) throw new MaintenanceError("The hosted-copy folder for the restore is not empty. Move it aside or choose a new path.");
    if (existsSync(mediaRoot)) rmdirSync(mediaRoot);
    renameSync(mediaStage, mediaRoot);
    // A hard link publishes the database without replacing anything that appeared at the path since the checks above.
    try {
      linkSync(stagedDatabase, databasePath);
    } catch {
      renameSync(mediaRoot, mediaStage);
      throw new MaintenanceError("A database appeared at the restore path during the restore. Nothing was replaced.");
    }
    unlinkSync(stagedDatabase);
    rmSync(databaseStage, { recursive: true, force: true });
    const { pending } = schema(manifest.migrations);
    return { migrations: manifest.migrations, pending, files: manifest.files.length };
  } catch (error) {
    rmSync(databaseStage, { recursive: true, force: true });
    rmSync(mediaStage, { recursive: true, force: true });
    throw error;
  }
}

async function main() {
  const [command, ...rest] = process.argv.slice(2);
  const { values } = parseArgs({ args: rest, options: {
    database: { type: "string", default: process.env.BOOK_CLUB_DATABASE ?? "./data/book-club.sqlite" },
    "media-directory": { type: "string", default: process.env.BOOK_CLUB_MEDIA_DIRECTORY || undefined },
    output: { type: "string" }, from: { type: "string" },
  } });
  const media = values["media-directory"] ?? values.database + ".hosted-books";
  process.umask(0o077);
  if (command === "backup") {
    if (!values.output) throw new MaintenanceError("Pass --output with a new folder for the backup.");
    const result = await createBackup({ database: values.database, mediaDirectory: media, output: values.output });
    console.log(`Backup written: ${result.files} files (${result.copies} hosted copies, ${result.bytes} bytes), schema ${result.migrations.at(-1) ?? "empty"}.`);
  } else if (command === "restore") {
    if (!values.from) throw new MaintenanceError("Pass --from with the backup folder to restore.");
    const result = await restoreBackup({ from: values.from, database: values.database, mediaDirectory: media });
    console.log(`Restored ${result.files} files.` + (result.pending.length ? ` The service will apply ${result.pending.length} newer migrations when it starts.` : ""));
  } else if (command === "check") {
    const result = inspectDatabase(values.database);
    console.log(`Node ${process.version}. Schema applied: ${result.applied.at(-1) ?? "none"}. This build: ${result.available.at(-1)}.`);
    if (result.pending.length) console.log(`On start this build applies: ${result.pending.join(", ")}. Back up first.`);
    if (result.unknown.length) console.log(`This database is newer than this build (${result.unknown.join(", ")}). Do not start this build against it.`);
    if (!result.intact) console.log("The database failed its quick integrity check. Restore from a backup.");
    if (result.ready && !result.pending.length) console.log("Up to date.");
    if (!result.ready) process.exitCode = 1;
  } else {
    throw new MaintenanceError("Use backup, restore or check.");
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  main().catch((error) => {
    console.error(error instanceof MaintenanceError ? error.message : "The maintenance task failed. Check the paths and permissions.");
    process.exit(1);
  });
}
