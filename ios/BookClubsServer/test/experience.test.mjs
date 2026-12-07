import assert from "node:assert/strict";
import { mkdir, mkdtemp, readdir, readFile, rm, symlink, writeFile } from "node:fs/promises";
import { existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import worker from "../src/worker.mjs";
import { startServer } from "../src/homelab/server.mjs";
import { createPasswordService } from "../src/homelab/passwords.mjs";
import { bootstrapAdministrator } from "../src/homelab/setup.mjs";
import { openDatabase } from "../src/homelab/sqlite.mjs";
import { loadCatalogs } from "../src/homelab/catalogs.mjs";
import { addZonedDays, zonedTime } from "../src/zones.mjs";
import { availableMigrations, createBackup, createHostStatus, inspectDatabase, MaintenanceError, restoreBackup } from "../src/homelab/maintenance.mjs";

const origin = (server) => "http://127.0.0.1:" + server.address().port;
const close = (server) => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
const passwords = createPasswordService({ cost: 12 });
const operator = { name: "Operator", username: "operator", password: "an operator passphrase" };
const hour = 3_600_000;
const day = 86_400_000;

function client(server, token) {
  return async (path, method = "GET", body, expected = 200) => {
    const response = await fetch(origin(server) + "/v1/" + path, {
      method,
      headers: { ...(token ? { Authorization: "Bearer " + token } : {}), ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const json = await response.json();
    assert.equal(response.status, expected, method + " " + path + " " + JSON.stringify(json));
    return json;
  };
}

async function lab(t, registration = "open") {
  const directory = await mkdtemp(join(tmpdir(), "book-club-experience-"));
  const database = join(directory, "club.sqlite");
  const setup = openDatabase(database);
  const bootstrap = await bootstrapAdministrator(setup, passwords, operator);
  setup.close();
  const server = await startServer({ port: 0, database, passwords, registration });
  const signedIn = await client(server)("sessions", "POST", operator, 201);
  t.after(async () => {
    if (server.listening) await close(server);
    await rm(directory, { recursive: true, force: true });
  });
  const anonymous = client(server);
  const handle = (name) => name.toLowerCase().replace(/[^a-z0-9]/gu, "-");
  const member = async (name, extra = {}) => {
    const created = await anonymous("accounts", "POST", { name, username: handle(name), password: name + " has a passphrase", ...extra }, 201);
    return { ...created, id: created.account.id, request: client(server, created.token) };
  };
  const admin = { ...signedIn, id: bootstrap.id, request: client(server, signedIn.token) };
  const host = async (name) => {
    const account = await member(name);
    await admin.request("admin/accounts/" + account.id, "PATCH", { role: "host" });
    return account;
  };
  return { server, directory, database, admin, anonymous, member, host, handle };
}

async function clubOf(host, name, checkpoints = [{ label: "Part 1" }, { label: "Part 2" }]) {
  const { id } = await host.request("clubs", "POST", { name, read: { title: name + " Book", author: "An Author", checkpoints } }, 201);
  const read = (await host.request("clubs/" + id)).reads[0].id;
  const readPath = "clubs/" + id + "/reads/" + read;
  return {
    id, read, readPath, path: "clubs/" + id,
    code: async () => (await host.request("clubs/" + id + "/invite", "POST")).code,
    join: async (account) => account.request("clubs/join", "POST", { code: (await host.request("clubs/" + id + "/invite", "POST")).code }),
  };
}

test("a welcome invitation signs a new member up and into one club atomically without bypassing registration", async (t) => {
  const site = await lab(t);
  const { admin, anonymous } = site;
  const host = await site.host("Host");
  const club = await clubOf(host, "Evening");
  const other = await clubOf(host, "Morning");
  await admin.request("admin/registration", "PUT", { policy: "invite" });
  const code = await club.code();

  const signup = (name, extra, expected) => anonymous("accounts", "POST", { name, username: site.handle(name), password: name + " has a passphrase", ...extra }, expected);
  assert.equal((await signup("Sneaky", { clubCode: code }, 403)).code, "invitation_required");
  await host.request("admin/invitations", "POST", { clubCode: code }, 403);
  assert.equal((await admin.request("admin/invitations", "POST", { clubCode: "ABCDEFGHJK" }, 404)).code, "club_invitation_invalid");

  const welcome = await admin.request("admin/invitations", "POST", { clubCode: code, maxUses: 1 }, 201);
  assert.equal(welcome.clubID, club.id);
  assert.equal(welcome.clubName, "Evening");
  assert.equal((await admin.request("admin")).invitations.find((entry) => entry.id === welcome.id).clubID, club.id);

  assert.equal((await signup("Reader", { invitation: welcome.code }, 404)).code, "club_invitation_invalid");
  assert.equal((await signup("Reader", { invitation: welcome.code, clubCode: await other.code() }, 404)).code, "club_invitation_invalid");
  assert.equal((await admin.request("admin")).invitations.find((entry) => entry.id === welcome.id).used, 0);

  const raw = (name) => fetch(origin(site.server) + "/v1/accounts", { method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ name, username: site.handle(name), password: name + " has a passphrase", invitation: welcome.code, clubCode: code }) }).then((result) => result.status);
  assert.deepEqual((await Promise.all([raw("Reader"), raw("Racer")])).sort(), [201, 404]);
  const joined = (await host.request(club.path)).members.map((entry) => entry.name);
  assert.equal(joined.filter((name) => ["Reader", "Racer"].includes(name)).length, 1);
  assert.equal((await admin.request("admin")).invitations.some((entry) => entry.id === welcome.id), false);

  const plain = await admin.request("admin/invitations", "POST", { maxUses: 3 }, 201);
  assert.equal(plain.clubID, null);
  const linked = await signup("Linked", { invitation: plain.code, clubCode: code }, 201);
  assert.equal(linked.joinedClubID, club.id);
  const unlinked = await signup("Unlinked", { invitation: plain.code }, 201);
  assert.equal("joinedClubID" in unlinked, false);

  const stale = await admin.request("admin/invitations", "POST", { clubCode: code }, 201);
  await host.request(club.path + "/invite", "DELETE");
  assert.equal((await signup("Late", { invitation: stale.code, clubCode: code }, 404)).code, "club_invitation_invalid");
  const fresh = await club.code();
  assert.equal((await signup("Late", { invitation: stale.code, clubCode: fresh }, 201)).joinedClubID, club.id);
  assert.equal((await signup("Elsewhere", { invitation: plain.code, clubCode: await other.code() }, 201)).joinedClubID, other.id);

  await admin.request("admin/registration", "PUT", { policy: "open" });
  assert.equal((await signup("Opener", { clubCode: "ABCDEFGHJK" }, 404)).code, "club_invitation_invalid");
  assert.equal((await signup("Opener", { clubCode: fresh }, 201)).joinedClubID, club.id);
  await admin.request("admin/registration", "PUT", { policy: "closed" });
  assert.equal((await signup("Closed", { clubCode: fresh }, 403)).code, "registration_closed");
});

test("meeting polls collect member availability and schedule one reading session", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const member = await site.member("Member");
  const blocked = await site.member("Blocked");
  const stranger = await site.member("Stranger");
  const club = await clubOf(host, "Evening");
  await club.join(member);
  await club.join(blocked);
  await member.request("me/notifications/settings", "PATCH", { clubs: true });
  const now = Date.now();
  const options = [now + 2 * day, now + 3 * day, now + 4 * day];
  const base = { title: "Next meeting", timeZone: "America/New_York", durationMinutes: 90, options };

  await member.request(club.path + "/meeting-polls", "POST", base, 403);
  assert.equal((await host.request(club.path + "/meeting-polls", "POST", { ...base, timeZone: "Mars/Olympus" }, 400)).code, "invalid_time_zone");
  await host.request(club.path + "/meeting-polls", "POST", { ...base, options: [now + day] }, 400);
  await host.request(club.path + "/meeting-polls", "POST", { ...base, options: [now - hour, now + day] }, 400);
  const { id } = await host.request(club.path + "/meeting-polls", "POST", base, 201);
  const pollPath = club.path + "/meeting-polls/" + id;
  await stranger.request(pollPath, "GET", undefined, 404);

  const poll = await member.request(pollPath);
  assert.equal(poll.state, "open");
  assert.equal(poll.timeZone, "America/New_York");
  const [a, b, c] = poll.options.map((option) => option.id);
  const inbox = await member.request("notifications");
  const announced = inbox.notifications.find((entry) => entry.kind === "club_meeting_poll");
  assert.deepEqual(announced.target, { kind: "meeting_poll", id });

  await member.request(pollPath + "/availability", "PUT", { availability: { [a]: "yes", [b]: "maybe" } });
  await blocked.request(pollPath + "/availability", "PUT", { availability: { [a]: "no", [c]: "yes" } });
  await member.request(pollPath + "/availability", "PUT", { availability: { [a]: "sometimes" } }, 400);
  await member.request(pollPath + "/availability", "PUT", { availability: { "00000000-0000-0000-0000-000000000000": "yes" } }, 409);
  await host.request(pollPath + "/availability", "PUT", { availability: { [a]: "yes" } });
  await site.admin.request(pollPath + "/availability", "PUT", { availability: { [a]: "yes" } }, 403);

  const tallied = await host.request(pollPath);
  assert.deepEqual(tallied.options.find((option) => option.id === a).counts, { yes: 2, maybe: 0, no: 1 });
  assert.equal(tallied.respondentCount, 3);
  assert.equal(tallied.respondents.length, 3);
  await member.request("blocks/" + blocked.id, "PUT");
  const filtered = await member.request(pollPath);
  assert.deepEqual(filtered.options.find((option) => option.id === a).counts, { yes: 2, maybe: 0, no: 0 });
  assert.equal(filtered.respondents.some((entry) => entry.accountID === blocked.id), false);
  assert.equal(filtered.options.find((option) => option.id === a).mine, "yes");

  await host.request(pollPath + "/options", "POST", { startsAt: options[0] }, 409);
  const extra = await host.request(pollPath + "/options", "POST", { startsAt: now + 5 * day }, 201);
  await member.request(pollPath + "/availability", "PUT", { availability: { [a]: "yes", [extra.id]: "yes" } });
  await host.request(pollPath + "/options/" + extra.id, "DELETE");
  assert.equal((await member.request(pollPath + "/availability", "PUT", { availability: { [a]: "no", [extra.id]: "maybe" } }, 409)).code, "options_changed");
  assert.equal((await member.request(pollPath)).options.find((option) => option.id === a).mine, "yes");
  await member.request(pollPath + "/options/" + a, "DELETE", undefined, 403);
  await host.request(pollPath, "PATCH", { title: "Final meeting", closesAt: null });

  const [first, second] = await Promise.allSettled([
    host.request(pollPath + "/close", "POST", { optionID: a }),
    host.request(pollPath + "/close", "POST", { optionID: b }),
  ]);
  assert.equal([first, second].filter((result) => result.status === "fulfilled").length, 1);
  const scheduled = await member.request(pollPath);
  assert.equal(scheduled.state, "scheduled");
  const { events } = await member.request(club.path + "/events");
  assert.equal(events.length, 1);
  assert.equal(events[0].id, scheduled.eventID);
  assert.equal(events[0].title, "Final meeting");
  assert.equal(events[0].durationMinutes, 90);
  assert.equal(events[0].startsAt, scheduled.options.find((option) => option.id === scheduled.chosenOptionID).startsAt);
  await member.request(club.path + "/events/" + scheduled.eventID + "/rsvp", "PUT", { status: "going" });
  assert.equal((await host.request(pollPath + "/close", "POST", { optionID: c }, 409)).code, "poll_scheduled");
  assert.equal((await member.request(pollPath + "/availability", "PUT", { availability: { [a]: "no" } }, 409)).code, "poll_scheduled");

  await host.request(pollPath, "DELETE");
  assert.equal((await member.request("notifications")).notifications.some((entry) => entry.kind === "club_meeting_poll"), false);
  assert.equal((await member.request(club.path + "/events")).events.length, 1);
});

test("plan templates are scoped to their owner or club and apply DST-safe schedules atomically", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const rival = await site.host("Rival");
  const member = await site.member("Member");
  const club = await clubOf(host, "Evening", []);
  await club.join(member);
  const checkpoints = [{ label: "Chapters 1-3", chapterKey: "c1" }, { label: "Chapters 4-6" }, { label: "Chapters 7-9" }];

  await member.request("me/plan-templates", "POST", { name: "Mine", checkpoints }, 403);
  const personal = await host.request("me/plan-templates", "POST", { name: "Three weeks", intervalDays: 7, checkpoints }, 201);
  assert.equal(personal.scope, "personal");
  assert.equal((await rival.request("me/plan-templates")).templates.length, 0);
  await rival.request("me/plan-templates/" + personal.id, "PATCH", { name: "Stolen" }, 404);
  await member.request(club.path + "/plan-templates", "GET", undefined, 403);
  await rival.request(club.path + "/plan-templates", "GET", undefined, 404);
  const shared = await host.request(club.path + "/plan-templates", "POST", { name: "Club plan", checkpoints: checkpoints.slice(0, 2) }, 201);
  assert.equal((await site.admin.request(club.path + "/plan-templates")).templates[0].id, shared.id);
  const renamed = await host.request("me/plan-templates/" + personal.id, "PATCH", { name: "Three parts" });
  assert.equal(renamed.name, "Three parts");

  await rival.request(club.readPath + "/plan/apply", "POST", { templateID: personal.id, startsAt: Date.now(), timeZone: "UTC" }, 404);
  const start = Date.UTC(2026, 2, 3, 0, 0);
  const applied = await host.request(club.readPath + "/plan/apply", "POST", { templateID: personal.id, startsAt: start, timeZone: "America/Los_Angeles" }, 201);
  assert.deepEqual(applied.checkpoints.map((entry) => new Date(entry.dueAt).toISOString()),
    ["2026-03-03T00:00:00.000Z", "2026-03-09T23:00:00.000Z", "2026-03-16T23:00:00.000Z"]);
  const plan = (await member.request(club.readPath)).checkpoints;
  assert.deepEqual(plan.map((entry) => entry.label), checkpoints.map((entry) => entry.label));
  assert.equal(plan[0].chapterKey, "c1");

  const copied = await host.request("me/plan-templates", "POST", { name: "Copied", fromReadID: club.read }, 201);
  assert.deepEqual(copied.checkpoints.map((entry) => entry.label), checkpoints.map((entry) => entry.label));
  await rival.request("me/plan-templates", "POST", { name: "Copy", fromReadID: club.read }, 404);

  const large = await host.request("me/plan-templates", "POST", { name: "Large", checkpoints: Array.from({ length: 22 }, (_, index) => ({ label: "Part " + index })) }, 201);
  assert.equal((await host.request(club.readPath + "/plan/apply", "POST", { templateID: large.id, startsAt: start, timeZone: "UTC" }, 409)).code, "checkpoint_limit");
  assert.equal((await member.request(club.readPath)).checkpoints.length, 3);
  const filler = await host.request("me/plan-templates", "POST", { name: "Filler", checkpoints: Array.from({ length: 19 }, (_, index) => ({ label: "Extra " + index })) }, 201);
  await host.request(club.readPath + "/plan/apply", "POST", { templateID: filler.id, startsAt: start, timeZone: "UTC" }, 201);
  const appliedActivity = async () => (await host.request(club.path)).activity.filter((entry) => entry.label === "Applied a plan template").length;
  const activityBefore = await appliedActivity();
  assert.equal((await host.request(club.readPath + "/plan/apply", "POST", { templateID: personal.id, startsAt: start, timeZone: "UTC" }, 409)).code, "checkpoint_limit");
  assert.equal((await member.request(club.readPath)).checkpoints.length, 22);
  assert.equal(await appliedActivity(), activityBefore);

  await member.request(club.readPath + "/plan/schedule", "PUT", { startsAt: start, intervalDays: 2, timeZone: "UTC" }, 403);
  const rescheduled = await host.request(club.readPath + "/plan/schedule", "PUT", { startsAt: start, intervalDays: 2, timeZone: "UTC", fromCheckpointID: plan[1].id });
  assert.equal(rescheduled.checkpoints.length, 21);
  assert.deepEqual(rescheduled.checkpoints.slice(0, 2).map((entry) => entry.id), [plan[1].id, plan[2].id]);
  assert.equal(rescheduled.checkpoints[1].dueAt - rescheduled.checkpoints[0].dueAt, 2 * day);
  assert.equal((await member.request(club.readPath)).checkpoints[0].dueAt, applied.checkpoints[0].dueAt);
  await host.request(club.readPath + "/plan/schedule", "PUT", { startsAt: start, intervalDays: 0, timeZone: "UTC" }, 400);
  await host.request("me/plan-templates/" + personal.id, "DELETE");
  await host.request("me/plan-templates/" + personal.id, "DELETE", undefined, 404);
});

