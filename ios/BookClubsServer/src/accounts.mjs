import { code, hash, HTTPError, normalizeCode, passFilter, password as passwordInput, response, sameSecret, text, username as usernameInput } from "./http.mjs";

const day = 86_400_000;
export const registrationPolicies = ["open", "invite", "closed"];
export const sessionLifetime = { bearer: 180 * day, browser: 30 * day };
export const defaultSourceURL = "https://github.com/opisaac9001/Enve-Book-Player-iOS/tree/main/BookClubsServer";
// Refuses changes that would leave the instance without an enabled administrator.
export const keepsAnAdministrator = "(role <> 'admin' OR (SELECT count(*) FROM accounts AS others WHERE others.role = 'admin' AND others.disabled_at IS NULL AND others.id <> accounts.id) >= 1)";
const currentPolicy = "COALESCE((SELECT value FROM instance_settings WHERE key = 'registration'), ?)";

export async function registrationPolicy(c) {
  const row = await c.first("SELECT value FROM instance_settings WHERE key = 'registration'");
  const value = row?.value ?? c.env.BOOK_CLUB_REGISTRATION;
  return registrationPolicies.includes(value) ? value : "invite";
}

const profile = ({ id, name, username }) => ({ id, name, username: username ?? null });

function credentials(c, session, account, extra = {}) {
  if (session.kind !== "browser") return response({ account, token: session.token, ...extra }, 201);
  const result = response({ account, ...extra }, 201);
  result.headers.append("Set-Cookie", c.env.BROWSER.set(session.token, session.expiresAt, c.now));
  return result;
}

function requirePasswords(c) {
  if (!c.env.PASSWORDS) throw new HTTPError(400, "This instance does not offer password sign-in.", "passwords_unavailable");
}

async function throttleClient(c, group) {
  await c.rateLimit(group, await hash(c.request.headers.get("CF-Connecting-IP") ?? "local"), 40, 3_600_000);
}

const usernameTaken = async (c, username) => Boolean(await c.first("SELECT 1 FROM accounts WHERE username = ?", username));
const invitationOpen = "code_hash = ? AND expires_at > ? AND used < max_uses";
const clubInviteOpen = "code_hash = ? AND expires_at > ?";
const enabled = "disabled_at IS NULL";

// Proof verified before an await is rechecked inside the write, so a racing password change, disablement or revocation wins.
function openSession(c, session, condition, ...args) {
  return c.sql(`INSERT INTO sessions (token_hash, account_id, expires_at, kind, created_at, recovered)
    SELECT ?, ?, ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM accounts WHERE id = ? AND ${enabled} AND ${condition})`,
  session.tokenHash, session.accountID, session.expiresAt, session.kind, c.now, Number(session.recovered), session.accountID, ...args);
}

