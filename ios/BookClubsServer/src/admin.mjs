import { code, hash, HTTPError, normalizeCode, response } from "./http.mjs";
import { keepsAnAdministrator, registrationPolicies, registrationPolicy } from "./accounts.mjs";
import { canOwnClubs, enabledAdmin, roles } from "./permissions.mjs";

const day = 86_400_000;
const accountFields = `id, name, username, role, can_host AS canHost, disabled_at AS disabledAt, created_at AS createdAt,
  password_hash IS NOT NULL AS hasPassword, (SELECT count(*) FROM clubs WHERE owner_id = accounts.id) AS ownedClubs`;
const ownsNoClubs = "NOT EXISTS (SELECT 1 FROM clubs WHERE owner_id = accounts.id)";
export const denied = () => new HTTPError(403, "Only an instance administrator can do that.", "admin_required");

const accountRecord = (row) => ({ ...row, canHost: Boolean(row.canHost), hasPassword: Boolean(row.hasPassword) });

// Every administrative write re-asserts, inside its transaction, that this session is still live and still belongs to an enabled administrator.
export const authority = (c) => ({ sql: `EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?) AND ${enabledAdmin}`, args: [c.tokenHash, c.now, c.user] });
const stillAdmin = (c) => { const live = authority(c); return c.first(`SELECT 1 WHERE ${live.sql}`, ...live.args); };

async function overview(c) {
  const [accounts, invitations, clubs, grants] = await c.batch([
    c.sql(`SELECT ${accountFields} FROM accounts ORDER BY name, id LIMIT 500`),
    c.sql(`SELECT signup_invitations.id, signup_invitations.created_at AS createdAt, expires_at AS expiresAt, max_uses AS maxUses, used,
      club_id AS clubID, clubs.name AS clubName FROM signup_invitations LEFT JOIN clubs ON clubs.id = club_id
      WHERE expires_at > ? AND used < max_uses ORDER BY signup_invitations.created_at DESC`, c.now),
    c.sql(`SELECT clubs.id, clubs.name, owner_id AS ownerID, accounts.name AS ownerName, accounts.disabled_at IS NOT NULL AS ownerDisabled,
      clubs.created_at AS createdAt, (SELECT count(*) FROM memberships WHERE club_id = clubs.id AND state = 'active') AS members
      FROM clubs JOIN accounts ON accounts.id = owner_id ORDER BY clubs.name, clubs.id LIMIT 500`),
    c.sql("SELECT account_id AS accountID, catalog_id AS catalogID FROM catalog_grants"),
  ]);
  const catalogs = [...(c.env.CATALOGS ?? new Map()).values()].map(({ id, name, type }) => ({ id, name, type,
    grantedTo: grants.results.filter((grant) => grant.catalogID === id).map(({ accountID }) => accountID) }));
  return response({ registration: await registrationPolicy(c), accounts: accounts.results.map(accountRecord), invitations: invitations.results,
    clubs: clubs.results.map((club) => ({ ...club, ownerDisabled: Boolean(club.ownerDisabled) })), catalogs });
}

async function setRegistration(c) {
  const { policy } = await c.body();
  if (!registrationPolicies.includes(policy)) throw new HTTPError(400, "Choose open, invite or closed registration.");
  const live = authority(c);
  const result = await c.run(`INSERT INTO instance_settings (key, value) SELECT 'registration', ? WHERE ${live.sql}
    ON CONFLICT(key) DO UPDATE SET value = excluded.value`, policy, ...live.args);
  if (!result.meta.changes) throw denied();
  return response({ registration: policy });
}