test("wall-clock arithmetic resolves skipped and repeated local times compatibly and keeps milliseconds", () => {
  const zone = "America/Los_Angeles";
  const iso = (value) => new Date(value).toISOString();
  assert.equal(iso(zonedTime({ year: 2027, month: 3, day: 14, hour: 2, minute: 30, second: 0, millisecond: 123 }, zone)), "2027-03-14T10:30:00.123Z");
  assert.equal(iso(zonedTime({ year: 2027, month: 11, day: 7, hour: 1, minute: 30 }, zone)), "2027-11-07T08:30:00.000Z");
  assert.equal(iso(addZonedDays(Date.UTC(2027, 2, 7, 10, 30), 7, zone)), "2027-03-14T10:30:00.000Z");
  assert.equal(iso(addZonedDays(Date.UTC(2027, 10, 1, 8, 30), 6, zone)), "2027-11-07T08:30:00.000Z");
  assert.equal(iso(addZonedDays(Date.UTC(2026, 2, 3, 3, 0, 0, 456), 7, zone)), "2026-03-10T02:00:00.456Z");
  assert.equal(iso(zonedTime({ year: 2026, month: 1, day: 1 }, "Pacific/Apia")), "2025-12-31T11:00:00.000Z");
});

test("reminders are opt-in, generic, created once and withdrawn when they no longer apply", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const member = await site.member("Member");
  const quiet = await site.member("Quiet");
  const club = await clubOf(host, "Evening");
  await club.join(member);
  await club.join(quiet);
  await member.request("me/notifications/reminders", "PATCH", { sessionReminders: true, checkpointReminders: true, reminderLeadMinutes: 60, checkpointLeadHours: 24 });
  await member.request("me/notifications/reminders", "PATCH", { reminderLeadMinutes: 5 }, 400);
  const settings = await member.request("me/notifications/reminders");
  assert.equal(settings.sessionReminders, true);
  assert.equal(settings.checkpointLeadHours, 24);
  assert.equal((await quiet.request("me/notifications/reminders")).sessionReminders, false);
  assert.equal((await member.request("me/notifications/settings")).clubs, true);

  const { id: event } = await host.request(club.path + "/events", "POST", { title: "Secret Session Title", startsAt: Date.now() + 30 * 60_000 }, 201);
  const readDetail = await host.request(club.readPath);
  await host.request(club.readPath + "/checkpoints/" + readDetail.checkpoints[0].id, "PATCH", { label: "Hidden Label", dueAt: Date.now() + 2 * hour });
  await member.request("notifications/read-all", "POST");

  const reminders = async (account) => (await account.request("notifications")).notifications.filter((entry) => entry.kind.startsWith("reminder_"));
  const first = await reminders(member);
  assert.deepEqual(first.map((entry) => entry.kind).sort(), ["reminder_checkpoint", "reminder_session"]);
  assert.deepEqual(first.find((entry) => entry.kind === "reminder_session").target, { kind: "event", id: event });
  assert.deepEqual(first.find((entry) => entry.kind === "reminder_checkpoint").target, { kind: "checkpoint", id: readDetail.checkpoints[0].id, readID: club.read });
  assert.equal(JSON.stringify(first).includes("Secret Session Title") || JSON.stringify(first).includes("Hidden Label"), false);
  const scheduler = openDatabase(site.database);
  try {
    await worker.scheduled({ scheduledTime: Date.now() }, { DB: scheduler });
    await worker.scheduled({ scheduledTime: Date.now() }, { DB: scheduler });
  } finally {
    scheduler.close();
  }
  await Promise.all([member.request("notifications/unread"), member.request("notifications/digest"), member.request("notifications")]);
  assert.equal((await reminders(member)).length, 2);
  assert.equal((await member.request("notifications/unread")).unreadCount, 2);
  assert.equal((await reminders(quiet)).length, 0);

  await member.request(club.readPath + "/checkpoints/" + readDetail.checkpoints[0].id + "/complete", "PUT", {});
  assert.deepEqual((await reminders(member)).map((entry) => entry.kind), ["reminder_session"]);
  await host.request(club.path + "/events/" + event, "PATCH", { startsAt: Date.now() + 40 * 60_000 });
  const moved = await reminders(member);
  assert.equal(moved.length, 1);
  assert.notEqual(moved[0].id, first.find((entry) => entry.kind === "reminder_session").id);
  await member.request(club.path + "/events/" + event + "/rsvp", "PUT", { status: "declined" });
  await host.request(club.path + "/events/" + event, "PATCH", { startsAt: Date.now() + 50 * 60_000 });
  assert.equal((await reminders(member)).length, 0);
  await member.request(club.path + "/events/" + event + "/rsvp", "PUT", { status: "going" });
  await member.request("me/notifications/mutes/" + club.id, "PUT");
  assert.equal((await reminders(member)).length, 0);
  await member.request("me/notifications/mutes/" + club.id, "DELETE");
  assert.equal((await reminders(member)).length, 1);
  await member.request(club.path + "/leave", "POST");
  assert.equal((await reminders(member)).length, 0);
});

