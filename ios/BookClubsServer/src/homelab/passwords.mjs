import { randomBytes, scrypt, timingSafeEqual } from "node:crypto";
import { HTTPError } from "../http.mjs";

const blockSize = 8;
const parallelization = 1;
const keyLength = 32;
const encoded = /^scrypt\$(\d{1,2})\$(\d{1,3})\$(\d{1,3})\$([A-Za-z0-9_-]{22})\$([A-Za-z0-9_-]{43})$/u;

// OWASP scrypt guidance (N = 2^17, r = 8, p = 1) needs about 128 MiB per derivation, hence the concurrency cap.
export function createPasswordService({ cost = 17, concurrency = 2, queue = 64 } = {}) {
  if (!Number.isInteger(cost) || cost < 10 || cost > 20) throw new Error("The scrypt cost must be a power of two between 2^10 and 2^20.");
  let active = 0;
  let dummy;
  const waiting = [];
  const next = () => {
    while (active < concurrency && waiting.length) waiting.shift()();
  };
  const bounded = (task) => new Promise((resolve, reject) => {
    if (waiting.length >= queue) {
      reject(new HTTPError(503, "The server is busy checking passwords. Try again in a moment."));
      return;
    }
    waiting.push(() => {
      active++;
      task().then(resolve, reject).finally(() => {
        active--;
        next();
      });
    });
    next();
  });
  const derive = (secret, salt, log2N, r, p) => new Promise((resolve, reject) => {
    const N = 2 ** log2N;
    scrypt(secret, salt, keyLength, { N, r, p, maxmem: 128 * N * r + 128 * r * p + 1_048_576 }, (error, key) => error ? reject(error) : resolve(key));
  });
  async function hash(secret) {
    const salt = randomBytes(16);
    const key = await bounded(() => derive(secret, salt, cost, blockSize, parallelization));
    return ["scrypt", cost, blockSize, parallelization, salt.toString("base64url"), key.toString("base64url")].join("$");
  }
  return {
    hash,
    // Unknown accounts verify against a throwaway hash so timing does not reveal whether a username exists.
    async verify(secret, stored) {
      const match = encoded.exec(stored ?? (dummy ??= await hash(randomBytes(32).toString("base64url"))));
      if (!match) return false;
      const key = await bounded(() => derive(secret, Buffer.from(match[4], "base64url"), Number(match[1]), Number(match[2]), Number(match[3])));
      return stored != null && timingSafeEqual(key, Buffer.from(match[5], "base64url"));
    },
  };
}
