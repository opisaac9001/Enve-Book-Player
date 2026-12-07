import { HTTPError } from "./http.mjs";

const day = 86_400_000;
const formatters = new Map();

function formatter(zone) {
  let value = formatters.get(zone);
  if (!value) {
    value = new Intl.DateTimeFormat("en-US", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric",
      hour: "numeric", minute: "numeric", second: "numeric" });
    if (formatters.size >= 64) formatters.clear();
    formatters.set(zone, value);
  }
  return value;
}

export function timeZone(value) {
  if (typeof value === "string" && value.length <= 64 && /^[A-Za-z][A-Za-z0-9_+\-/]*$/u.test(value)) {
    try {
      return formatter(value).resolvedOptions().timeZone;
    } catch {}
  }
  throw new HTTPError(400, "Choose a valid time zone.", "invalid_time_zone");
}

function wallClock(ms, zone) {
  const parts = Object.fromEntries(formatter(zone).formatToParts(ms).filter(({ type }) => type !== "literal").map(({ type, value }) => [type, Number(value)]));
  return { ...parts, millisecond: ((ms % 1000) + 1000) % 1000 };
}

const asUTC = ({ year, month, day: date, hour, minute, second, millisecond }) => Date.UTC(year, month - 1, date, hour, minute, second, millisecond);

const offsetAt = (ms, zone) => asUTC(wallClock(ms, zone)) - ms;

// Converts a wall-clock time in `zone` to UTC with the "compatible" policy: a repeated time resolves to its earlier instant,
// a time skipped by a DST change resolves to the same distance past the gap (02:30 in a 02:00 to 03:00 gap becomes 03:30).
// Offsets a day either side bracket any transition because zones never change offset twice within two days.
export function zonedTime(fields, zone) {
  const local = asUTC({ hour: 0, minute: 0, second: 0, millisecond: 0, ...fields });
  const before = offsetAt(local - day, zone);
  const after = offsetAt(local + day, zone);
  const matches = [local - before, local - after].filter((candidate) => offsetAt(candidate, zone) === local - candidate);
  return matches.length ? Math.min(...matches) : local - before;
}

// Moves by whole calendar days while keeping the wall-clock time, so a weekly 7 pm plan stays at 7 pm across DST.
export function addZonedDays(ms, days, zone) {
  const local = wallClock(ms, zone);
  const shifted = new Date(Date.UTC(local.year, local.month - 1, local.day) + days * day);
  return zonedTime({ ...local, year: shifted.getUTCFullYear(), month: shifted.getUTCMonth() + 1, day: shifted.getUTCDate() }, zone);
}

export const zonedYear = (year, zone) => [zonedTime({ year, month: 1, day: 1 }, zone), zonedTime({ year: year + 1, month: 1, day: 1 }, zone)];

export const zonedMonth = (ms, zone) => wallClock(ms, zone).month;
