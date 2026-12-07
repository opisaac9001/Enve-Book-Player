// Rewrites a parsed chapter as fresh, always well-formed XHTML built only from allow-listed elements and attributes.

import { sanitizeCSS, sanitizeDeclarations } from "./css.mjs";
import { escapeAttribute, escapeText } from "./xml.mjs";

const svgNamespace = "http://www.w3.org/2000/svg";
const xmlNamespace = "http://www.w3.org/XML/1998/namespace";
const xlinkNamespace = "http://www.w3.org/1999/xlink";
const opsNamespace = "http://www.idpf.org/2007/ops";

// Carried by every chapter document, on top of the reader page's policy it inherits.
export const chapterPolicy = "default-src 'none'; script-src 'none'; style-src 'unsafe-inline' blob:; img-src blob:; font-src blob:; " +
  "connect-src 'none'; form-action 'none'; frame-src 'none'; media-src 'none'; object-src 'none'; base-uri 'none'";

const safeTags = new Set([
  "a", "p", "div", "span", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "code", "em", "strong", "i", "b", "u", "s",
  "sub", "sup", "small", "br", "hr", "wbr", "ul", "ol", "li", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
  "caption", "col", "colgroup", "figure", "figcaption", "section", "article", "aside", "header", "footer", "nav", "cite", "q",
  "abbr", "dfn", "kbd", "samp", "var", "mark", "ruby", "rt", "rp", "del", "ins", "time", "bdi", "bdo", "address",
]);
// Removed with everything inside them; any other unknown element is unwrapped and its text kept.
const dropped = new Set([
  "script", "iframe", "frame", "frameset", "noframes", "object", "embed", "applet", "form", "input", "button", "select",
  "option", "optgroup", "textarea", "datalist", "output", "meta", "base", "title", "head", "template", "noscript",
  "audio", "video", "source", "track", "canvas", "map", "area", "dialog", "param", "slot", "portal", "annotation", "annotation-xml",
]);
const empty = new Set(["br", "hr", "wbr", "col"]);
const maxDepth = 120;
const maxPictures = 300;
// Ids end up inside CFIs, so they are held to what the position API accepts.
export const idPattern = /^[^\s"'<>\\\u0000-\u001f\u007f]{1,128}$/u;
const languagePattern = /^[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8}){0,4}$/u;
const tokenPattern = /^[^\s"'<>&=`]{1,64}$/u;
const integer = (value, low, high) => /^-?\d{1,6}$/u.test(value) && Number(value) >= low && Number(value) <= high;
const tokens = (value, pattern, max) => value.split(/\s+/u).filter((token) => pattern.test(token)).slice(0, max).join(" ");
const plain = (value, max) => value.replace(/[\u0000-\u001f\u007f]/gu, " ").slice(0, max);
const named = (element) => element.localName.toLowerCase();

function attribute(element, name, namespace = null) {
  for (const candidate of element.attributes) {
    if (candidate.localName.toLowerCase() === name && candidate.namespaceURI === namespace) return candidate.value;
  }
  return null;
}

function textOf(root, max) {
  let value = "";
  const pending = [root];
  while (pending.length && value.length < max) {
    const node = pending.pop();
    if (node.nodeType === 3) value += node.nodeValue;
    else for (let index = node.childNodes.length - 1; index >= 0; index--) pending.push(node.childNodes[index]);
  }
  return value.slice(0, max);
}

// `links` maps a reference to a book-relative href, or null when it is not a document, picture, stylesheet or CSS resource of the book.
export function sanitizeDocument(root, links) {
  const budget = { nodes: 60_000, text: 6_000_000, pictures: maxPictures };
  const head = [];
  let truncated = false;
  // Gathered by name first: source names differing only by case must not be written twice.
  const serialize = (entries) => {
    let out = "";
    for (const [name, value] of entries) out += " " + name + '="' + escapeAttribute(value) + '"';
    return out;
  };

  const attributes = (element, name) => {
    const kept = new Map();
    let anchorName;
    for (const candidate of element.attributes) {
      const key = candidate.localName.toLowerCase();
      const { namespaceURI: namespace, value } = candidate;
      if (namespace === xmlNamespace) {
        if (key === "lang" && languagePattern.test(value)) kept.set("xml:lang", value);
        continue;
      }
      if (namespace === opsNamespace) {
        const types = key === "type" ? tokens(value, /^[\w:.-]{1,64}$/u, 8) : "";
        if (types) kept.set("epub:type", types);
        continue;
      }
      if (namespace) continue;
      if (key === "id" && idPattern.test(value)) {
        kept.set("id", value);
      } else if (key === "name" && name === "a" && idPattern.test(value)) {
        anchorName = value;
      } else if (key === "class") {
        const classes = tokens(value, tokenPattern, 32);
        if (classes) kept.set("class", classes);
      } else if (key === "style") {
        const declarations = sanitizeDeclarations(value, links.resource);
        if (declarations) kept.set("style", declarations);
      } else if (key === "lang" && languagePattern.test(value)) {
        kept.set("lang", value);
      } else if (key === "dir" && ["ltr", "rtl", "auto"].includes(value.toLowerCase())) {
        kept.set("dir", value.toLowerCase());
      } else if (key === "title" || key === "aria-label") {
        kept.set(key, plain(value, 300));
      } else if (key === "hidden") {
        kept.set("hidden", "hidden");
      } else if (key === "role" && /^[a-z-]{1,40}$/u.test(value)) {
        kept.set("role", value);
      } else if (key === "aria-hidden" && (value === "true" || value === "false")) {
        kept.set("aria-hidden", value);
      } else if (key === "href" && name === "a") {
        const href = links.document(value);
        if (href) kept.set("href", href);
      } else if ((key === "colspan" || key === "rowspan") && (name === "td" || name === "th") && integer(value, 1, 100)) {
        kept.set(key, value);
      } else if (key === "span" && (name === "col" || name === "colgroup") && integer(value, 1, 100)) {
        kept.set("span", value);
      } else if (key === "start" && name === "ol" && integer(value, -99_999, 99_999)) {
        kept.set("start", value);
      } else if (key === "reversed" && name === "ol") {
        kept.set("reversed", "reversed");
      } else if (key === "type" && name === "ol" && ["1", "a", "A", "i", "I"].includes(value)) {
        kept.set("type", value);
      } else if (key === "value" && name === "li" && integer(value, -99_999, 99_999)) {
        kept.set("value", value);
      } else if (key === "datetime" && name === "time" && /^[\dT:.+Zz-]{1,40}$/u.test(value)) {
        kept.set("datetime", value);
      }
    }
    if (anchorName && !kept.has("id")) kept.set("id", anchorName);
    return serialize(kept);
  };

  const picture = (element, reference) => {
    const href = reference != null && budget.pictures > 0 ? links.picture(reference) : null;
    const alt = plain(attribute(element, "alt") ?? "", 500);
    if (!href) return alt.trim() ? "<span>" + escapeText(alt) + "</span>" : "";
    budget.pictures--;
    const kept = new Map([["src", href], ["alt", alt]]);
    for (const side of ["width", "height"]) {
      const value = attribute(element, side);
      if (value != null && integer(value, 1, 10_000)) kept.set(side, value);
    }
    const id = attribute(element, "id");
    if (id != null && idPattern.test(id)) kept.set("id", id);
    const classes = tokens(attribute(element, "class") ?? "", tokenPattern, 32);
    if (classes) kept.set("class", classes);
    return "<img" + serialize(kept) + "/>";
  };

  // SVG markup is dropped; bitmap pictures it embeds from the book are kept as ordinary images.
  const vector = (svg) => {
    let out = "";
    const pending = [svg];
    while (pending.length) {
      const node = pending.pop();
      if (--budget.nodes < 0) {
        truncated = true;
        break;
      }
      if (named(node) === "image") out += picture(node, attribute(node, "href") ?? attribute(node, "href", xlinkNamespace));
      for (let index = node.childNodes.length - 1; index >= 0; index--) {
        if (node.childNodes[index].nodeType === 1) pending.push(node.childNodes[index]);
      }
    }
    return out;
  };

  const style = (element) => {
    const type = attribute(element, "type");
    if (type != null && type.trim().toLowerCase() !== "text/css") return;
    const css = sanitizeCSS(textOf(element, 1_048_577), links.resource);
    if (css.trim()) head.push('<style type="text/css">' + escapeText(css) + "</style>");
  };

  const stylesheet = (element) => {
    const relation = (attribute(element, "rel") ?? "").toLowerCase().split(/\s+/u);
    if (!relation.includes("stylesheet") || relation.includes("alternate")) return;
    const href = links.stylesheet(attribute(element, "href") ?? "");
    if (href) head.push('<link rel="stylesheet" type="text/css"' + serialize([["href", href]]) + "/>");
  };

  // Recursion is bounded by the parser's 256-level nesting cap.
  const walk = (node, depth) => {
    let out = "";
    for (const child of node.childNodes) {
      if (truncated) break;
      if (child.nodeType === 3) {
        if ((budget.text -= child.nodeValue.length) < 0) {
          truncated = true;
          break;
        }
        out += escapeText(child.nodeValue);
        continue;
      }
      if (--budget.nodes < 0) {
        truncated = true;
        break;
      }
      const name = named(child);
      if (name === "svg" || child.namespaceURI === svgNamespace) out += vector(child);
      else if (name === "style") style(child);
      else if (name === "link") stylesheet(child);
      else if (dropped.has(name)) continue;
      else if (name === "img" || name === "image") out += picture(child, attribute(child, "src"));
      else if (!safeTags.has(name) || depth >= maxDepth) out += walk(child, depth + 1);
      else if (empty.has(name)) out += "<" + name + attributes(child, name) + "/>";
      else out += "<" + name + attributes(child, name) + ">" + walk(child, depth + 1) + "</" + name + ">";
    }
    return out;
  };

  const isRoot = named(root) === "html";
  const find = (name) => (isRoot ? root.childNodes.find((child) => child.nodeType === 1 && named(child) === name) : null);
  const sourceHead = find("head");
  const sourceBody = find("body") ?? root;
  let title = "";
  let viewport = "";
  for (const child of sourceHead ? sourceHead.childNodes : []) {
    if (child.nodeType !== 1 || --budget.nodes < 0) continue;
    const name = named(child);
    if (name === "title") title = plain(textOf(child, 300), 300);
    else if (name === "style") style(child);
    else if (name === "link") stylesheet(child);
    else if (name === "meta" && (attribute(child, "name") ?? "").toLowerCase() === "viewport") {
      const content = attribute(child, "content") ?? "";
      if (/^[\w\s=,.;-]{1,200}$/u.test(content)) viewport = content;
    }
  }
  const body = walk(sourceBody, 0) + (truncated ? "<p>[The rest of this chapter is too large for the browser reader.]</p>" : "");
  return '<?xml version="1.0" encoding="UTF-8"?>' +
    '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="' + opsNamespace + '"' + (isRoot ? attributes(root, "html") : "") + "><head>" +
    '<meta http-equiv="Content-Security-Policy"' + serialize([["content", chapterPolicy]]) + "/>" +
    "<title>" + escapeText(title) + "</title>" +
    (viewport ? '<meta name="viewport"' + serialize([["content", viewport]]) + "/>" : "") +
    head.join("") + "</head><body" + (sourceBody === root ? "" : attributes(sourceBody, "body")) + ">" + body + "</body></html>";
}