test("the journal stays with its author, hides revoked club context and feeds the year review", async (t) => {
  const site = await lab(t);
  const { admin } = site;
  const host = await site.host("Host");
  const member = await site.member("Member");
  const follower = await site.member("Follower");
  const club = await clubOf(host, "Evening");
  await club.join(member);
  await follower.request("profiles/" + member.id + "/follow", "POST");
  await member.request("me/followers/" + follower.id, "PUT", { accepted: true });
  const book = await member.request("books", "POST", { title: "Shared Book", author: "An Author" }, 201);

  await member.request("me/journal", "POST", { entryDate: "2026-02-30", body: "x" }, 400);
  await member.request("me/journal", "POST", { entryDate: "2026-02-03" }, 400);
  await member.request("me/journal", "POST", { entryDate: "2026-02-03", body: "x", bookID: "missing" }, 404);
  const outsider = await clubOf(host, "Private");
  await member.request("me/journal", "POST", { entryDate: "2026-02-03", body: "x", readID: outsider.read }, 404);
  const written = await member.request("me/journal", "POST", { entryDate: "2026-03-14", title: "Night thoughts", body: "Loved chapter two.",
    quote: "All happy families", quoteLocation: "p. 1", isFavorite: true, bookID: book.id, readID: club.read }, 201);
  assert.equal(written.read.clubName, "Evening");
  assert.equal(written.book.id, book.id);
  await member.request("me/journal", "POST", { entryDate: "2026-07-01", quote: "Second quote" }, 201);
  await member.request("me/journal", "POST", { entryDate: "2025-12-31", body: "Last year" }, 201);
  await member.request("me/journal/" + written.id, "PATCH", { body: null, quote: null }, 400);

  await admin.request("me/journal/" + written.id, "GET", undefined, 404);
  await host.request("me/journal/" + written.id, "PATCH", { body: "edited" }, 404);
  await host.request("me/journal/" + written.id, "DELETE", undefined, 404);
  assert.equal((await admin.request("me/journal")).entries.length, 0);
  assert.equal((await follower.request("social/feed")).posts.length, 0);

  const page = await member.request("me/journal?year=2026");
  assert.deepEqual(page.entries.map((entry) => entry.entryDate), ["2026-07-01", "2026-03-14"]);
  assert.equal((await member.request("me/journal?favorites=true")).entries.length, 1);
  assert.equal((await member.request("me/journal?bookID=" + book.id)).entries[0].id, written.id);

  await host.request(club.path + "/members/" + member.id, "DELETE");
  const revoked = await member.request("me/journal/" + written.id);
  assert.equal(revoked.read, null);
  assert.equal(revoked.book.title, "Shared Book");
  const edited = await member.request("me/journal/" + written.id, "PATCH", { body: "Still mine." });
  assert.equal(edited.read, null);
  assert.equal(edited.quote, "All happy families");

  const exported = await fetch(origin(site.server) + "/v1/me/journal/export", { headers: { Authorization: "Bearer " + member.token } });
  assert.match(exported.headers.get("Content-Disposition"), /attachment/u);
  const archive = await exported.json();
  assert.equal(archive.format, "enve-book-club-journal");
  assert.equal(archive.entries.length, 3);
  assert.equal(archive.entries.find((entry) => entry.id === written.id).read, null);

  await member.request("me/goals/2026", "PUT", { targetBooks: 12 });
  await member.request("me/goals/2026", "PUT", { targetBooks: 0 }, 400);
  assert.deepEqual((await member.request("me/goals")).goals.map((goal) => goal.targetBooks), [12]);
  await member.request("me/shelf/" + book.id, "PUT", { status: "finished", finishedAt: Date.UTC(2026, 0, 1, 5) });
  const other = await member.request("books", "POST", { title: "Second Book" }, 201);
  await member.request("me/shelf/" + other.id, "PUT", { status: "finished", finishedAt: Date.UTC(2027, 0, 1, 5) });
  const review = await member.request("me/year-review/2026?timeZone=America/Los_Angeles");
  assert.equal(review.goal.targetBooks, 12);
  assert.equal(review.finished.count, 1);
  assert.equal(review.months[0].finished, 0);
  const utcReview = await member.request("me/year-review/2026?timeZone=UTC");
  assert.equal(utcReview.finished.count, 1);
  assert.equal(utcReview.months[0].finished, 1);
  assert.equal(review.journal.entries, 2);
  assert.equal(review.journal.quotes, 2);
  assert.equal(review.months[2].entries, 1);
  assert.equal(review.favoriteQuotes[0].entryID, written.id);
  assert.equal((await admin.request("me/year-review/2026")).journal.entries, 0);
  await member.request("me/journal/" + written.id, "DELETE");
  await member.request("me/journal/" + written.id, "GET", undefined, 404);

  const bulk = openDatabase(site.database);
  try {
    bulk.batch(Array.from({ length: 1201 }, (_, index) => bulk.prepare(`INSERT INTO journal_entries (id, account_id, entry_date, body, created_at, updated_at)
      VALUES (?, ?, '2024-05-01', ?, ?, ?)`).bind(crypto.randomUUID(), member.id, "Entry " + index, index + 1, index + 1)));
  } finally {
    bulk.close();
  }
  const full = await (await fetch(origin(site.server) + "/v1/me/journal/export", { headers: { Authorization: "Bearer " + member.token } })).json();
  assert.equal(full.entries.length, 1203);
  assert.equal(new Set(full.entries.map((entry) => entry.id)).size, 1203);
  assert.deepEqual(full.goals.map((goal) => goal.year), [2026]);
});

