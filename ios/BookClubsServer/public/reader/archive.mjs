import { BlobReader, ZipReader, configure } from "../vendor/zipjs/zip.js";

const mebibyte = 1_048_576;

export const limits = Object.freeze({
  archiveBytes: 64 * mebibyte,
  entries: 4000,
  expandedBytes: 256 * mebibyte,
  packageBytes: 2 * mebibyte,
  documentBytes: 4 * mebibyte,
  imageBytes: 16 * mebibyte,
});

// Messages on these errors are written for the person reading and shown as they are.
export class ReaderError extends Error {}
export class ArchiveError extends ReaderError {}

const unsafeCharacters = /[\u0000-\u001f\u007f\\]/u;

// A well-formed archive never needs "..", an absolute path or a drive letter in an entry name.
export function normalizePath(name) {
  if (typeof name !== "string" || !name || name.length > 1024 || unsafeCharacters.test(name) || name.startsWith("/") || /^[A-Za-z]:/u.test(name)) return null;
  const parts = [];
  for (const part of name.normalize("NFC").split("/")) {
    if (part === "" || part === ".") continue;
    if (part === "..") return null;
    parts.push(part);
  }
  return parts.length ? parts.join("/") : null;
}

// Resolves a reference against the file containing it; null for a scheme, an authority or a path leaving the archive.
export function resolvePath(base, reference) {
  if (typeof reference !== "string" || reference.length > 2048) return null;
  const trimmed = reference.trim();
  if (!trimmed || /^[a-z][a-z0-9+.-]*:/iu.test(trimmed) || trimmed.startsWith("//")) return null;
  const hash = trimmed.indexOf("#");
  let target;
  let fragment;
  try {
    target = decodeURIComponent((hash < 0 ? trimmed : trimmed.slice(0, hash)).split("?")[0]);
    fragment = hash < 0 ? null : decodeURIComponent(trimmed.slice(hash + 1));
  } catch {
    return null;
  }
  if (unsafeCharacters.test(target) || /^[a-z][a-z0-9+.-]*:/iu.test(target) || target.startsWith("//")) return null;
  if (target === "") return { path: base, fragment };
  const parts = target.startsWith("/") ? [] : base.split("/").slice(0, -1);
  for (const part of target.normalize("NFC").split("/")) {
    if (part === "" || part === ".") continue;
    if (part === "..") {
      if (!parts.length) return null;
      parts.pop();
    } else {
      parts.push(part);
    }
  }
  return parts.length ? { path: parts.join("/"), fragment } : null;
}

// Read from the end-of-central-directory record, so an oversized listing is refused before it is parsed.
async function declaredEntries(blob) {
  const tail = new Uint8Array(await blob.slice(Math.max(0, blob.size - 65_557)).arrayBuffer());
  for (let index = tail.length - 22; index >= 0; index--) {
    if (tail[index] === 0x50 && tail[index + 1] === 0x4b && tail[index + 2] === 0x05 && tail[index + 3] === 0x06) {
      return tail[index + 10] | (tail[index + 11] << 8);
    }
  }
  return null;
}

function decodeText(bytes) {
  const encoding = bytes[0] === 0xff && bytes[1] === 0xfe ? "utf-16le" : bytes[0] === 0xfe && bytes[1] === 0xff ? "utf-16be" : "utf-8";
  return new TextDecoder(encoding).decode(bytes);
}

export async function openArchive(blob) {
  if (blob.size > limits.archiveBytes) throw new ArchiveError("This book is larger than the 64 MB the browser reader opens. Download it instead.");
  const count = await declaredEntries(blob);
  if (count == null) throw new ArchiveError("This file is not a readable EPUB.");
  // 0xFFFF marks a ZIP64 directory, which is far past the entry limit.
  if (count > limits.entries) throw new ArchiveError("This EPUB holds more files than the browser reader opens. Download it instead.");
  configure({ useWebWorkers: false });
  const reader = new ZipReader(new BlobReader(blob));
  let listed;
  try {
    listed = await reader.getEntries();
  } catch {
    throw new ArchiveError("This file is not a readable EPUB.");
  }
  if (listed.length > limits.entries) throw new ArchiveError("This EPUB holds more files than the browser reader opens. Download it instead.");
  const entries = new Map();
  let expanded = 0;
  for (const entry of listed) {
    if (entry.directory) continue;
    const path = normalizePath(entry.filename);
    if (path == null) throw new ArchiveError("This EPUB contains unsafe file names, so it was not opened.");
    if (entries.has(path)) throw new ArchiveError("This EPUB lists the same file more than once, so it was not opened.");
    if (entry.encrypted) throw new ArchiveError("This EPUB is encrypted and cannot be opened in the browser.");
    expanded += entry.uncompressedSize;
    if (!Number.isSafeInteger(expanded) || expanded > limits.expandedBytes) {
      throw new ArchiveError("This EPUB expands to more than the browser reader opens. Download it instead.");
    }
    entries.set(path, entry);
  }

  // Headers can lie: inflated bytes are counted against the cap, the entry's declared size and the session total.
  const inflated = new Map();
  let spent = 0;
  async function bytes(path, cap) {
    const entry = entries.get(path);
    if (!entry) return null;
    const tooLarge = () => new ArchiveError("Part of this EPUB is too large for the browser reader. Download it instead.");
    const allowed = Math.min(cap, entry.uncompressedSize, limits.expandedBytes - spent + (inflated.get(path) ?? 0));
    if (entry.uncompressedSize > cap) throw tooLarge();
    const chunks = [];
    let size = 0;
    try {
      await entry.getData(new WritableStream({
        write(chunk) {
          size += chunk.length;
          if (size > allowed) throw tooLarge();
          chunks.push(chunk);
        },
      }));
    } catch {
      throw size > allowed ? tooLarge() : new ArchiveError("Part of this EPUB is damaged and could not be read.");
    }
    spent += size - (inflated.get(path) ?? 0);
    inflated.set(path, size);
    const contents = new Uint8Array(size);
    let offset = 0;
    for (const chunk of chunks) {
      contents.set(chunk, offset);
      offset += chunk.length;
    }
    return contents;
  }

  return {
    has: (path) => entries.has(path),
    size: (path) => entries.get(path)?.uncompressedSize ?? 0,
    bytes,
    async text(path, cap) {
      const contents = await bytes(path, cap);
      return contents && decodeText(contents);
    },
    close: () => reader.close(),
  };
}