async function createInvitation(c) {
  const input = await c.body();
  const days = input.expiresInDays ?? 7;
  const uses = input.maxUses ?? 1;
  if (!Number.isInteger(days) || days < 1 || days > 30 || !Number.isInteger(uses) || uses < 1 || uses > 100) {
    throw new HTTPError(400, "Invitations last 1 to 30 days and allow 1 to 100 sign-ups.");
  }
  const clubCode = input.clubCode == null ? null : await hash(normalizeCode(input.clubCode, 10));
  const club = clubCode && await c.first("SELECT clubs.id, clubs.name FROM invites JOIN clubs ON clubs.id = club_id WHERE code_hash = ? AND expires_at > ?", clubCode, c.now);
  if (clubCode && !club) throw new HTTPError(404, "This club invitation is unavailable. Create a fresh club invite and try again.", "club_invitation_invalid");
  const invitation = code(12);
  const id = crypto.randomUUID();
  const expiresAt = c.now + days * day;
  const live = authority(c);
  // The binding is re-read from the club code inside the write, so a code rotated meanwhile cannot bind the wrong club.
  const result = await c.run(`INSERT INTO signup_invitations (id, code_hash, created_by, created_at, expires_at, max_uses, club_id)
    SELECT ?, ?, ?, ?, ?, ?, ? WHERE ${live.sql} AND (? IS NULL OR EXISTS (SELECT 1 FROM invites WHERE club_id = ? AND code_hash = ? AND expires_at > ?))`,
  id, await hash(invitation), c.user, c.now, expiresAt, uses, club?.id ?? null, ...live.args, clubCode, club?.id ?? null, clubCode, c.now);
  if (!result.meta.changes) {
    if (!await stillAdmin(c)) throw denied();
    throw new HTTPError(404, "This club invitation is unavailable. Create a fresh club invite and try again.", "club_invitation_invalid");
  }
  return response({ id, code: invitation, expiresAt, maxUses: uses, clubID: club?.id ?? null, clubName: club?.name ?? null }, 201);
}

// All requested fields apply together or not at all; one condition carries the administrator's authority and the target invariants.
async function updateAccount(c, id) {
  const input = await c.body();
  const self = id === c.user;
  const changes = [];
  const conditions = [];
  const args = [];
  if (input.canHost !== undefined) {
    if (typeof input.canHost !== "boolean") throw new HTTPError(400, "Choose whether this member may share copies.");
    changes.push("can_host = ?");
    args.push(Number(input.canHost));
  }
  if (input.role !== undefined) {
    if (!roles.includes(input.role)) throw new HTTPError(400, "Choose the member, host or administrator role.");
    if (self) throw new HTTPError(400, "Ask another administrator to change your own role.");
    changes.push("role = ?");
    args.push(input.role);
    if (input.role !== "admin") conditions.push(keepsAnAdministrator);
    if (input.role === "member") conditions.push(ownsNoClubs);
  }
  if (input.disabled !== undefined) {
    if (typeof input.disabled !== "boolean") throw new HTTPError(400, "Choose whether this account is disabled.");
    if (self) throw new HTTPError(400, "Ask another administrator to disable your own account.");
    changes.push("disabled_at = CASE WHEN ? THEN COALESCE(disabled_at, ?) ELSE NULL END");
    args.push(Number(input.disabled), c.now);
    if (input.disabled) conditions.push(keepsAnAdministrator);
  }
  if (!changes.length) throw new HTTPError(400, "Choose a change to make.");
  const live = authority(c);
  const results = await c.batch([
    c.sql(`UPDATE accounts SET ${changes.join(", ")} WHERE id = ? AND ${live.sql}${conditions.map((condition) => ` AND ${condition}`).join("")}`,
      ...args, id, ...live.args),
    ...(input.disabled ? [c.sql("DELETE FROM sessions WHERE account_id = ? AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND disabled_at IS NOT NULL)", id, id)] : []),
    c.sql(`SELECT ${accountFields} FROM accounts WHERE id = ?`, id),
  ]);
  const account = results.at(-1).results[0];
  if (!account) throw new HTTPError(404, "This account is unavailable.");
  if (!results[0].meta.changes) {
    if (!await stillAdmin(c)) throw denied();
    if (input.role === "member" && account.ownedClubs > 0) throw new HTTPError(409, "Reassign the clubs this account hosts before making it a member.", "owns_clubs");
    throw new HTTPError(409, "Keep at least one active administrator.", "last_admin");
  }
  return response(accountRecord(account));
}

