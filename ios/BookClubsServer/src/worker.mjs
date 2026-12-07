import { code, hash, HTTPError, json, response, sameSecret } from "./http.mjs";
import { accountRoutes, defaultSourceURL, registrationPolicy, sessionLifetime } from "./accounts.mjs";
import { adminRoutes } from "./admin.mjs";
import { clubRoutes } from "./clubs.mjs";
import { discussionRoutes } from "./discussion.mjs";
import { pollRoutes } from "./polls.mjs";
import { noteRoutes } from "./notes.mjs";
import { catalogRoutes } from "./catalog.mjs";
import { hostedCopyRoutes } from "./hosted-copies.mjs";
import { readerFeature, readerRoutes } from "./reader.mjs";
import { feedRoutes } from "./feed.mjs";
import { reportRoutes } from "./reports.mjs";
import { socialRoutes } from "./social.mjs";
import { notificationRoutes } from "./notifications.mjs";
import { communityRoutes } from "./community.mjs";
import { togetherRoutes } from "./together.mjs";
import { meetingRoutes } from "./meetings.mjs";
import { planRoutes } from "./plans.mjs";
import { journalRoutes } from "./journal.mjs";
import { diagnosticsRoutes } from "./diagnostics.mjs";
import { scheduledReminders } from "./reminders.mjs";
import { activeMember, clubAccess } from "./permissions.mjs";

// A session opened with a recovery key may change credentials without further proof only briefly.
const recoveryProofWindow = 300_000;

class ClubRequest {
  constructor(request, env, url, path) {
    this.request = request;
    this.env = env;
    this.url = url;
    this.path = path;
    this.method = request.method;
    this.now = Date.now();
  }

  sql(query, ...args) { return this.env.DB.prepare(query).bind(...args); }
  first(query, ...args) { return this.sql(query, ...args).first(); }
  run(query, ...args) { return this.sql(query, ...args).run(); }
  batch(statements) { return this.env.DB.batch(statements); }
  async all(query, ...args) { return (await this.sql(query, ...args).all()).results; }
  body() { return json(this.request); }

  async rateLimit(group, subject, allowed, interval) {
    const window = Math.floor(this.now / interval);
    const row = await this.first(`INSERT INTO request_limits VALUES (?, 1, ?)
      ON CONFLICT(key) DO UPDATE SET count = count + 1 RETURNING count`,
    `${group}:${subject}:${window}`, (window + 1) * interval);
    if (row.count > allowed) throw new HTTPError(429, "Too many requests. Try again later.");
  }

  // A token is only honored in the presentation it was issued for: Authorization header or session cookie.
  async authenticate() {
    const authorization = this.request.headers.get("Authorization");
    let token;
    let kind = "bearer";
    if (authorization != null) {
      const match = /^Bearer ([A-HJ-NP-Z2-9]{52})$/u.exec(authorization);
      if (!match) throw new HTTPError(401, "Sign in to Clubs.");
      token = match[1];
    } else {
      token = this.env.BROWSER?.read(this.request);
      if (!token) throw new HTTPError(401, "Sign in to Clubs.");
      kind = "browser";
    }
    this.tokenHash = await hash(token);
    const account = await this.first(`SELECT accounts.id, accounts.name, accounts.username, accounts.role, accounts.can_host AS canHost,
      accounts.disabled_at AS disabledAt, accounts.password_hash IS NOT NULL AS hasPassword, sessions.recovered, sessions.created_at AS startedAt FROM sessions
      JOIN accounts ON accounts.id = sessions.account_id WHERE token_hash = ? AND kind = ? AND expires_at > ?`, this.tokenHash, kind, this.now);
    if (!account) {
      throw new HTTPError(401, kind === "browser" ? "Your session ended. Sign in again." : "Your Clubs session ended. Use your recovery key to sign back in.");
    }
    if (account.disabledAt != null) throw new HTTPError(401, "This account has been disabled.", "account_disabled");
    if (kind === "browser") {
      this.browser = true;
      this.csrfToken = await this.env.BROWSER.csrfToken(token);
      if (!["GET", "HEAD"].includes(this.method)) {
        this.env.BROWSER.requireOrigin(this.request);
        if (!sameSecret(this.request.headers.get("X-CSRF-Token") ?? "", this.csrfToken)) {
          throw new HTTPError(403, "Refresh the page and try again.", "csrf_required");
        }
      }
    }
    this.account = { id: account.id, name: account.name, username: account.username, role: account.role, canHost: Boolean(account.canHost) };
    this.hasPassword = Boolean(account.hasPassword);
    this.recovered = Boolean(account.recovered) && this.now - account.startedAt < recoveryProofWindow;
    this.user = account.id;
  }

  // mode: false reads as a member or administrator, "member" needs active membership, true needs the club's host or an administrator.
  async requireMembership(club, mode = false) {
    const record = await this.first(`SELECT owner_id AS ownerID, name, ${activeMember} AS member FROM clubs WHERE id = ? AND ${clubAccess}`,
      club, this.user, club, club, this.user, this.user);
    if (!record) throw new HTTPError(404, "This club is unavailable.");
    const admin = this.account.role === "admin";
    const manager = admin || (record.ownerID === this.user && this.account.role === "host");
    if (mode === true && !manager) throw new HTTPError(403, "Only the host can do that.", "host_required");
    if (mode === "member" && !record.member) throw new HTTPError(403, "Join this club to take part.", "membership_required");
    return { ownerID: record.ownerID, name: record.name, manager, member: Boolean(record.member) };
  }

  async requireRead(club, read, active = false) {
    const row = await this.first("SELECT closed_at AS closedAt FROM reads WHERE id = ? AND club_id = ?", read, club);
    if (!row) throw new HTTPError(404, "This club read is unavailable.");
    if (active && row.closedAt !== null) throw new HTTPError(409, "This read has been archived.");
    return row;
  }

