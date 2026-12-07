import { createHash } from "node:crypto";
import { createServer } from "node:http";
import { mkdirSync, readFileSync } from "node:fs";
import { isIP } from "node:net";
import { dirname } from "node:path";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { fileURLToPath } from "node:url";
import worker from "../worker.mjs";
import { defaultSourceURL, registrationPolicies } from "../accounts.mjs";
import { openDatabase } from "./sqlite.mjs";
import { loadCatalogs } from "./catalogs.mjs";
import { createMediaStore } from "./media.mjs";
import { createPasswordService } from "./passwords.mjs";
import { createBrowserSessions } from "./browser.mjs";
import { publicAssets } from "./reader-assets.mjs";
import { createHostStatus } from "./maintenance.mjs";

const assets = publicAssets().set("/openapi.json", [new URL("../../protocol/openapi.json", import.meta.url), "application/json; charset=utf-8"]);

function origin(value, setting) {
  const url = new URL(value);
  if (!["https:", "http:"].includes(url.protocol) || url.origin !== value) {
    throw new Error(`Set ${setting} to an HTTP(S) origin without a path or trailing slash.`);
  }
  return value;
}

const address = (value) => value?.replace(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/u, "$1");

export async function startServer({
  host = "127.0.0.1", port = 8794, database = "./data/book-club.sqlite", catalogConfig,
  moderatorToken, blockedWords, catalogs = loadCatalogs(catalogConfig), webOrigins = [],
  mediaDirectory = database === ":memory:" ? null : database + ".hosted-books",
  maxCopyBytes = 4_294_967_296, publicOrigin = null, registration = null, trustedProxies = [],
  sourceURL = defaultSourceURL, passwords = createPasswordService(),
} = {}) {
  if (!Number.isSafeInteger(maxCopyBytes) || maxCopyBytes < 1) throw new Error("Set BOOK_CLUB_COPY_MAX_BYTES to a positive integer.");
  if (registration != null && !registrationPolicies.includes(registration)) throw new Error("Set BOOK_CLUB_REGISTRATION to open, invite or closed.");
  if (publicOrigin != null) publicOrigin = origin(publicOrigin, "BOOK_CLUB_PUBLIC_ORIGIN");
  if (!/^https?:\/\//u.test(sourceURL) || !URL.canParse(sourceURL)) throw new Error("Set BOOK_CLUB_SOURCE_URL to an HTTP(S) URL.");
  const allowedOrigins = new Set(webOrigins.map((value) => origin(value, "each allowed web origin")));
  const proxies = new Set(trustedProxies.map((value) => {
    if (!isIP(value)) throw new Error("Set BOOK_CLUB_TRUSTED_PROXIES to a comma-separated list of IP addresses.");
    return address(value);
  }));
  const responseHeaders = {
    "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'",
    "Referrer-Policy": "no-referrer",
    "X-Content-Type-Options": "nosniff",
    ...(publicOrigin?.startsWith("https://") ? { "Strict-Transport-Security": "max-age=31536000" } : {}),
  };
  mkdirSync(dirname(database), { recursive: true, mode: 0o700 });
  const DB = openDatabase(database);
  let media;
  try { if (mediaDirectory) media = createMediaStore(DB, mediaDirectory, maxCopyBytes); }
  catch (error) { DB.close(); throw error; }
  const env = {
    DB, CATALOGS: catalogs, CLUB_MEDIA: media, CLUB_MODERATOR_TOKEN: moderatorToken, CLUB_BLOCKED_WORDS: blockedWords,
    PASSWORDS: passwords, BROWSER: createBrowserSessions(publicOrigin), BOOK_CLUB_REGISTRATION: registration, BOOK_CLUB_SOURCE_URL: sourceURL,
    HOST_STATUS: createHostStatus({ database, mediaDirectory: media ? mediaDirectory : null, publicOrigin,
      trustedProxies: proxies.size, webOrigins: allowedOrigins.size }),
  };
  const cleanup = async () => {
    try {
      await worker.scheduled({ scheduledTime: Date.now() }, env);
      await media?.collect();
    } catch {
      console.error("Book Club could not clean up expired records.");
    }
  };
  await cleanup();
  const timer = setInterval(cleanup, 900_000).unref();
  // Forwarded addresses are honored only from configured proxies.
  const clientAddress = (incoming) => {
    const socketAddress = address(incoming.socket.remoteAddress) ?? "local";
    const forwarded = proxies.has(socketAddress) ? incoming.headers["x-forwarded-for"]?.split(",").at(-1).trim() : null;
    return forwarded && isIP(forwarded) ? address(forwarded) : socketAddress;
  };
  const server = createServer({ requestTimeout: 15_000, headersTimeout: 10_000 }, async (incoming, outgoing) => {
    for (const [name, value] of Object.entries(responseHeaders)) outgoing.setHeader(name, value);
    try {
      const target = new URL(incoming.url, "http://book-club.invalid");
      if (!incoming.url.startsWith("/") || target.host !== "book-club.invalid") {
        outgoing.writeHead(400).end();
        return;
      }
      const method = incoming.method;
      if (!target.pathname.startsWith("/v1/")) {
        const asset = assets.get(target.pathname);
        if (!asset || !["GET", "HEAD"].includes(method)) {
          outgoing.writeHead(404).end();
          return;
        }
        if (asset[2]) outgoing.setHeader("Content-Security-Policy", asset[2]);
        const contents = readFileSync(asset[0]);
        const tag = '"' + createHash("sha256").update(contents).digest("base64url") + '"';
        if (incoming.headers["if-none-match"] === tag) {
          outgoing.writeHead(304, { ETag: tag, "Cache-Control": "no-cache" }).end();
          return;
        }
        outgoing.writeHead(200, { "Content-Type": asset[1], "Cache-Control": "no-cache", ETag: tag, "Content-Length": contents.length });
        outgoing.end(method === "HEAD" ? undefined : contents);
        return;
      }
      const headers = new Headers(incoming.headers);
      const requestOrigin = headers.get("Origin");
      if (allowedOrigins.size) outgoing.setHeader("Vary", "Origin");
      if (allowedOrigins.has(requestOrigin)) {
        outgoing.setHeader("Access-Control-Allow-Origin", requestOrigin);
        outgoing.setHeader("Access-Control-Expose-Headers", "Accept-Ranges, Content-Disposition, Content-Range");
        if (method === "OPTIONS") {
          outgoing.writeHead(204, {
            "Access-Control-Allow-Methods": "GET, HEAD, POST, PUT, PATCH, DELETE",
            "Access-Control-Allow-Headers": "Authorization, Content-Type, Range",
            "Access-Control-Max-Age": "600",
          }).end();
          return;
        }
      }
      headers.set("CF-Connecting-IP", clientAddress(incoming));
      const request = new Request(target, {
        method, headers,
        ...(!["GET", "HEAD"].includes(method) ? { body: Readable.toWeb(incoming), duplex: "half" } : {}),
      });
      const result = await worker.fetch(request, env);
      for (const [name, value] of result.headers) if (name !== "set-cookie") outgoing.setHeader(name, value);
      const cookies = result.headers.getSetCookie();
      if (cookies.length) outgoing.setHeader("Set-Cookie", cookies);
      outgoing.writeHead(result.status);
      if (method === "HEAD" || !result.body) outgoing.end();
      else await pipeline(Readable.fromWeb(result.body), outgoing);
    } catch {
      if (!outgoing.headersSent) {
        outgoing.writeHead(500, { "Content-Type": "application/json", "Cache-Control": "no-store" });
        outgoing.end('{"error":"Book Club is temporarily unavailable."}');
      } else {
        outgoing.destroy();
      }
    }
  });
  server.once("close", () => {
    clearInterval(timer);
    if (media) media.close().catch(() => {}).finally(() => DB.close());
    else DB.close();
  });
  return new Promise((resolve, reject) => {
    const failed = (error) => {
      clearInterval(timer);
      DB.close();
      reject(error);
    };
    server.once("error", failed);
    server.listen(port, host, () => {
      server.off("error", failed);
      resolve(server);
    });
  });
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  process.umask(0o077);
  const port = Number(process.env.BOOK_CLUB_PORT ?? 8794);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error("Set BOOK_CLUB_PORT to a valid TCP port.");
  const list = (value) => (value ?? "").split(",").map((entry) => entry.trim()).filter(Boolean);
  const server = await startServer({
    host: process.env.BOOK_CLUB_HOST,
    port,
    database: process.env.BOOK_CLUB_DATABASE,
    catalogConfig: process.env.BOOK_CLUB_CATALOG_CONFIG,
    moderatorToken: process.env.CLUB_MODERATOR_TOKEN,
    blockedWords: process.env.CLUB_BLOCKED_WORDS,
    webOrigins: list(process.env.BOOK_CLUB_WEB_ORIGINS),
    mediaDirectory: process.env.BOOK_CLUB_MEDIA_DIRECTORY,
    maxCopyBytes: Number(process.env.BOOK_CLUB_COPY_MAX_BYTES ?? 4_294_967_296),
    publicOrigin: process.env.BOOK_CLUB_PUBLIC_ORIGIN || null,
    registration: process.env.BOOK_CLUB_REGISTRATION || null,
    trustedProxies: list(process.env.BOOK_CLUB_TRUSTED_PROXIES),
    sourceURL: process.env.BOOK_CLUB_SOURCE_URL || defaultSourceURL,
  });
  for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, () => server.close());
  console.log(`book club: by Enve is listening on port ${server.address().port}.`);
}