async function createAccount(c, browser) {
  await throttleClient(c, "accounts");
  if (browser) c.env.BROWSER.requireOrigin(c.request);
  const input = await c.body();
  const name = text(input.name, 36);
  passFilter(c.env, name);
  const username = input.username == null ? null : usernameInput(input.username);
  const password = input.password == null ? null : passwordInput(input.password);
  if ((username == null) !== (password == null) || (browser && !username)) throw new HTTPError(400, "Enter a username and a password.");
  if (username) requirePasswords(c);
  const policy = await registrationPolicy(c);
  if (policy === "closed") throw new HTTPError(403, "This instance is not accepting new members.", "registration_closed");
  if (policy === "invite" && input.invitation == null) throw new HTTPError(403, "Joining this instance needs an invitation.", "invitation_required");
  const invitation = policy === "invite" ? await hash(normalizeCode(input.invitation, 12)) : null;
  const clubCode = input.clubCode == null ? null : await hash(normalizeCode(input.clubCode, 10));
  const unavailable = new HTTPError(404, "This invitation is unavailable.", "invitation_invalid");
  const clubUnavailable = new HTTPError(404, "This club invitation is unavailable. Ask the host for a new link.", "club_invitation_invalid");
  const signup = invitation && await c.first(`SELECT club_id AS clubID FROM signup_invitations WHERE ${invitationOpen}`, invitation, c.now);
  if (invitation && !signup) throw unavailable;
  const club = clubCode && await c.first(`SELECT club_id AS id FROM invites WHERE ${clubInviteOpen}`, clubCode, c.now);
  if ((clubCode && !club) || (signup?.clubID && signup.clubID !== club?.id)) throw clubUnavailable;
  if (username && await usernameTaken(c, username)) throw new HTTPError(409, "That username is taken.", "username_taken");
  const passwordHash = password ? await c.env.PASSWORDS.hash(password) : null;
  const id = crypto.randomUUID();
  const recoveryKey = code(32);
  const session = await c.newSession(id, browser ? "browser" : "bearer");
  // A club-bound invitation only admits someone joining that club, and an expired club code fails the whole sign-up.
  const invitationGuard = ` AND EXISTS (SELECT 1 FROM signup_invitations WHERE ${invitationOpen}
    AND (club_id IS NULL OR club_id IS (SELECT club_id FROM invites WHERE ${clubInviteOpen})))`;
  const guard = ` WHERE ${currentPolicy} = ?` + (invitation ? invitationGuard : "") + (clubCode ? ` AND EXISTS (SELECT 1 FROM invites WHERE ${clubInviteOpen})` : "");
  let results;
  try {
    results = await c.batch([
      c.sql(`INSERT INTO accounts (id, name, recovery_hash, username, password_hash, role, created_at) SELECT ?, ?, ?, ?, ?, 'member', ?${guard}`,
        id, name, await hash(recoveryKey), username, passwordHash, c.now, c.env.BOOK_CLUB_REGISTRATION ?? "invite", policy,
        ...(invitation ? [invitation, c.now, clubCode, c.now] : []), ...(clubCode ? [clubCode, c.now] : [])),
      ...(invitation ? [c.sql("UPDATE signup_invitations SET used = used + 1 WHERE code_hash = ? AND EXISTS (SELECT 1 FROM accounts WHERE id = ?)", invitation, id)] : []),
      ...(clubCode ? [c.sql(`INSERT INTO memberships (club_id, account_id, joined_at, state) SELECT club_id, ?, ?, 'active' FROM invites
        WHERE ${clubInviteOpen} AND EXISTS (SELECT 1 FROM accounts WHERE id = ?)`, id, c.now, clubCode, c.now, id)] : []),
      session.statement,
    ]);
  } catch (error) {
    if (/accounts\.username/u.test(error.message)) throw new HTTPError(409, "That username is taken.", "username_taken");
    throw error;
  }
  if (!results[0].meta.changes) {
    if (await registrationPolicy(c) !== policy) throw new HTTPError(409, "Registration changed while you signed up. Try again.", "registration_changed");
    if (clubCode && !await c.first(`SELECT 1 FROM invites WHERE ${clubInviteOpen}`, clubCode, c.now)) throw clubUnavailable;
    throw unavailable;
  }
  return credentials(c, session, profile({ id, name, username }), { recoveryKey, ...(club ? { joinedClubID: club.id } : {}) });
}

async function signIn(c, browser) {
  await throttleClient(c, "sessions");
  if (browser) c.env.BROWSER.requireOrigin(c.request);
  const input = await c.body();
  const kind = browser ? "browser" : "bearer";
  let account;
  let recoveryKey;
  let recoveryHash;
  const unknownKey = new HTTPError(401, "That recovery key wasn’t found.");
  if (input.recoveryKey != null) {
    recoveryKey = normalizeCode(input.recoveryKey, 32);
    recoveryHash = await hash(recoveryKey);
    account = await c.first("SELECT id, name, username, disabled_at AS disabledAt, password_hash IS NOT NULL AS hasPassword FROM accounts WHERE recovery_hash = ?", recoveryHash);
    if (!account) throw unknownKey;
  } else {
    requirePasswords(c);
    const invalid = new HTTPError(401, "Check your username and password.", "invalid_login");
    let username;
    try {
      username = usernameInput(input.username);
    } catch {
      throw invalid;
    }
    if (typeof input.password !== "string" || input.password.length > 1024) throw invalid;
    await c.rateLimit("login", await hash(username), 10, 900_000);
    const row = await c.first("SELECT id, name, username, password_hash AS passwordHash, disabled_at AS disabledAt FROM accounts WHERE username = ?", username);
    const verified = await c.env.PASSWORDS.verify(input.password.normalize("NFKC"), row?.passwordHash ?? null);
    if (!row || !verified) throw invalid;
    account = row;
  }
  if (account.disabledAt != null) throw new HTTPError(403, "This account has been disabled.", "account_disabled");
  const session = await c.newSession(account.id, kind, Boolean(recoveryKey));
  let results;
  // Recovery on a password account or in a browser spends the key: other sessions end and a fresh key is issued. Recovery-only bearer accounts keep the original behavior.
  if (recoveryKey && (account.hasPassword || browser)) {
    recoveryKey = code(32);
    const replacement = await hash(recoveryKey);
    results = await c.batch([
      c.sql(`UPDATE accounts SET recovery_hash = ? WHERE id = ? AND recovery_hash = ? AND ${enabled}`, replacement, account.id, recoveryHash),
      c.sql("DELETE FROM sessions WHERE account_id = ? AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND recovery_hash = ?)", account.id, account.id, replacement),
      openSession(c, session, "recovery_hash = ?", replacement),
    ]);
  } else if (recoveryKey) {
    results = await c.batch([openSession(c, session, "recovery_hash = ?", recoveryHash)]);
  } else {
    results = await c.batch([openSession(c, session, "password_hash = ?", account.passwordHash)]);
  }
  if (!results[0].meta.changes) {
    const current = await c.first(`SELECT 1 FROM accounts WHERE id = ? AND ${enabled}`, account.id);
    if (!current) throw new HTTPError(403, "This account has been disabled.", "account_disabled");
    throw recoveryKey ? unknownKey : new HTTPError(401, "Check your username and password.", "invalid_login");
  }
  return credentials(c, session, profile(account), recoveryKey ? { recoveryKey } : {});
}

