// Filter for publisher stylesheets. Its output must stay inert under Foliate's own regex pass (epub.js replaceCSS).

const maxLength = 1_048_576;
const blocked = /^(?:-webkit-)?(?:image-set|image|src|element|cross-fade|expression)\s*\(/iu;

// Returns the string with "(" and "@" escaped so no later text-level rewrite can find url( or @import inside it.
function copyString(source, start) {
  const quote = source[start];
  let out = quote;
  for (let index = start + 1; index < source.length; index++) {
    const character = source[index];
    if (character === "\\") {
      if (index + 1 >= source.length) return null;
      out += character + source[++index];
    } else if (character === "\n" || character === "\r" || character === "\f") {
      return null;
    } else if (character === quote) {
      return { text: out + quote, end: index };
    } else {
      out += character === "(" ? "\\28 " : character === "@" ? "\\40 " : character;
    }
  }
  return null;
}

function skipArguments(source, open) {
  let depth = 0;
  for (let index = open; index < source.length; index++) {
    if (source[index] === '"' || source[index] === "'") {
      const string = copyString(source, index);
      if (!string) return -1;
      index = string.end;
    } else if (source[index] === "(") {
      depth++;
    } else if (source[index] === ")" && --depth === 0) {
      return index;
    }
  }
  return -1;
}

// `resolve(reference)` returns a book-relative href for a manifest picture or font, or null. An ambiguous sheet is dropped whole.
export function sanitizeCSS(source, resolve) {
  if (source.length > maxLength) return "";
  let out = "";
  let index = 0;
  while (index < source.length) {
    const character = source[index];
    const rest = source.slice(index, index + 24);
    if (character === "/" && source[index + 1] === "*") {
      const end = source.indexOf("*/", index + 2);
      index = end < 0 ? source.length : end + 2;
      out += " ";
    } else if (character === '"' || character === "'") {
      const string = copyString(source, index);
      if (!string) return "";
      out += string.text;
      index = string.end + 1;
    } else if (character === "\\" || character === "<") {
      return "";
    } else if (character === "@" && /^@import/iu.test(rest)) {
      index += 7;
      while (index < source.length && source[index] !== ";") {
        if (source[index] === '"' || source[index] === "'") {
          const string = copyString(source, index);
          if (!string) return "";
          index = string.end;
        }
        index++;
      }
      index++;
    } else if (/^url\(/iu.test(rest)) {
      // Foliate matches url( anywhere, so an identifier that merely ends in "url" is neutralised too.
      const bare = !/[A-Za-z0-9_-]/u.test(source[index - 1] ?? "");
      let cursor = index + 4;
      while (/\s/u.test(source[cursor] ?? "")) cursor++;
      let reference = null;
      if (source[cursor] === '"' || source[cursor] === "'") {
        const string = copyString(source, cursor);
        if (!string) return "";
        reference = source.slice(cursor + 1, string.end);
        cursor = string.end + 1;
        while (/\s/u.test(source[cursor] ?? "")) cursor++;
        if (source[cursor] !== ")") return "";
      } else {
        const end = source.indexOf(")", cursor);
        if (end < 0) return "";
        reference = source.slice(cursor, end).trim();
        cursor = end;
      }
      const href = bare && !/[\\"'()\s]/u.test(reference) ? resolve(reference) : null;
      out += href ? 'url("' + href + '")' : "none";
      index = cursor + 1;
    } else if (!/[A-Za-z0-9_-]/u.test(source[index - 1] ?? "") && blocked.test(rest)) {
      const end = skipArguments(source, source.indexOf("(", index));
      if (end < 0) return "";
      out += "none";
      index = end + 1;
    } else {
      out += character;
      index++;
    }
  }
  return out;
}

export function sanitizeDeclarations(source, resolve) {
  return /[{}@]/u.test(source) ? "" : sanitizeCSS(source, resolve).trim();
}
