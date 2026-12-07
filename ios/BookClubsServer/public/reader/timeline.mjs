// Whole-book audio timeline in Audiobookshelf's terms: each track has a start offset, chapters are start/end times.

// Exact timing from the manifest (audio-metadata-contract.txt), or null when it is absent or does not match the files.
export function providerTimeline(files, timing) {
  if (!timing || !Array.isArray(timing.tracks) || timing.tracks.length !== files.length || !(timing.duration > 0)) return null;
  const matches = timing.tracks.every((track, position) => track.index === files[position].index &&
    Number.isFinite(track.start) && track.start >= 0 && Number.isFinite(track.duration) && track.duration > 0);
  if (!matches) return null;
  const chapters = (Array.isArray(timing.chapters) ? timing.chapters : []).map(({ start, end, title }, position) => ({
    start: Math.max(0, start), end: Math.min(timing.duration, end),
    title: typeof title === "string" && title.trim() ? title.trim() : "Chapter " + (position + 1),
  })).filter(({ start, end }) => Number.isFinite(start) && Number.isFinite(end) && end > start);
  return { duration: timing.duration, starts: timing.tracks.map(({ start }) => start), durations: timing.tracks.map(({ duration }) => duration), chapters };
}

export function measuredTimeline(durations) {
  let total = 0;
  const starts = durations.map((duration) => (total += duration) - duration);
  return { duration: total, starts, durations, chapters: [] };
}

export const bookTime = (timeline, position, seconds) => timeline.starts[position] + seconds;
export const fraction = (timeline, time) => Math.min(1, Math.max(0, time / timeline.duration));

// The track holding a whole-book time: the last one that starts at or before it.
export function trackAt(timeline, time) {
  const target = Math.min(timeline.duration, Math.max(0, time));
  const position = Math.max(0, timeline.starts.findLastIndex((start) => start <= target));
  return { position, seconds: Math.min(target - timeline.starts[position], timeline.durations[position]) };
}

// Audiobookshelf's rule: the first chapter with start <= t < end.
export const chapterAt = (timeline, time) => timeline.chapters.find(({ start, end }) => start <= time && time < end) ?? null;

// Back: restart the current chapter, or go to the one before within its first three seconds. Parts stand in when there are no chapters.
export function previousStop(timeline, time) {
  if (timeline.chapters.length) {
    const at = timeline.chapters.indexOf(chapterAt(timeline, time));
    if (at <= 0) return 0;
    return time - timeline.chapters[at].start <= 3 ? timeline.chapters[at - 1].start : timeline.chapters[at].start;
  }
  const at = Math.max(0, timeline.starts.findLastIndex((start) => start <= time));
  return time - timeline.starts[at] <= 3 && at > 0 ? timeline.starts[at - 1] : timeline.starts[at];
}

// Forward: the start of the chapter after the current one (the first chapter counts as current in a gap), or of the next part.
export function nextStop(timeline, time) {
  if (timeline.chapters.length) {
    const at = Math.max(0, timeline.chapters.indexOf(chapterAt(timeline, time)));
    return timeline.chapters[at + 1]?.start ?? null;
  }
  return timeline.starts.find((start) => start > time) ?? null;
}
