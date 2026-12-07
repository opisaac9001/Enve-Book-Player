// The loader Foliate's EPUB class reads through: bounded archive access, and never publisher markup as written.

import { ArchiveError, limits, normalizePath, openArchive, resolvePath } from "./archive.mjs";
import { sanitizeCSS } from "./css.mjs";
import { chapterPolicy, idPattern, sanitizeDocument } from "./sanitize.mjs";
import { attribute, escapeAttribute, escapeText, parseXML, serializeXML } from "./xml.mjs";

const foreignNamespaces = new Set(["http://www.w3.org/1999/xhtml", "http://www.w3.org/2000/svg", "http://www.w3.org/1998/Math/MathML"]);
// Font obfuscation is not rights management.
const fontObfuscation = new Set(["http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC"]);
const fontType = /^(?:font\/(?:otf|ttf|woff2?|sfnt)|application\/(?:font-woff2?|font-sfnt|vnd\.ms-opentype|x-font-(?:ttf|otf|opentype|truetype|woff)))$/iu;
const fragmentPattern = /^[^\s#%"'<>`\\\u0000-\u001f\u007f]{1,128}$/u;

function classify(type) {
  if (/^(?:application\/xhtml\+xml|text\/html)$/iu.test(type)) return "document";
  if (/^text\/css$/iu.test(type)) return "style";
  if (/^image\/(?:png|jpe?g|gif|webp)$/iu.test(type)) return "picture";
  if (fontType.test(type)) return "font";
  if (/^application\/x-dtbncx\+xml$/iu.test(type)) return "ncx";
  return "other";
}

function rasterType(bytes) {
  const starts = (...signature) => signature.every((byte, index) => bytes[index] === byte);
  if (starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return "image/png";
  if (starts(0xff, 0xd8, 0xff)) return "image/jpeg";
  if (starts(0x47, 0x49, 0x46, 0x38)) return "image/gif";
  if (starts(0x52, 0x49, 0x46, 0x46) && bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50) return "image/webp";
  return null;
}

const children = (node, name) => node.childNodes.filter((child) => child.nodeType === 1 && child.localName === name);

function descendants(root, name) {
  const found = [];
  const pending = [root];
  while (pending.length) {
    const node = pending.pop();
    for (let index = node.childNodes.length - 1; index >= 0; index--) {
      if (node.childNodes[index].nodeType === 1) pending.push(node.childNodes[index]);
    }
    if (node !== root && node.localName === name) found.push(node);
  }
  return found;
}

// Escapes what Foliate's URL handling or its CSS regex would misread, so a segment maps back to the same entry.
function relativeHref(from, to) {
  const base = from.split("/").slice(0, -1);
  const target = to.split("/");
  let shared = 0;
  while (shared < base.length && shared < target.length - 1 && base[shared] === target[shared]) shared++;
  return [...Array(base.length - shared).fill(".."), ...target.slice(shared).map((segment) =>
    encodeURI(segment).replace(/[#?:'()!*]/gu, (character) => "%" + character.charCodeAt(0).toString(16).toUpperCase()))].join("/");
}

const notice = (message) => '<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head>' +
  '<meta http-equiv="Content-Security-Policy" content="' + chapterPolicy + '"/><title></title></head>' +
  "<body><p>" + escapeText(message) + "</p></body></html>";

// `deobfuscate: false` hides the font-obfuscation list from Foliate where WebCrypto is unavailable.
export async function createBookLoader(blob, { deobfuscate = true } = {}) {
  const archive = await openArchive(blob);
  const unreadable = () => new ArchiveError("This EPUB is missing parts the reader needs. Download it instead.");

  // Foliate hands paths back after its own URL handling, so the escaped spelling is accepted too.
  const locate = (uri) => {
    const path = normalizePath(uri);
    if (path && archive.has(path)) return path;
    try {
      const decoded = normalizePath(decodeURIComponent(uri));
      return decoded && archive.has(decoded) ? decoded : null;
    } catch {
      return null;
    }
  };
  const xml = async (path) => {
    const source = await archive.text(path, limits.packageBytes);
    if (source == null) throw unreadable();
    try {
      return parseXML(source);
    } catch {
      throw unreadable();
    }
  };
  // Package files never need HTML, SVG or MathML elements, which a browser parser would instantiate.
  const plainAttributes = (element) => (foreignNamespaces.has(element.namespaceURI) ? null : element.attributes);

  if (archive.has("META-INF/encryption.xml")) {
    const protection = descendants(await xml("META-INF/encryption.xml"), "EncryptedData");
    if (protection.some((entry) => {
      const method = descendants(entry, "EncryptionMethod")[0];
      return !method || !fontObfuscation.has(attribute(method, "Algorithm"));
    })) {
      throw new ArchiveError("This EPUB is protected by rights management and cannot be opened in the browser.");
    }
  }

  const container = await xml("META-INF/container.xml");
  const rootfiles = descendants(container, "rootfile");
  const rootfile = rootfiles.find((entry) => attribute(entry, "media-type") === "application/oebps-package+xml") ?? rootfiles[0];
  const packagePath = rootfile && normalizePath(attribute(rootfile, "full-path"));
  if (!packagePath || !archive.has(packagePath)) throw unreadable();
  const pack = await xml(packagePath);
  // Foliate takes the package path from the container, so it is given the normalised one.
  const containerSource = '<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">' +
    '<rootfiles><rootfile full-path="' + escapeAttribute(packagePath) + '" media-type="application/oebps-package+xml"/></rootfiles></container>';

  // The manifest is rewritten so Foliate and this loader agree on paths, chapter type and the absence of overlays.
  const kinds = new Map();
  const rewritten = new Map();
  const removed = new Set();
  const kindByID = new Map();
  const manifest = children(pack, "manifest")[0];
  if (!manifest || !children(pack, "metadata").length) throw unreadable();
  for (const item of children(manifest, "item")) {
    const target = resolvePath(packagePath, attribute(item, "href") ?? "");
    const id = attribute(item, "id");
    if (!id || !target || !archive.has(target.path) || kinds.has(target.path)) {
      removed.add(item);
      continue;
    }
    const kind = classify(attribute(item, "media-type") ?? "");
    kinds.set(target.path, kind);
    kindByID.set(id, kind);
    rewritten.set(item, { href: relativeHref(packagePath, target.path), type: kind === "document" ? "application/xhtml+xml" : null });
  }
  const spine = children(pack, "spine")[0];
  let chapters = 0;
  for (const reference of spine ? children(spine, "itemref") : []) {
    if (kindByID.get(attribute(reference, "idref")) === "document") chapters++;
    else removed.add(reference);
  }
  if (!chapters) throw new ArchiveError("This EPUB has no readable chapters. Download it instead.");
  const packageSource = serializeXML(pack, (element) => {
    if (removed.has(element) || foreignNamespaces.has(element.namespaceURI)) return null;
    const rewrite = rewritten.get(element);
    // Foliate copies spine ids into CFIs; one the position API would refuse is left out.
    if (element.localName === "itemref") return element.attributes.filter(({ name, value }) => name !== "id" || idPattern.test(value));
    if (!rewrite) return element.attributes;
    return element.attributes.filter(({ name }) => name !== "media-overlay").map((entry) =>
      entry.name === "href" ? { ...entry, value: rewrite.href } :
      entry.name === "media-type" && rewrite.type ? { ...entry, value: rewrite.type } : entry);
  });

  const linksFor = (path) => {
    const reference = (value, allowed) => {
      const target = resolvePath(path, value);
      return target && allowed.includes(kinds.get(target.path)) ? target : null;
    };
    return {
      document(value) {
        const target = reference(value, ["document"]);
        if (!target) return null;
        const fragment = target.fragment && fragmentPattern.test(target.fragment) ? "#" + target.fragment : "";
        return target.path === path ? fragment || null : relativeHref(path, target.path) + fragment;
      },
      picture: (value) => { const target = reference(value, ["picture"]); return target && relativeHref(path, target.path); },
      stylesheet: (value) => { const target = reference(value, ["style"]); return target && relativeHref(path, target.path); },
      resource: (value) => { const target = reference(value, ["picture", "font"]); return target && relativeHref(path, target.path); },
    };
  };

  // A chapter that cannot be shown safely becomes a notice, so Foliate still gets well-formed XHTML.
  async function chapter(path) {
    let source;
    try {
      source = await archive.text(path, limits.documentBytes);
    } catch (error) {
      if (error instanceof ArchiveError) return notice("This chapter is too large for the browser reader. Download the book to read it in another app.");
      throw error;
    }
    let root;
    try {
      root = parseXML(source);
    } catch {
      return notice("This chapter is not valid XHTML, so the browser reader cannot show it safely. Download the book to read it in another app.");
    }
    return sanitizeDocument(root, linksFor(path));
  }

  return {
    async loadText(uri) {
      const path = locate(uri);
      if (!path) return null;
      if (path === packagePath) return packageSource;
      if (path === "META-INF/container.xml") return containerSource;
      if (path === "META-INF/encryption.xml" && !deobfuscate) return null;
      const kind = kinds.get(path);
      if (kind === "document") return chapter(path);
      if (kind === "style") {
        const css = sanitizeCSS(await archive.text(path, limits.packageBytes).catch(() => ""), linksFor(path).resource);
        return css.trim() ? css : "/**/";
      }
      if (kind !== "ncx" && !(path.startsWith("META-INF/") && path.endsWith(".xml"))) return null;
      // Foliate carries on without an optional package file.
      try {
        return serializeXML(await xml(path), plainAttributes);
      } catch {
        return null;
      }
    },
    // Pictures must carry a bitmap signature whatever the manifest claims.
    async loadBlob(uri) {
      const path = locate(uri);
      const kind = path && kinds.get(path);
      if (kind !== "picture" && kind !== "font") return null;
      const bytes = await archive.bytes(path, limits.imageBytes).catch(() => null);
      if (!bytes) return null;
      if (kind === "font") return new Blob([bytes]);
      const type = rasterType(bytes);
      return type ? new Blob([bytes], { type }) : null;
    },
    getSize(uri) {
      const path = locate(uri);
      return path ? archive.size(path) : 0;
    },
    close: () => archive.close(),
  };
}