  activity(club, kind, label) {
    return this.sql("INSERT INTO activity (id, club_id, account_id, kind, label, created_at) VALUES (?, ?, ?, ?, ?, ?)",
      crypto.randomUUID(), club, this.user, kind, label, this.now);
  }

  async newSession(accountID, kind = "bearer", recovered = false) {
    const token = code(52);
    const tokenHash = await hash(token);
    const expiresAt = this.now + sessionLifetime[kind];
    return { token, tokenHash, accountID, kind, recovered, expiresAt, statement: this.sql(`INSERT INTO sessions (token_hash, account_id, expires_at, kind, created_at, recovered)
      SELECT ?, ?, ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM accounts WHERE id = ?)`, tokenHash, accountID, expiresAt, kind, this.now, Number(recovered), accountID) };
  }
}

async function discovery(c, env) {
  return response({ name: "book club: by Enve", protocol: "book-club", version: "1.0-draft", api: "/v1",
    registration: await registrationPolicy(c), source: env.BOOK_CLUB_SOURCE_URL ?? defaultSourceURL,
    features: ["clubs", "club-feed", "reading-plans", "progress", "discussions", "discussion-prompts", "post-spoilers", "votes", "notes",
      "registration-policy", "signup-invitations", "instance-admin", "roles", "post-editing", "club-reports",
      "social-profiles", "follows", "books", "shelves", "social-feed", "notifications",
      "club-home", "reading-moments", "club-scrapbook", "reading-sessions", "edition-mapping",
      "welcome-invitations", "meeting-polls", "plan-templates", "reminders", "journal", "reading-goals", "year-review", "instance-diagnostics",
      "reading-map", "quiet-rooms", "read-queue", "nomination-reasons",
      ...(env.PASSWORDS ? ["password-accounts"] : []), ...(env.BROWSER ? ["browser-sessions"] : []),
      ...(env.CATALOGS?.size ? ["catalogs"] : []), ...(env.CLUB_MEDIA ? ["hosted-copies", readerFeature, "passage-moments"] : [])] });
}

async function moderation(c) {
  const secret = c.env.CLUB_MODERATOR_TOKEN;
  const supplied = c.request.headers.get("Authorization") ?? "";
  if (!secret || await hash(supplied) !== await hash(`Bearer ${secret}`)) throw new HTTPError(404, "Not found.");
  if (c.method === "GET" && c.path.length === 1) {
    return response(await c.all(`SELECT reports.id, reports.club_id AS clubID, posts.body, posts.passage, reports.reason,
      reports.created_at AS createdAt FROM reports LEFT JOIN posts ON posts.id = reports.post_id
      WHERE resolved_at IS NULL ORDER BY reports.created_at LIMIT 100`));
  }
  if (c.method === "POST" && c.path.length === 2) {
    const input = await c.body();
    if (typeof input.removePost !== "boolean") throw new HTTPError(400, "Choose a resolution.");
    await c.batch([
      c.sql("DELETE FROM posts WHERE ? AND id = (SELECT post_id FROM reports WHERE id = ? AND resolved_at IS NULL)", Number(input.removePost), c.path[1]),
      c.sql("UPDATE reports SET resolved_at = ? WHERE id = ? AND resolved_at IS NULL", c.now, c.path[1]),
    ]);
    return response({ ok: true });
  }
  throw new HTTPError(404, "Not found.");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts.shift() !== "v1" || parts.length > 8) return response({ error: "Not found." }, 404);
    const c = new ClubRequest(request, env, url, parts);
    try {
      if (c.method === "GET" && parts.join("/") === "health") return response({ ok: true });
      if (c.method === "GET" && parts.join("/") === "discovery") return await discovery(c, env);
      if (parts[0] === "moderation") return await moderation(c);
      const accountResponse = await accountRoutes(c);
      if (accountResponse) return accountResponse;
      if (!["GET", "HEAD"].includes(c.method)) await c.rateLimit("write", c.user, 240, 60_000);
      return await diagnosticsRoutes(c) ?? await adminRoutes(c) ?? await journalRoutes(c) ?? await planRoutes(c) ?? await meetingRoutes(c) ?? await feedRoutes(c) ?? await reportRoutes(c) ?? await hostedCopyRoutes(c) ?? await readerRoutes(c) ?? await catalogRoutes(c) ?? await noteRoutes(c) ??
        await socialRoutes(c) ?? await notificationRoutes(c) ?? await togetherRoutes(c) ?? await communityRoutes(c) ?? await clubRoutes(c) ?? await discussionRoutes(c) ??
        await pollRoutes(c) ?? response({ error: "Not found." }, 404);
    } catch (error) {
      if (error instanceof HTTPError) return response({ error: error.message, ...(error.code ? { code: error.code } : {}) }, error.status);
      console.error("Club request failed", c.method, parts[0] ?? "unknown", error.name);
      return response({ error: "Clubs is temporarily unavailable. Try again." }, 500);
    }
  },

  async scheduled(event, env) {
    await env.DB.batch([
      env.DB.prepare("DELETE FROM request_limits WHERE expires_at <= ?").bind(event.scheduledTime),
      env.DB.prepare("DELETE FROM sessions WHERE expires_at <= ?").bind(event.scheduledTime),
      env.DB.prepare("DELETE FROM invites WHERE expires_at <= ?").bind(event.scheduledTime),
      env.DB.prepare("DELETE FROM signup_invitations WHERE expires_at <= ?").bind(event.scheduledTime),
      ...scheduledReminders(env.DB, event.scheduledTime),
    ]);
  },
};