test("diagnostics are administrator-only and never reveal secrets or paths", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  await host.request("admin/diagnostics", "GET", undefined, 403);
  await host.request("admin/setup", "PUT", { completed: true }, 403);
  const report = await site.admin.request("admin/diagnostics");
  assert.equal(report.counts.administrators, 1);
  assert.equal(report.counts.hosts, 1);
  assert.equal(report.registration.policy, "open");
  assert.ok(report.checks.some((check) => check.id === "registration" && check.status === "warning"));
  assert.equal(report.setup.steps.find((step) => step.id === "host").done, true);
  assert.equal((await site.admin.request("admin/setup", "PUT", { completed: true })).completedAt > 0, true);
  assert.ok((await site.admin.request("admin/diagnostics")).setup.completedAt > 0);

  const DB = openDatabase(site.database);
  t.after(() => DB.close());
  const status = createHostStatus({ database: site.database, mediaDirectory: site.database + ".hosted-books", publicOrigin: "http://club.lan:8794", trustedProxies: 0, webOrigins: 1 });
  const catalogConfig = join(site.directory, "diagnostic-catalogs.json");
  await writeFile(catalogConfig, JSON.stringify([{ id: "opds", name: "Library", type: "opds", shareFiles: true, url: "http://library.internal/opds" }]));
  const env = { DB, HOST_STATUS: status, CLUB_MODERATOR_TOKEN: "moderator-secret-value", PASSWORDS: passwords, BOOK_CLUB_REGISTRATION: "open",
    CATALOGS: loadCatalogs(catalogConfig) };
  const result = await worker.fetch(new Request("http://club.invalid/v1/admin/diagnostics", { headers: { Authorization: "Bearer " + site.admin.token } }), env);
  const body = await result.text();
  assert.equal(result.status, 200);
  for (const secret of ["moderator-secret-value", "library.internal", "club.lan", site.directory]) assert.equal(body.includes(secret), false);
  const hosted = JSON.parse(body);
  assert.equal(hosted.runtime, "homelab");
  assert.equal(hosted.schema.current, true);
  assert.deepEqual(hosted.schema.pending, []);
  assert.equal(hosted.moderation.tokenConfigured, true);
  assert.deepEqual(hosted.catalogs, [{ id: "opds", name: "Library", type: "opds", sharesFiles: true, grantedHosts: 0 }]);
  assert.ok(hosted.checks.some((check) => check.id === "public_origin" && check.status === "warning"));
  assert.ok(hosted.checks.some((check) => check.id === "trusted_proxies"));
  assert.ok(hosted.storage.databaseBytes > 0);
});

