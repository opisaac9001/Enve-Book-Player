import { hash, HTTPError } from "../http.mjs";

// The __Host- prefix needs Secure, so plain-HTTP loopback development uses the unprefixed name.
export const cookieName = (secure) => (secure ? "__Host-" : "") + "book_club_session";
const loopbackHost = /^(?:localhost|127(?:\.\d{1,3}){3}|\[::1\])(?::\d{1,5})?$/u;

export function createBrowserSessions(publicOrigin) {
  const secure = publicOrigin?.startsWith("https://") ?? false;
  const name = cookieName(secure);
  const flags = `; Path=/; HttpOnly; SameSite=Strict${secure ? "; Secure" : ""}`;
  // Without a configured public origin, browser sessions only work on loopback, so HTTP on a LAN is an explicit operator choice.
  const expectedOrigin = (request) => {
    if (publicOrigin) return publicOrigin;
    const host = request.headers.get("Host") ?? "";
    return loopbackHost.test(host) ? "http://" + host : null;
  };
  return {
    read(request) {
      for (const part of (request.headers.get("Cookie") ?? "").split(";")) {
        const separator = part.indexOf("=");
        if (part.slice(0, separator).trim() !== name) continue;
        const value = part.slice(separator + 1).trim();
        return /^[A-HJ-NP-Z2-9]{52}$/u.test(value) ? value : null;
      }
      return null;
    },
    requireOrigin(request) {
      const expected = expectedOrigin(request);
      if (!expected) throw new HTTPError(403, "Browser sign-in on this address needs BOOK_CLUB_PUBLIC_ORIGIN.", "origin_unconfigured");
      if (request.headers.get("Origin") !== expected) throw new HTTPError(403, "This request came from an unexpected origin.", "origin_mismatch");
    },
    csrfToken: (token) => hash("csrf:" + token),
    set: (token, expiresAt, now) => `${name}=${token}; Max-Age=${Math.max(0, Math.floor((expiresAt - now) / 1000))}${flags}`,
    clear: () => `${name}=; Max-Age=0${flags}`,
  };
}
