import { HTTPError, response } from "./http.mjs";
import { registrationPolicy } from "./accounts.mjs";
import { authority, denied } from "./admin.mjs";

const lowSpace = 1_073_741_824;
const criticalSpace = 268_435_456;

// The Worker runtime has no host status; D1 keeps its own migration ledger.
async function workerStatus(c) {
  let applied = [];
  try {
    applied = (await c.all("SELECT name FROM d1_migrations ORDER BY id")).map(({ name }) => name);
  } catch {}
  return { runtime: "worker", publicOrigin: null, network: null, schema: { applied, available: null, pending: [], current: null }, newerThanBuild: [],
    storage: { databaseBytes: null, freeBytes: null, mediaEnabled: Boolean(c.env.CLUB_MEDIA) } };
}

function checks(host, counts, policy) {
  const list = [];
  const add = (id, status, message) => list.push({ id, status, message });
  if (host.newerThanBuild.length) add("schema", "error", "This database is newer than the running build. Upgrade the service before using it.");
  else if (host.schema.pending.length) add("schema", "error", "Database migrations are pending. Restart the service to apply them.");
  else add("schema", "ok", host.schema.current == null ? "Migrations are managed by the hosting platform." : "The database schema is up to date.");
  add("administrators", counts.administrators > 1 ? "ok" : "warning", counts.administrators > 1 ? "More than one administrator can manage the instance."
    : "Only one administrator can manage the instance. Keep its recovery key safe or make a second administrator.");
  if (counts.administratorsWithoutPassword) add("administrator_passwords", "warning", "An administrator has no password and can only sign in with a recovery key.");
  add("registration", policy === "open" ? "warning" : "ok", policy === "open" ? "Anyone who can reach this address can create a profile."
    : policy === "invite" ? "New profiles need an invitation." : "Registration is closed.");
  if (host.publicOrigin) {
    if (!host.publicOrigin.configured) add("public_origin", "warning", "Browser sign-in works only on this computer until a public origin is configured.");
    else if (!host.publicOrigin.https) add("public_origin", "warning", "The public origin uses plain HTTP. Use HTTPS unless every member is on a trusted network.");
    else add("public_origin", "ok", "Browser sessions use secure cookies over HTTPS.");
    if (host.publicOrigin.configured && !host.network.trustedProxies) {
      add("trusted_proxies", "warning", "No trusted proxy is configured, so sign-in throttling may see every visitor as the proxy.");
    }
  }
  if (host.storage.freeBytes != null) {
    const status = host.storage.freeBytes < criticalSpace ? "error" : host.storage.freeBytes < lowSpace ? "warning" : "ok";
    add("storage", status, status === "ok" ? "There is enough free storage." : "Free storage is low. Clear space before importing copies or backing up.");
  }
  if (counts.orphanedClubs) add("club_hosts", "warning", "Some clubs have a disabled or missing host. Reassign them from Admin.");
  return list;
}