async function changeGrant(c, catalog, account) {
  if (!c.env.CATALOGS?.has(catalog)) throw new HTTPError(404, "This catalog is unavailable.");
  const live = authority(c);
  if (c.method === "DELETE") {
    const result = await c.run(`DELETE FROM catalog_grants WHERE account_id = ? AND catalog_id = ? AND ${live.sql}`, account, catalog, ...live.args);
    if (!result.meta.changes && !await stillAdmin(c)) throw denied();
    return response({ ok: true });
  }
  const result = await c.run(`INSERT OR IGNORE INTO catalog_grants (account_id, catalog_id, granted_by, created_at)
    SELECT ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM accounts WHERE id = ? AND role = 'host') AND ${live.sql}`, account, catalog, c.user, c.now, account, ...live.args);
  if (!result.meta.changes) {
    if (!await stillAdmin(c)) throw denied();
    if (!await c.first("SELECT 1 FROM catalog_grants WHERE account_id = ? AND catalog_id = ?", account, catalog)) {
      throw new HTTPError(409, "Library access is granted to hosts. Make this account a host first.", "host_required");
    }
  }
  return response({ ok: true });
}

// Repairs a club whose host is gone or disabled: the new host must be an enabled host or administrator and becomes an active member.
async function reassignHost(c, club) {
  const { accountID } = await c.body();
  if (typeof accountID !== "string" || accountID.length > 36) throw new HTTPError(400, "Choose the account that should host this club.");
  const live = authority(c);
  const results = await c.batch([
    c.sql(`INSERT INTO memberships (club_id, account_id, joined_at, state) SELECT ?, ?, ?, 'active'
      WHERE EXISTS (SELECT 1 FROM clubs WHERE id = ?) AND ${canOwnClubs} AND ${live.sql}
      ON CONFLICT(club_id, account_id) DO UPDATE SET state = 'active'`, club, accountID, c.now, club, accountID, ...live.args),
    c.sql(`UPDATE clubs SET owner_id = ? WHERE id = ? AND ${canOwnClubs} AND ${live.sql}`, accountID, club, accountID, ...live.args),
  ]);
  if (!results[1].meta.changes) {
    if (!await stillAdmin(c)) throw denied();
    if (!await c.first("SELECT 1 FROM clubs WHERE id = ?", club)) throw new HTTPError(404, "This club is unavailable.");
    throw new HTTPError(409, "Choose an enabled host or administrator.", "host_required");
  }
  return response({ ok: true });
}

export async function adminRoutes(c) {
  const [root, section, id, sub, target] = c.path;
  if (root !== "admin") return null;
  if (c.account.role !== "admin") throw denied();
  if (!section && c.method === "GET") return overview(c);
  if (section === "registration" && !id && c.method === "PUT") return setRegistration(c);
  if (section === "invitations" && !id && c.method === "POST") return createInvitation(c);
  if (section === "invitations" && id && c.path.length === 3 && c.method === "DELETE") {
    const live = authority(c);
    const result = await c.run(`DELETE FROM signup_invitations WHERE id = ? AND ${live.sql}`, id, ...live.args);
    if (!result.meta.changes) throw await stillAdmin(c) ? new HTTPError(404, "This invitation is unavailable.") : denied();
    return response({ ok: true });
  }
  if (section === "accounts" && id && c.path.length === 3 && c.method === "PATCH") return updateAccount(c, id);
  if (section === "catalogs" && id && sub === "grants" && target && c.path.length === 5 && ["PUT", "DELETE"].includes(c.method)) return changeGrant(c, id, target);
  if (section === "clubs" && id && sub === "host" && c.path.length === 4 && c.method === "PUT") return reassignHost(c, id);
  return null;
}
