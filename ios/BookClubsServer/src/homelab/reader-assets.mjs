import { readdirSync } from "node:fs";

const types = {
  mjs: "text/javascript; charset=utf-8", js: "text/javascript; charset=utf-8", css: "text/css; charset=utf-8",
  md: "text/plain; charset=utf-8", txt: "text/plain; charset=utf-8",
  bcmap: "application/octet-stream", pfb: "application/octet-stream", ttf: "font/ttf",
};
const safeName = /^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/u;
const licenseName = /^LICENSE(?:_[A-Z]+)?$/u;
const maxDepth = 3;
const maxFiles = 400;
const html = "text/html; charset=utf-8";

// Reader page only: Foliate needs inline styles and blob: chapters; scripts stay 'self' with no inline, eval or blob:.
// blob: chapters inherit this policy, so frame-ancestors must admit the reader page itself or Safari leaves them blank.
export const readerPolicy = "default-src 'none'; script-src 'self'; worker-src 'self'; style-src 'self' 'unsafe-inline' blob:; " +
  "img-src blob:; font-src blob:; media-src 'self'; frame-src blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'self'";

function contentType(name) {
  if (licenseName.test(name)) return types.txt;
  const extension = /\.([a-z0-9]+)$/u.exec(name)?.[1];
  return extension && Object.hasOwn(types, extension) ? types[extension] : null;
}

// [file, content type, policy override] by exact URL path; a request path never becomes part of a filesystem path.
export function publicAssets(root = new URL("../../public/", import.meta.url)) {
  const assets = new Map([
    ["/", [new URL("index.html", root), html]],
    ["/reader/", [new URL("reader/index.html", root), html, readerPolicy]],
  ]);
  const visit = (directory, prefix, depth) => {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      if (!safeName.test(entry.name)) continue;
      if (entry.isDirectory()) {
        if (depth < maxDepth) visit(new URL(entry.name + "/", directory), prefix + entry.name + "/", depth + 1);
      } else if (entry.isFile()) {
        const type = contentType(entry.name);
        if (type) assets.set(prefix + entry.name, [new URL(entry.name, directory), type]);
      }
    }
  };
  visit(root, "/", 0);
  if (assets.size > maxFiles) throw new Error("The public directory holds more files than the web interface ships.");
  return assets;
}
