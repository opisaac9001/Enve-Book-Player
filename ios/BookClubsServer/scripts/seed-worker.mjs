import { spawnSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { parseArgs } from "node:util";
import { code, hash } from "../src/http.mjs";

// Local D1 only; the administrator's recovery key stays in an ignored private file.
const { values } = parseArgs({ options: { "persist-to": { type: "string" }, config: { type: "string" } } });
const flags = ["--local", ...(values["persist-to"] ? ["--persist-to", values["persist-to"]] : []), ...(values.config ? ["--config", values.config] : [])];
const wrangler = (...args) => {
  const result = spawnSync("npx", ["wrangler", ...args], { stdio: ["ignore", "pipe", "inherit"], encoding: "utf8" });
  if (result.status !== 0) {
    console.error("wrangler " + args.slice(0, 3).join(" ") + " failed.");
    process.exit(result.status ?? 1);
  }
  return result.stdout;
};
wrangler("d1", "migrations", "apply", "DB", ...flags);
const existing = wrangler("d1", "execute", "DB", ...flags, "--json", "--command", "SELECT count(*) AS n FROM accounts WHERE role = 'admin'");
if (JSON.parse(existing)[0].results[0].n > 0) {
  console.error("This local database already has an administrator. Remove the persisted state to reseed.");
  process.exit(1);
}
const recoveryKey = code(32);
const id = crypto.randomUUID();
wrangler("d1", "execute", "DB", ...flags, "--command", [
  "INSERT OR REPLACE INTO instance_settings (key, value) VALUES ('registration', 'open');",
  `INSERT INTO accounts (id, name, recovery_hash, role, can_host, created_at) VALUES ('${id}', 'Local Administrator', '${await hash(recoveryKey)}', 'admin', 1, ${Date.now()});`,
].join(" "));
const target = join(values["persist-to"] ?? ".wrangler", "seed", "admin.json");
mkdirSync(dirname(target), { recursive: true, mode: 0o700 });
writeFileSync(target, JSON.stringify({ id, recoveryKey }) + "\n", { mode: 0o600 });
console.log(`Seeded a local administrator. Recovery key saved to ${target}; the conformance suite reads it from ENVE_CLUBS_ADMIN_SEED or that path.`);