test("backups capture the database and hosted copies while running and restore only into a fresh location", async (t) => {
  const site = await lab(t);
  const host = await site.host("Host");
  const member = await site.member("Member");
  const club = await clubOf(host, "Evening");
  await club.join(member);
  await member.request("me/journal", "POST", { entryDate: "2026-01-02", body: "Private words" }, 201);
  const copy = "0f6a3c1e-1111-4222-8333-944455556666";
  const writer = openDatabase(site.database);
  writer.prepare("INSERT INTO hosted_copies (read_id, id, manifest) VALUES (?, ?, ?)").bind(club.read, copy,
    JSON.stringify({ id: copy, title: "Evening Book", format: "ebook", files: [{ index: 0, name: "Evening Book.epub", bytes: 11, contentType: "application/epub+zip" }] })).run();
  writer.close();
  await mkdir(join(site.database + ".hosted-books", "copy-" + copy), { recursive: true });
  await writeFile(join(site.database + ".hosted-books", "copy-" + copy, "0"), "hello world");

  const bundle = join(site.directory, "backups", "first");
  const made = await createBackup({ database: site.database, output: bundle });
  assert.equal(made.copies, 1);
  await assert.rejects(createBackup({ database: site.database, output: bundle }), MaintenanceError);
  const manifest = JSON.parse(await readFile(join(bundle, "manifest.json"), "utf8"));
  assert.deepEqual(manifest.migrations, availableMigrations());
  assert.deepEqual(manifest.files.map((file) => file.path).sort(), ["database.sqlite", `media/copy-${copy}/0`]);

  const restored = join(site.directory, "restored", "club.sqlite");
  const result = await restoreBackup({ from: bundle, database: restored });
  assert.deepEqual(result.pending, []);
  assert.equal(await readFile(join(restored + ".hosted-books", "copy-" + copy, "0"), "utf8"), "hello world");
  await assert.rejects(restoreBackup({ from: bundle, database: restored }), /already exists/u);
  const occupied = join(site.directory, "occupied", "club.sqlite");
  await mkdir(join(occupied + ".hosted-books", "something"), { recursive: true });
  await assert.rejects(restoreBackup({ from: bundle, database: occupied }), /not empty/u);
  assert.equal(existsSync(occupied), false);
  assert.equal(inspectDatabase(restored).ready, true);
  assert.equal(inspectDatabase(restored).current, true);

  await close(site.server);
  const revived = await startServer({ port: 0, database: restored, passwords });
  t.after(() => revived.listening && close(revived));
  const again = client(revived, member.token);
  assert.equal((await again("me")).id, member.id);
  assert.equal((await again("me/journal")).entries[0].body, "Private words");
  assert.equal((await again("clubs")).length, 1);
  await client(revived)("sessions", "POST", operator, 201);

  const tamper = async (name, change) => {
    const target = join(site.directory, "backups", name);
    await createBackup({ database: restored, output: target });
    await change(target);
    const destination = join(site.directory, "tampered-" + name, "club.sqlite");
    await assert.rejects(restoreBackup({ from: target, database: destination }), MaintenanceError);
    assert.equal(existsSync(destination), false);
    assert.equal(existsSync(destination + ".hosted-books"), false);
  };
  await tamper("bytes", (target) => writeFile(join(target, "media", "copy-" + copy, "0"), "HELLO WORLD"));
  await tamper("extra", (target) => writeFile(join(target, "notes.txt"), "unexpected"));
  await tamper("link", async (target) => {
    await rm(join(target, "media", "copy-" + copy, "0"));
    await symlink(join(restored + ".hosted-books", "copy-" + copy, "0"), join(target, "media", "copy-" + copy, "0"));
  });
  const rewrite = (edit) => async (target) => {
    const path = join(target, "manifest.json");
    await writeFile(path, JSON.stringify(edit(JSON.parse(await readFile(path, "utf8")))));
  };
  await tamper("traversal", rewrite((value) => ({ ...value, files: [...value.files, { path: "../escape", bytes: 1, sha256: "0".repeat(64) }] })));
  await tamper("newer", rewrite((value) => ({ ...value, migrations: [...value.migrations, "9999_future.sql"] })));
  await tamper("version", rewrite((value) => ({ ...value, version: 2 })));
  await tamper("missing-copy", rewrite((value) => ({ ...value, files: value.files.filter((file) => file.path === "database.sqlite") })));

  const collected = openDatabase(site.database);
  collected.prepare("UPDATE hosted_copies SET manifest = ? WHERE id = ?").bind(JSON.stringify({ id: copy, title: "Evening Book", format: "audiobook",
    files: [{ index: 0, name: "a.mp3", bytes: 11, contentType: "audio/mpeg" }, { index: 1, name: "b.mp3", bytes: 5, contentType: "audio/mpeg" }] }), copy).run();
  collected.close();
  const partial = join(site.directory, "backups", "partial");
  await assert.rejects(createBackup({ database: site.database, output: partial }), MaintenanceError);
  assert.equal(existsSync(partial), false);
  assert.deepEqual((await readdir(join(site.directory, "backups"))).filter((name) => name.startsWith(".")), []);
  await symlink(join(restored + ".hosted-books", "copy-" + copy, "0"), join(site.database + ".hosted-books", "copy-" + copy, "1"));
  await assert.rejects(createBackup({ database: site.database, output: partial }), MaintenanceError);
  assert.equal(existsSync(partial), false);
  assert.equal(inspectDatabase(site.database).current, true);
});
