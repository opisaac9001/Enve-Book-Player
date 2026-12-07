import { date, fraction as fractionInput, HTTPError, response, text } from "./http.mjs";
import { hostedManifest } from "./hosted-copies.mjs";
import { clubAccess } from "./permissions.mjs";
import { live } from "./social.mjs";

export const readerFeature = "reader-positions";

const fields = `reader_positions.copy_id AS copyID, file_index AS fileIndex, kind, fraction, page, locator,
  audio_seconds AS audioSeconds, observed_at AS observedAt, updated_at AS updatedAt`;
// An EPUB CFI as the web reader produces it; stored opaquely. Positions return it only to their author, passage moments to the club.
export const locatorPattern = /^epubcfi\([^\u0000-\u0020\u007f"'<>\\]{1,2000}\)$/u;
const invalid = () => new HTTPError(400, "This reading position is invalid.", "invalid_position");
const copyChanged = () => new HTTPError(409, "The club copy changed. Reopen the book.", "copy_changed");
const changed = () => new HTTPError(409, "The club changed. Refresh and try again.");

// Re-asserted inside every write: live session, enabled account, club access, read still in the club.
function authority(c, club, read) {
  const session = live(c);
  return { sql: `${session.sql} AND ${clubAccess} AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ?)`,
    args: [...session.args, club, c.user, c.user, read, club] };
}

function kindOf(file) {
  if (file.contentType === "application/epub+zip") return "epub";
  if (file.contentType === "application/pdf") return "pdf";
  return file.contentType.startsWith("audio/") ? "audio" : null;
}

function placement(input) {
  const given = (name) => input[name] != null;
  const extras = { epub: ["page", "audioSeconds"], pdf: ["locator", "audioSeconds"], audio: ["locator", "page"] }[input.kind];
  if (!extras || extras.some(given)) throw invalid();
  if (input.kind === "epub") {
    if (typeof input.locator !== "string" || !locatorPattern.test(input.locator)) throw invalid();
    return [null, input.locator, null];
  }
  if (input.kind === "pdf") {
    if (!Number.isInteger(input.page) || input.page < 1 || input.page > 100_000) throw invalid();
    return [input.page, null, null];
  }
  if (!Number.isFinite(input.audioSeconds) || input.audioSeconds < 0 || input.audioSeconds > 4_000_000) throw invalid();
  return [null, null, input.audioSeconds];
}

async function save(c, club, read) {
  const input = await c.body();
  const copyID = text(input.copyID, 36);
  // An audiobook of unknown total length has an exact track position but no whole-book fraction.
  const fraction = input.kind === "audio" && input.fraction == null ? null : fractionInput(input.fraction);
  const [page, locator, audioSeconds] = placement(input);
  // Places are ordered by when the reader was there, not by when a request arrived; a client that sends no time gets the server's.
  const observed = input.observedAt == null ? c.now : date(input.observedAt);
  if (observed > c.now + 120_000) throw invalid();
  const manifest = await hostedManifest(c, read);
  if (manifest?.id !== copyID) throw copyChanged();
  const file = Number.isInteger(input.fileIndex) ? manifest.files[input.fileIndex] : undefined;
  if (!file || kindOf(file) !== input.kind) throw invalid();
  const allowed = authority(c, club, read);
  const result = await c.run(`INSERT INTO reader_positions (read_id, account_id, copy_id, file_index, kind, fraction, page, locator, audio_seconds, observed_at, updated_at)
    SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? WHERE ${allowed.sql}
      AND EXISTS (SELECT 1 FROM hosted_copies WHERE read_id = ? AND id = ?)
    ON CONFLICT(read_id, account_id) DO UPDATE SET copy_id = excluded.copy_id, file_index = excluded.file_index, kind = excluded.kind,
      fraction = excluded.fraction, page = excluded.page, locator = excluded.locator, audio_seconds = excluded.audio_seconds,
      observed_at = excluded.observed_at, updated_at = excluded.updated_at WHERE excluded.observed_at >= reader_positions.observed_at`,
  read, c.user, copyID, input.fileIndex, input.kind, fraction, page, locator, audioSeconds, observed, c.now,
  ...allowed.args, read, copyID);
  if (!result.meta.changes) {
    if (!await c.first("SELECT 1 FROM hosted_copies WHERE read_id = ? AND id = ?", read, copyID)) throw copyChanged();
    // A place observed before the stored one does not replace it, whatever order the requests arrived in.
    const newer = await c.first(`SELECT ${fields} FROM reader_positions WHERE read_id = ? AND account_id = ? AND copy_id = ? AND observed_at > ?
      AND ${allowed.sql}`, read, c.user, copyID, observed, ...allowed.args);
    if (newer) return response({ position: newer });
    throw changed();
  }
  return response({ position: { copyID, fileIndex: input.fileIndex, kind: input.kind, fraction, page, locator, audioSeconds, observedAt: observed, updatedAt: c.now } });
}

export async function readerRoutes(c) {
  const [root, club, section, read, resource] = c.path;
  if (root !== "clubs" || !club || section !== "reads" || !read || resource !== "position" || c.path.length !== 5) return null;
  if (!["GET", "PUT", "DELETE"].includes(c.method)) return null;
  if (!c.env.CLUB_MEDIA) throw new HTTPError(404, "This instance does not host club copies.", "reader_unavailable");
  await c.requireMembership(club);
  await c.requireRead(club, read);
  if (c.method === "PUT") return save(c, club, read);
  if (c.method === "DELETE") {
    const allowed = authority(c, club, read);
    const removed = await c.run(`DELETE FROM reader_positions WHERE read_id = ? AND account_id = ? AND ${allowed.sql}`, read, c.user, ...allowed.args);
    // Nothing to remove is fine while access holds; a caller who lost it mid-request is told so.
    if (!removed.meta.changes && !await c.first(`SELECT 1 WHERE ${allowed.sql}`, ...allowed.args)) throw changed();
    return response({ ok: true });
  }
  // The join hides a row from an earlier copy even before the cleanup trigger has run.
  const position = await c.first(`SELECT ${fields} FROM reader_positions
    JOIN hosted_copies ON hosted_copies.read_id = reader_positions.read_id AND hosted_copies.id = reader_positions.copy_id
    WHERE reader_positions.read_id = ? AND reader_positions.account_id = ?
      AND EXISTS (SELECT 1 FROM reads WHERE id = ? AND club_id = ?) AND ${clubAccess}`,
  read, c.user, read, club, club, c.user, c.user);
  return response({ position });
}