// Returns the SQL condition re-asserting the accepted proof (password, recovery key or fresh recovery session) and this live session.
async function proveIdentity(c, input) {
  const live = { sql: `EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?) AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND ${enabled})`, args: [c.tokenHash, c.now, c.user] };
  const accepted = (condition, ...args) => ({ sql: `${live.sql} AND ${condition}`, args: [...live.args, ...args] });
  if (c.recovered) return accepted("EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND recovered = 1)", c.tokenHash);
  if (!c.hasPassword && input === undefined) return accepted("EXISTS (SELECT 1 FROM accounts WHERE id = ? AND password_hash IS NULL)", c.user);
  await c.rateLimit("reauth", c.user, 10, 900_000);
  const row = await c.first("SELECT password_hash AS passwordHash, recovery_hash AS recoveryHash FROM accounts WHERE id = ?", c.user);
  if (typeof input.recoveryKey === "string") {
    let supplied = "";
    try {
      supplied = await hash(normalizeCode(input.recoveryKey, 32));
    } catch {}
    if (sameSecret(supplied, row.recoveryHash)) return accepted("EXISTS (SELECT 1 FROM accounts WHERE id = ? AND recovery_hash = ?)", c.user, supplied);
  } else if (typeof input.currentPassword === "string" && input.currentPassword.length <= 1024 && row.passwordHash) {
    if (await c.env.PASSWORDS.verify(input.currentPassword.normalize("NFKC"), row.passwordHash)) {
      return accepted("EXISTS (SELECT 1 FROM accounts WHERE id = ? AND password_hash = ?)", c.user, row.passwordHash);
    }
  }
  throw new HTTPError(403, "Confirm your current password or recovery key to continue.", "reauthentication_failed");
}

const stale = () => new HTTPError(409, "Your sign-in changed while this request was running. Sign in again.", "credentials_changed");
const proofFor = (c, input) => proveIdentity(c, c.hasPassword ? input : undefined);

async function setPassword(c) {
  requirePasswords(c);
  const input = await c.body();
  const password = passwordInput(input.password);
  const username = input.username == null ? null : usernameInput(input.username);
  const proof = await proveIdentity(c, input);
  if (!username && !c.account.username) throw new HTTPError(400, "Choose a username for password sign-in.", "invalid_username");
  if (username && username !== c.account.username && await usernameTaken(c, username)) throw new HTTPError(409, "That username is taken.", "username_taken");
  const passwordHash = await c.env.PASSWORDS.hash(password);
  const applied = "EXISTS (SELECT 1 FROM accounts WHERE id = ? AND password_hash = ?)";
  let results;
  try {
    results = await c.batch([
      c.sql(`UPDATE accounts SET username = COALESCE(?, username), password_hash = ? WHERE id = ? AND ${proof.sql}`, username, passwordHash, c.user, ...proof.args),
      c.sql(`DELETE FROM sessions WHERE account_id = ? AND token_hash <> ? AND ${applied}`, c.user, c.tokenHash, c.user, passwordHash),
      c.sql(`UPDATE sessions SET recovered = 0 WHERE token_hash = ? AND ${applied}`, c.tokenHash, c.user, passwordHash),
    ]);
  } catch (error) {
    if (/accounts\.username/u.test(error.message)) throw new HTTPError(409, "That username is taken.", "username_taken");
    throw error;
  }
  if (!results[0].meta.changes) throw stale();
  return response({ ok: true });
}

function me(c) {
  return response({ ...profile(c.account), role: c.account.role, canHost: c.account.canHost, hasPassword: c.hasPassword, recovered: c.recovered,
    ...(c.browser ? { csrfToken: c.csrfToken } : {}) });
}

