import { randomUUID } from "node:crypto";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { code, hash, HTTPError, normalizeCode, password as passwordInput, text, username as usernameInput } from "../http.mjs";
import { createPasswordService } from "./passwords.mjs";
import { openDatabase } from "./sqlite.mjs";

export class SetupError extends Error {}

const noAdministrator = "NOT EXISTS (SELECT 1 FROM accounts WHERE role = 'admin')";

// Created from the host, never by a visitor; the guarded write transaction leaves exactly one administrator even when racing.
export async function bootstrapAdministrator(DB, passwords, { name, username, password, recoveryKey }) {
  const statement = (sql, ...args) => DB.prepare(sql).bind(...args);
  if (statement("SELECT 1 FROM accounts WHERE role = 'admin'").first()) throw new SetupError("This instance already has an administrator.");
  const existing = recoveryKey ? statement("SELECT id, username FROM accounts WHERE recovery_hash = ?", await hash(recoveryKey)).first() : null;
  if (recoveryKey && !existing) throw new SetupError("No account matches that recovery key.");
  username ??= existing?.username;
  if (!username) throw new SetupError("That account has no username yet. Pass --username to choose one.");
  if (statement("SELECT 1 FROM accounts WHERE username = ? AND id IS NOT ?", username, existing?.id ?? null).first()) throw new SetupError("That username is taken.");
  const passwordHash = await passwords.hash(password);
  const now = Date.now();
  if (existing) {
    const [result] = DB.batch([
      statement(`UPDATE accounts SET role = 'admin', can_host = 1, username = ?, password_hash = ? WHERE id = ? AND ${noAdministrator}`, username, passwordHash, existing.id),
      statement("DELETE FROM sessions WHERE account_id = ? AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND role = 'admin')", existing.id, existing.id),
    ]);
    if (!result.meta.changes) throw new SetupError("This instance already has an administrator.");
    return { id: existing.id, promoted: true };
  }
  const id = randomUUID();
  const key = code(32);
  const [result] = DB.batch([statement(`INSERT INTO accounts (id, name, recovery_hash, username, password_hash, role, can_host, created_at)
    SELECT ?, ?, ?, ?, ?, 'admin', 1, ? WHERE ${noAdministrator}`, id, name, await hash(key), username, passwordHash, now)]);
  if (!result.meta.changes) throw new SetupError("This instance already has an administrator.");
  return { id, recoveryKey: key };
}

function readHidden(question) {
  return new Promise((resolve) => {
    const input = process.stdin;
    let value = "";
    process.stdout.write(question);
    input.setRawMode(true);
    input.resume();
    input.setEncoding("utf8");
    const finish = () => {
      input.off("data", onData);
      input.setRawMode(false);
      input.pause();
      process.stdout.write("\n");
    };
    const onData = (chunk) => {
      for (const character of chunk) {
        if (character === "\u0003") {
          finish();
          process.exit(130);
        } else if (character === "\r" || character === "\n") {
          finish();
          resolve(value);
          return;
        } else if (character === "\u007f" || character === "\b") {
          value = value.slice(0, -1);
        } else {
          value += character;
        }
      }
    };
    input.on("data", onData);
  });
}

async function readLines() {
  let contents = "";
  for await (const chunk of process.stdin) contents += chunk;
  return contents.split(/\r?\n/u);
}

async function main() {
  const { values } = parseArgs({ options: {
    name: { type: "string" }, username: { type: "string" }, existing: { type: "boolean" }, "secrets-stdin": { type: "boolean" },
    database: { type: "string", default: process.env.BOOK_CLUB_DATABASE ?? "./data/book-club.sqlite" },
  } });
  if (!values.existing && values.name == null) throw new SetupError("Pass --name for the administrator's display name, or --existing to promote an account you can recover.");
  if (!values.existing && values.username == null) throw new SetupError("Pass --username for the administrator's sign-in name.");
  const name = values.existing ? null : text(values.name, 36);
  const username = values.username == null ? null : usernameInput(values.username);
  let recoveryKey = null;
  let password;
  if (values["secrets-stdin"]) {
    const lines = await readLines();
    if (values.existing) recoveryKey = normalizeCode(lines.shift(), 32);
    password = lines[0] ?? "";
  } else if (process.stdin.isTTY) {
    if (values.existing) recoveryKey = normalizeCode(await readHidden("Recovery key of the account to promote: "), 32);
    password = await readHidden("Administrator password: ");
    if (password !== await readHidden("Repeat the password: ")) throw new SetupError("The passwords did not match.");
  } else {
    throw new SetupError("Pass --secrets-stdin when there is no terminal to prompt on.");
  }
  process.umask(0o077);
  mkdirSync(dirname(values.database), { recursive: true, mode: 0o700 });
  const DB = openDatabase(values.database);
  try {
    const result = await bootstrapAdministrator(DB, createPasswordService(), { name, username, password: passwordInput(password), recoveryKey });
    if (result.promoted) console.log("That account is now the administrator. Its earlier sessions were signed out.");
    else console.log(`Administrator created.\nRecovery key (shown once, store it privately): ${result.recoveryKey}`);
  } finally {
    DB.close();
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  main().catch((error) => {
    console.error(error instanceof SetupError || error instanceof HTTPError ? error.message : "Setup failed. Check the database path and permissions.");
    process.exit(1);
  });
}
