// Strict, bounded XML reader and writer on plain objects; it never creates DOM nodes from book bytes.

export class XMLError extends Error {}

const xmlNamespace = "http://www.w3.org/XML/1998/namespace";
const xmlnsNamespace = "http://www.w3.org/2000/xmlns/";
const maxDepth = 256;
const maxNodes = 250_000;
const maxAttributes = 128;

const qualifiedName = /^[\p{L}_][\p{L}\p{N}_.\-\u00b7]*(?::[\p{L}_][\p{L}\p{N}_.\-\u00b7]*)?$/u;
// Characters XML 1.0 cannot carry; dropping them keeps written documents well-formed.
const unrepresentable = /[^\u0009\u000a\u000d\u0020-\ud7ff\ue000-\ufffd\u{10000}-\u{10ffff}]/gu;

const startTag = /<([^\s<>/="'!?]+)((?:\s+[^\s<>/="']+\s*=\s*(?:"[^"<]*"|'[^'<]*'))*)\s*(\/?)>/yu;
const attributePattern = /\s+([^\s<>/="']+)\s*=\s*(?:"([^"]*)"|'([^']*)')/gu;

// The XHTML 1.0 named characters, which older EPUBs use freely.
const entities = new Map([["quot", 34], ["amp", 38], ["apos", 39], ["lt", 60], ["gt", 62]]);
("nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm " +
  "raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH " +
  "Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig " +
  "ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml " +
  "yacute thorn yuml").split(" ").forEach((name, index) => entities.set(name, 160 + index));
("OElig:338 oelig:339 Scaron:352 scaron:353 Yuml:376 fnof:402 circ:710 tilde:732 Alpha:913 Beta:914 Gamma:915 Delta:916 Epsilon:917 Zeta:918 " +
  "Eta:919 Theta:920 Iota:921 Kappa:922 Lambda:923 Mu:924 Nu:925 Xi:926 Omicron:927 Pi:928 Rho:929 Sigma:931 Tau:932 Upsilon:933 Phi:934 " +
  "Chi:935 Psi:936 Omega:937 alpha:945 beta:946 gamma:947 delta:948 epsilon:949 zeta:950 eta:951 theta:952 iota:953 kappa:954 lambda:955 " +
  "mu:956 nu:957 xi:958 omicron:959 pi:960 rho:961 sigmaf:962 sigma:963 tau:964 upsilon:965 phi:966 chi:967 psi:968 omega:969 thetasym:977 " +
  "upsih:978 piv:982 ensp:8194 emsp:8195 thinsp:8201 zwnj:8204 zwj:8205 lrm:8206 rlm:8207 ndash:8211 mdash:8212 lsquo:8216 rsquo:8217 " +
  "sbquo:8218 ldquo:8220 rdquo:8221 bdquo:8222 dagger:8224 Dagger:8225 bull:8226 hellip:8230 permil:8240 prime:8242 Prime:8243 lsaquo:8249 " +
  "rsaquo:8250 oline:8254 frasl:8260 euro:8364 image:8465 weierp:8472 real:8476 trade:8482 alefsym:8501 larr:8592 uarr:8593 rarr:8594 " +
  "darr:8595 harr:8596 crarr:8629 lArr:8656 uArr:8657 rArr:8658 dArr:8659 hArr:8660 forall:8704 part:8706 exist:8707 empty:8709 nabla:8711 " +
  "isin:8712 notin:8713 ni:8715 prod:8719 sum:8721 minus:8722 lowast:8727 radic:8730 prop:8733 infin:8734 ang:8736 and:8743 or:8744 cap:8745 " +
  "cup:8746 int:8747 there4:8756 sim:8764 cong:8773 asymp:8776 ne:8800 equiv:8801 le:8804 ge:8805 sub:8834 sup:8835 nsub:8836 sube:8838 " +
  "supe:8839 oplus:8853 otimes:8855 perp:8869 sdot:8901 lceil:8968 rceil:8969 lfloor:8970 rfloor:8971 lang:9001 rang:9002 loz:9674 " +
  "spades:9824 clubs:9827 hearts:9829 diams:9830").split(" ").forEach((pair) => {
  const [name, point] = pair.split(":");
  entities.set(name, Number(point));
});

// Entities declared by the document itself are never expanded.
function decode(value) {
  if (!value.includes("&")) return value;
  return value.replace(/&(#[0-9]{1,7}|#x[0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});/gu, (whole, reference) => {
    let point;
    if (reference[0] === "#") point = Number.parseInt(reference.slice(reference[1] === "x" ? 2 : 1), reference[1] === "x" ? 16 : 10);
    else point = entities.get(reference);
    if (point === undefined) return whole;
    const valid = point <= 0x10ffff && !(point >= 0xd800 && point <= 0xdfff) && (point >= 32 || point === 9 || point === 10 || point === 13);
    return valid ? String.fromCodePoint(point) : "�";
  });
}

function skipDoctype(source, start) {
  let quote = null;
  let subset = false;
  for (let index = start + 9; index < source.length; index++) {
    const character = source[index];
    if (quote) {
      if (character === quote) quote = null;
    } else if (character === '"' || character === "'") {
      quote = character;
    } else if (subset && source.startsWith("<!--", index)) {
      const end = source.indexOf("-->", index + 4);
      if (end < 0) break;
      index = end + 2;
    } else if (character === "[") {
      subset = true;
    } else if (character === "]") {
      subset = false;
    } else if (character === ">" && !subset) {
      return index + 1;
    }
  }
  throw new XMLError("Unterminated document type.");
}

const split = (name) => {
  const colon = name.indexOf(":");
  return colon < 0 ? ["", name] : [name.slice(0, colon), name.slice(colon + 1)];
};

export function parseXML(source) {
  const stack = [];
  const scopes = [Object.assign(Object.create(null), { xml: xmlNamespace })];
  let documentElement = null;
  let nodes = 0;
  let position = source.charCodeAt(0) === 0xfeff ? 1 : 0;
  const closing = (marker, from) => {
    const end = source.indexOf(marker, from);
    if (end < 0) throw new XMLError("Unterminated markup.");
    return end;
  };
  const text = (value) => {
    if (!value) return;
    if (stack.length) {
      if (++nodes > maxNodes) throw new XMLError("The document is too large.");
      stack.at(-1).childNodes.push({ nodeType: 3, nodeValue: value });
    } else if (value.trim()) {
      throw new XMLError("Text outside the root element.");
    }
  };
  while (position < source.length) {
    const open = source.indexOf("<", position);
    text(decode(source.slice(position, open < 0 ? source.length : open)));
    if (open < 0) break;
    if (source.startsWith("<!--", open)) {
      position = closing("-->", open + 4) + 3;
    } else if (source.startsWith("<![CDATA[", open)) {
      const end = closing("]]>", open + 9);
      if (!stack.length) throw new XMLError("Text outside the root element.");
      text(source.slice(open + 9, end));
      position = end + 3;
    } else if (source.startsWith("<?", open)) {
      position = closing("?>", open + 2) + 2;
    } else if (source.startsWith("<!DOCTYPE", open)) {
      if (documentElement) throw new XMLError("Misplaced document type.");
      position = skipDoctype(source, open);
    } else if (source[open + 1] === "/") {
      const end = closing(">", open + 2);
      const element = stack.pop();
      if (!element || source.slice(open + 2, end).trim() !== element.name) throw new XMLError("Mismatched closing tag.");
      scopes.pop();
      position = end + 1;
    } else {
      startTag.lastIndex = open;
      const match = startTag.exec(source);
      if (!match) throw new XMLError("Malformed tag.");
      const [whole, name, attributeSource, selfClosing] = match;
      if (!qualifiedName.test(name)) throw new XMLError("Invalid element name.");
      if (stack.length >= maxDepth) throw new XMLError("The document is nested too deeply.");
      if (++nodes > maxNodes) throw new XMLError("The document is too large.");
      if (!stack.length && documentElement) throw new XMLError("More than one root element.");
      const declared = [];
      let scope = scopes.at(-1);
      for (const [, attributeName, double, single] of attributeSource.matchAll(attributePattern)) {
        if (declared.length === maxAttributes) throw new XMLError("An element has too many attributes.");
        if (!qualifiedName.test(attributeName)) throw new XMLError("Invalid attribute name.");
        if (declared.some(([existing]) => existing === attributeName)) throw new XMLError("An attribute is repeated.");
        const value = decode((double ?? single).replace(/[\t\n\r]/gu, " "));
        declared.push([attributeName, value]);
        if (attributeName === "xmlns" || attributeName.startsWith("xmlns:")) {
          if (scope === scopes.at(-1)) scope = Object.create(scope);
          scope[attributeName === "xmlns" ? "" : attributeName.slice(6)] = value;
        }
      }
      const [prefix, localName] = split(name);
      const element = {
        nodeType: 1, name, localName, namespaceURI: scope[prefix] || null, childNodes: [],
        attributes: declared.map(([attributeName, value]) => {
          const [attributePrefix, attributeLocal] = split(attributeName);
          const namespaceURI = attributeName === "xmlns" || attributePrefix === "xmlns" ? xmlnsNamespace : attributePrefix ? scope[attributePrefix] || null : null;
          return { name: attributeName, localName: attributeLocal, namespaceURI, value };
        }),
      };
      if (stack.length) stack.at(-1).childNodes.push(element);
      else documentElement = element;
      if (!selfClosing) {
        stack.push(element);
        scopes.push(scope);
      }
      position = open + whole.length;
    }
  }
  if (!documentElement || stack.length) throw new XMLError("The document is incomplete.");
  return documentElement;
}

export function attribute(element, localName, namespace = null) {
  for (const candidate of element.attributes) {
    if (candidate.localName === localName && candidate.namespaceURI === namespace) return candidate.value;
  }
  return null;
}

const textEscapes = { "&": "&amp;", "<": "&lt;", ">": "&gt;" };
const attributeEscapes = { ...textEscapes, '"': "&quot;", "\t": "&#9;", "\n": "&#10;", "\r": "&#13;" };
export const escapeText = (value) => value.replace(unrepresentable, "").replace(/[&<>]/gu, (character) => textEscapes[character]);
export const escapeAttribute = (value) => value.replace(unrepresentable, "").replace(/[&<>"\t\n\r]/gu, (character) => attributeEscapes[character]);

// `attributesFor(element)` returns the attributes to write, or null to leave out the element and its subtree.
export function serializeXML(root, attributesFor = (element) => element.attributes) {
  const write = (element) => {
    const attributes = attributesFor(element);
    if (!attributes) return "";
    let out = "<" + element.name;
    for (const { name, value } of attributes) out += " " + name + '="' + escapeAttribute(value) + '"';
    if (!element.childNodes.length) return out + "/>";
    out += ">";
    for (const child of element.childNodes) out += child.nodeType === 3 ? escapeText(child.nodeValue) : write(child);
    return out + "</" + element.name + ">";
  };
  return '<?xml version="1.0" encoding="UTF-8"?>' + write(root);
}
