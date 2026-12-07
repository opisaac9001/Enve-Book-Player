import { HTTPError, response } from "./http.mjs";
import { manages } from "./permissions.mjs";

// Club hosts and administrators review reports for the clubs they manage; the operator moderation token remains separate.
export async function reportRoutes(c) {
  const [root, club, section, id] = c.path;
  if (root !== "clubs" || !club || section !== "reports" || c.path.length > 4) return null;
  await c.requireMembership(club, true);
  if (!id && c.method === "GET") {
    return response(await c.all(`SELECT reports.id, reports.post_id AS postID, reports.reason, reports.created_at AS createdAt,
      COALESCE(reporterMembership.display_name, reporters.name) AS reporterName,
      posts.body, posts.passage, posts.is_spoiler AS isSpoiler, posts.author_id AS authorID,
      COALESCE(authorMembership.display_name, authors.name) AS authorName, reads.title AS readTitle
      FROM reports LEFT JOIN posts ON posts.id = reports.post_id LEFT JOIN reads ON reads.id = posts.read_id
      LEFT JOIN accounts AS reporters ON reporters.id = reports.reporter_id
      LEFT JOIN memberships AS reporterMembership ON reporterMembership.club_id = reports.club_id AND reporterMembership.account_id = reports.reporter_id
      LEFT JOIN accounts AS authors ON authors.id = posts.author_id
      LEFT JOIN memberships AS authorMembership ON authorMembership.club_id = reports.club_id AND authorMembership.account_id = posts.author_id
      WHERE reports.club_id = ? AND reports.resolved_at IS NULL ORDER BY reports.created_at LIMIT 100`, club));
  }
  if (id && c.method === "POST") {
    const input = await c.body();
    if (typeof input.removePost !== "boolean") throw new HTTPError(400, "Choose a resolution.");
    const results = await c.batch([
      c.sql(`DELETE FROM posts WHERE ? AND id = (SELECT post_id FROM reports WHERE id = ? AND club_id = ? AND resolved_at IS NULL) AND ${manages}`,
        Number(input.removePost), id, club, club, c.user, c.user),
      c.sql(`UPDATE reports SET resolved_at = ?, resolved_by = ?, resolution = ? WHERE id = ? AND club_id = ? AND resolved_at IS NULL AND ${manages}`,
        c.now, c.user, input.removePost ? "removed" : "kept", id, club, club, c.user, c.user),
    ]);
    if (!results[1].meta.changes) throw new HTTPError(404, "This report is unavailable.");
    return response({ ok: true });
  }
  return null;
}