async function deleteAccount(c) {
  const proof = await proofFor(c, c.hasPassword ? await c.body() : undefined);
  const allowed = `EXISTS (SELECT 1 FROM accounts WHERE id = ? AND ${keepsAnAdministrator}) AND ${proof.sql}`;
  const allowedArgs = [c.user, ...proof.args];
  // Clubs pass to the earliest active member who may host, else to an enabled administrator, and are deleted only when nobody can take them.
  const successor = `COALESCE((SELECT memberships.account_id FROM memberships JOIN accounts ON accounts.id = memberships.account_id
      WHERE club_id = clubs.id AND state = 'active' AND memberships.account_id <> ? AND accounts.disabled_at IS NULL AND accounts.role IN ('host', 'admin')
      ORDER BY joined_at, memberships.account_id LIMIT 1),
    (SELECT id FROM accounts WHERE role = 'admin' AND disabled_at IS NULL AND id <> ? ORDER BY created_at, id LIMIT 1))`;
  const results = await c.batch([
    c.sql(`UPDATE clubs SET owner_id = ${successor} WHERE owner_id = ? AND ${successor} IS NOT NULL AND ${allowed}`,
      c.user, c.user, c.user, c.user, c.user, ...allowedArgs),
    c.sql(`DELETE FROM clubs WHERE owner_id = ? AND ${allowed}`, c.user, ...allowedArgs),
    c.sql(`DELETE FROM activity WHERE account_id = ? AND ${allowed}`, c.user, ...allowedArgs),
    c.sql(`DELETE FROM nominations WHERE account_id = ? AND id NOT IN (SELECT nomination_id FROM poll_options) AND ${allowed}`, c.user, ...allowedArgs),
    c.sql(`DELETE FROM accounts WHERE id = ? AND ${keepsAnAdministrator} AND ${proof.sql}`, c.user, ...proof.args),
  ]);
  if (!results[4].meta.changes) {
    if (await c.first(`SELECT 1 FROM accounts WHERE id = ? AND ${keepsAnAdministrator}`, c.user)) throw stale();
    throw new HTTPError(409, "Make another member an administrator before deleting this profile.", "last_admin");
  }
  const result = response({ ok: true });
  if (c.browser) result.headers.append("Set-Cookie", c.env.BROWSER.clear());
  return result;
}

async function rotateRecovery(c) {
  const proof = await proofFor(c, c.hasPassword ? await c.body() : undefined);
  const key = code(32);
  const replacement = await hash(key);
  const applied = "EXISTS (SELECT 1 FROM accounts WHERE id = ? AND recovery_hash = ?)";
  const results = await c.batch([
    c.sql(`UPDATE accounts SET recovery_hash = ? WHERE id = ? AND ${proof.sql}`, replacement, c.user, ...proof.args),
    c.sql(`DELETE FROM sessions WHERE account_id = ? AND token_hash <> ? AND ${applied}`, c.user, c.tokenHash, c.user, replacement),
    c.sql(`UPDATE sessions SET recovered = 0 WHERE token_hash = ? AND ${applied}`, c.tokenHash, c.user, replacement),
  ]);
  if (!results[0].meta.changes) throw stale();
  return response({ recoveryKey: key });
}

export async function accountRoutes(c) {
  const [root, section] = c.path;
  const browser = root === "browser" && Boolean(c.env.BROWSER);
  if (c.method === "POST" && c.path.length === 1 && ["accounts", "sessions"].includes(root)) {
    return root === "accounts" ? createAccount(c, false) : signIn(c, false);
  }
  if (c.method === "POST" && browser && c.path.length === 2 && ["accounts", "sessions"].includes(section)) {
    return section === "accounts" ? createAccount(c, true) : signIn(c, true);
  }
  await c.authenticate();
  if (root !== "me") return null;
  const route = c.path.slice(1).join("/");
  if (route === "" && c.method === "GET") return me(c);
  if (route === "" && c.method === "DELETE") return deleteAccount(c);
  if (route === "session" && c.method === "DELETE") {
    await c.run("DELETE FROM sessions WHERE token_hash = ?", c.tokenHash);
    const result = response({ ok: true });
    if (c.browser) result.headers.append("Set-Cookie", c.env.BROWSER.clear());
    return result;
  }
  if (route === "sessions" && c.method === "DELETE") {
    await c.run("DELETE FROM sessions WHERE account_id = ? AND token_hash <> ?", c.user, c.tokenHash);
    return response({ ok: true });
  }
  if (route === "recovery" && c.method === "POST") return rotateRecovery(c);
  if (route === "password" && c.method === "PUT") return setPassword(c);
  return null;
}