async function diagnostics(c) {
  const [accounts, clubs, invitations, grants, media, setting, completed, everInvited] = await c.batch([
    c.sql(`SELECT count(*) AS accounts, sum(role = 'admin' AND disabled_at IS NULL) AS administrators, sum(role = 'host' AND disabled_at IS NULL) AS hosts,
      sum(role = 'member' AND disabled_at IS NULL) AS members, sum(disabled_at IS NOT NULL) AS disabled, sum(password_hash IS NULL) AS withoutPassword,
      sum(role = 'admin' AND disabled_at IS NULL AND password_hash IS NULL) AS administratorsWithoutPassword FROM accounts`),
    c.sql(`SELECT count(*) AS clubs, sum(NOT EXISTS (SELECT 1 FROM accounts WHERE id = clubs.owner_id AND disabled_at IS NULL AND role IN ('host', 'admin'))) AS orphanedClubs
      FROM clubs`),
    c.sql("SELECT count(*) AS count FROM signup_invitations WHERE expires_at > ? AND used < max_uses", c.now),
    c.sql("SELECT catalog_id AS catalogID, count(*) AS count FROM catalog_grants GROUP BY catalog_id"),
    c.sql("SELECT manifest FROM hosted_copies"),
    c.sql("SELECT 1 FROM instance_settings WHERE key = 'registration'"),
    c.sql("SELECT value FROM instance_settings WHERE key = 'setup_completed_at'"),
    c.sql("SELECT EXISTS (SELECT 1 FROM signup_invitations) AS invited"),
  ]);
  const host = c.env.HOST_STATUS ? await c.env.HOST_STATUS.status(c.env.DB) : await workerStatus(c);
  const policy = await registrationPolicy(c);
  const numbers = (row) => Object.fromEntries(Object.entries(row).map(([key, value]) => [key, value ?? 0]));
  const people = numbers(accounts.results[0]);
  const granted = new Map(grants.results.map(({ catalogID, count }) => [catalogID, count]));
  const catalogs = [...(c.env.CATALOGS ?? new Map()).values()].map(({ id, name, type, acquire }) => ({ id, name, type, sharesFiles: typeof acquire === "function", grantedHosts: granted.get(id) ?? 0 }));
  const copies = media.results.map(({ manifest }) => JSON.parse(manifest));
  const { administratorsWithoutPassword, ...accountCounts } = people;
  const clubCounts = numbers(clubs.results[0]);
  const counts = { ...accountCounts, clubs: clubCounts.clubs, activeInvitations: invitations.results[0].count, catalogs: catalogs.length,
    grants: grants.results.reduce((total, { count }) => total + count, 0) };
  return response({
    serverTime: c.now, protocol: "1.0-draft", runtime: host.runtime,
    registration: { policy, chosenByAdministrator: setting.results.length > 0 },
    publicOrigin: host.publicOrigin, network: host.network, schema: host.schema,
    storage: { databaseBytes: host.storage.databaseBytes, freeBytes: host.storage.freeBytes,
      media: { enabled: host.storage.mediaEnabled, copies: copies.length, bytes: copies.reduce((total, copy) => total + copy.files.reduce((sum, file) => sum + file.bytes, 0), 0) } },
    counts, catalogs,
    moderation: { tokenConfigured: Boolean(c.env.CLUB_MODERATOR_TOKEN), blockedWordsConfigured: Boolean(c.env.CLUB_BLOCKED_WORDS?.trim()) },
    setup: { completedAt: completed.results[0] ? Number(completed.results[0].value) : null, steps: [
      { id: "administrator", done: counts.administrators > 0 },
      { id: "registration", done: setting.results.length > 0 },
      { id: "invitation", done: policy !== "invite" || Boolean(everInvited.results[0].invited) || counts.accounts > counts.administrators },
      { id: "host", done: counts.hosts > 0 },
      { id: "library", done: catalogs.length > 0 && counts.grants > 0 },
      { id: "club", done: counts.clubs > 0 },
    ] },
    checks: checks(host, { ...counts, administratorsWithoutPassword, orphanedClubs: clubCounts.orphanedClubs }, policy),
  });
}

async function setup(c) {
  const { completed } = await c.body();
  if (typeof completed !== "boolean") throw new HTTPError(400, "Choose whether setup is complete.");
  const live = authority(c);
  const result = completed
    ? await c.run(`INSERT INTO instance_settings (key, value) SELECT 'setup_completed_at', ? WHERE ${live.sql}
      ON CONFLICT(key) DO UPDATE SET value = excluded.value`, String(c.now), ...live.args)
    : await c.run(`DELETE FROM instance_settings WHERE key = 'setup_completed_at' AND ${live.sql}`, ...live.args);
  if (!result.meta.changes && !await c.first(`SELECT 1 WHERE ${live.sql}`, ...live.args)) throw denied();
  return response({ completedAt: completed ? c.now : null });
}

export async function diagnosticsRoutes(c) {
  const [root, section] = c.path;
  if (root !== "admin" || c.path.length !== 2 || !["diagnostics", "setup"].includes(section)) return null;
  if (c.account.role !== "admin") throw denied();
  if (section === "diagnostics" && c.method === "GET") return diagnostics(c);
  if (section === "setup" && c.method === "PUT") return setup(c);
  return null;
}
