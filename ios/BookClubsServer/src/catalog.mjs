import { HTTPError, response, text } from "./http.mjs";

// Catalogs are operator-configured libraries. Hosts browse only the libraries an administrator granted them; members never see them.
export async function grantedCatalogs(c) {
  const sources = c.env.CATALOGS ?? new Map();
  if (c.account.role === "admin") return [...sources.values()];
  const rows = await c.all("SELECT catalog_id AS id FROM catalog_grants WHERE account_id = ?", c.user);
  return rows.map(({ id }) => sources.get(id)).filter(Boolean);
}

export async function catalogRoutes(c) {
  const [root, club, section, sourceID] = c.path;
  if (root !== "clubs" || !club || section !== "catalog" || c.path.length > 4 || c.method !== "GET") return null;
  await c.requireMembership(club, true);
  const sources = await grantedCatalogs(c);
  if (!sourceID) return response({ sources: sources.map(({ id, name, type }) => ({ id, name, type })) });
  const source = sources.find((entry) => entry.id === sourceID);
  if (!source) throw new HTTPError(404, "This catalog is unavailable.");
  await c.rateLimit("catalog", c.user, 60, 60_000);
  const query = text(c.url.searchParams.get("q"), 120, false) ?? "";
  const cursor = text(c.url.searchParams.get("cursor"), 4096, false);
  return response(await source.browse(query, cursor));
}
