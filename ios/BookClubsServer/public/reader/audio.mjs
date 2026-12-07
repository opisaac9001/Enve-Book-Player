// Audiobook player on Audiobookshelf's model; tracks stream from this origin with the session cookie.

import { ReaderError } from "./archive.mjs";
import { button, clock, node, select } from "./dom.mjs";
import * as Timeline from "./timeline.mjs";

const rates = [0.5, 0.75, 1, 1.1, 1.2, 1.25, 1.5, 1.75, 2, 2.5, 3];
const jump = 10;

function measure(url, signal) {
  return new Promise((resolve) => {
    const element = new Audio();
    const finish = (value) => {
      clearTimeout(timer);
      element.removeAttribute("src");
      element.load();
      resolve(value);
    };
    const timer = setTimeout(() => finish(null), 20_000);
    signal.addEventListener("abort", () => finish(null), { once: true });
    element.addEventListener("loadedmetadata", () => finish(Number.isFinite(element.duration) && element.duration > 0 ? element.duration : null), { once: true });
    element.addEventListener("error", () => finish(null), { once: true });
    element.preload = "metadata";
    element.src = url;
  });
}

// files: [{ index, name, contentType, url }] in manifest order. `start` is { index, seconds } or null.
export function openAudioView({ files, timing, title, stage, settings, saveSettings, start, onPlace }) {
  const audio = new Audio();
  if (!files.some(({ contentType }) => audio.canPlayType(contentType))) {
    throw new ReaderError("This browser cannot play this audiobook's format. Download the files to listen in another app.");
  }
  audio.preload = "metadata";
  const measuring = new AbortController();
  let timeline = Timeline.providerTimeline(files, timing);
  let current = Math.max(0, files.findIndex(({ index }) => index === start?.index));
  let pendingSeek = start && files[current].index === start.index ? start.seconds : 0;
  let sleep = { mode: "off", until: 0 };
  let listened = 0;
  let synced = false;
  let lastTick = 0;
  let shownChapter = null;

  const part = node("p", { class: "quiet", "aria-live": "polite" }, "");
  const note = node("p", { class: "quiet" }, "");
  const toggle = button("Play", () => (audio.paused ? audio.play() : audio.pause()), { class: "primary" });
  const seek = node("input", { type: "range", min: 0, max: 0, step: 1, value: 0 });
  const elapsed = node("span", {}, clock(0));
  const remaining = node("span", {}, clock(NaN));
  const sleepNote = node("p", { class: "quiet", role: "status" }, "");
  const list = node("ol", { class: "tracks" });
  const options = node("div", { class: "options" });
  const transport = node("div", { class: "transport" });

  const trackTime = () => (audio.readyState ? audio.currentTime : pendingSeek) || 0;
  const bookTime = () => (timeline ? Timeline.bookTime(timeline, current, trackTime()) : null);
  const chapterAt = (time) => (timeline ? Timeline.chapterAt(timeline, time) : null);
  const byChapter = () => settings.audioBar === "chapter" && Boolean(chapterAt(bookTime()));
  // The bar spans the chapter, the book, or only this part while the timeline is unknown.
  const scale = () => {
    const time = bookTime();
    const chapter = chapterAt(time);
    if (byChapter()) return { name: "this chapter", at: time - chapter.start, length: chapter.end - chapter.start, base: chapter.start };
    if (timeline) return { name: "the book", at: time, length: timeline.duration, base: 0 };
    return { name: "this part", at: trackTime(), length: audio.duration, base: null };
  };

  const report = (immediate = false) => {
    listened = 0;
    synced = true;
    const time = bookTime();
    onPlace({ kind: "audio", fileIndex: files[current].index, audioSeconds: Math.max(0, trackTime()),
      fraction: timeline ? Timeline.fraction(timeline, time) : null,
      label: chapterAt(time)?.title ?? (files.length > 1 ? `Part ${current + 1} of ${files.length}` : "") }, immediate);
  };

  function load(position, seconds, play) {
    current = position;
    pendingSeek = seconds;
    audio.src = files[position].url;
    audio.playbackRate = settings.rate;
    paint();
    return play ? audio.play() : undefined;
  }

  function seekBook(time) {
    const { position, seconds } = Timeline.trackAt(timeline, time);
    if (position !== current) return load(position, seconds, !audio.paused);
    audio.currentTime = seconds;
    return undefined;
  }
  const seekTo = (value) => {
    const { base } = scale();
    if (base == null) audio.currentTime = value;
    else seekBook(base + value);
    report(true);
  };
  const skip = (seconds) => {
    if (timeline) seekBook(bookTime() + seconds);
    else audio.currentTime = Math.min(audio.duration || Infinity, Math.max(0, audio.currentTime + seconds));
    report(true);
  };
  // Without a timeline only parts can be stepped through, with the same three-second rule.
  const previous = () => {
    if (!timeline) return load(trackTime() <= 3 && current > 0 ? current - 1 : current, 0, !audio.paused);
    const result = seekBook(Timeline.previousStop(timeline, bookTime()));
    report(true);
    return result;
  };
  const next = () => {
    if (!timeline) return current + 1 < files.length ? load(current + 1, 0, !audio.paused) : undefined;
    const stop = Timeline.nextStop(timeline, bookTime());
    if (stop == null) return undefined;
    const result = seekBook(stop);
    report(true);
    return result;
  };

  const setSleep = (mode) => {
    const chapter = chapterAt(bookTime());
    sleep = { mode, until: /^\d+$/u.test(mode) ? Date.now() + Number(mode) * 60_000 : 0, chapterEnd: mode === "chapter" ? chapter?.end ?? null : null };
    sleepNote.textContent = mode === "off" ? "" : mode === "chapter" ? "Playback will pause at the end of this chapter." :
      mode === "part" ? "Playback will pause at the end of this part." : `Playback will pause in ${mode} minutes.`;
  };
  const fallAsleep = (message) => {
    audio.pause();
    setSleep("off");
    paintOptions();
    sleepNote.textContent = message;
  };

  function paintOptions() {
    const chapters = Boolean(timeline?.chapters.length);
    options.replaceChildren(...[
      select("Speed", rates.map((rate) => [rate, rate + "×"]), settings.rate, (value) => {
        settings.rate = Number(value);
        audio.playbackRate = settings.rate;
        saveSettings();
        paintTime();
      }),
      select("Sleep timer", [["off", "Off"], ["5", "5 minutes"], ["15", "15 minutes"], ["30", "30 minutes"], ["45", "45 minutes"], ["60", "1 hour"],
        chapters ? ["chapter", "End of this chapter"] : ["part", "End of this part"]], sleep.mode, setSleep),
      chapters && select("Progress bar shows", [["book", "The whole book"], ["chapter", "The current chapter"]], settings.audioBar, (value) => {
        settings.audioBar = value;
        saveSettings();
        paintTime();
      }),
    ].filter(Boolean));
  }

  function paintTime() {
    const { name, at, length } = scale();
    seek.max = String(Math.floor(length) || 0);
    seek.setAttribute("aria-label", "Position in " + name);
    if (!seek.matches(":active")) seek.value = String(Math.floor(at));
    seek.setAttribute("aria-valuetext", `${clock(at)} of ${clock(length)}`);
    elapsed.textContent = clock(at);
    // Remaining time is shown at the chosen speed, as Audiobookshelf does.
    remaining.textContent = "−" + clock((length - at) / audio.playbackRate);
  }

  // Controls are built once per timeline and then only relabelled, so keyboard focus survives a chapter change.
  const back = button("⏮", () => previous());
  const forward = button("⏭", () => next());
  transport.append(back, button("↺ " + jump, () => skip(-jump), { "aria-label": `Back ${jump} seconds` }), toggle,
    button(jump + " ↻", () => skip(jump), { "aria-label": `Forward ${jump} seconds` }), forward);
  let listedFor;
  let rows = [];

  function paint() {
    const chapter = chapterAt(bookTime());
    shownChapter = chapter;
    const chapters = timeline?.chapters ?? [];
    const where = files.length > 1 ? `Part ${current + 1} of ${files.length}` : "";
    part.textContent = [chapter?.title, where || (!chapter && files[current].name)].filter(Boolean).join(" · ");
    note.textContent = timeline || files.length === 1 ? "" :
      "Progress through the whole book appears once every part's length is known. Your place in this part is exact.";
    back.hidden = forward.hidden = !(chapters.length > 1 || files.length > 1);
    back.setAttribute("aria-label", chapters.length ? "Previous chapter" : "Previous part");
    forward.setAttribute("aria-label", chapters.length ? "Next chapter" : "Next part");
    if (listedFor !== timeline) {
      listedFor = timeline;
      rows = chapters.length ? chapters.map((entry) => ({ active: () => shownChapter === entry,
        control: button([entry.title, node("span", { class: "quiet" }, " " + clock(entry.start))], () => {
          const result = seekBook(entry.start);
          report(true);
          return result;
        }) })) : files.length > 1 ? files.map((file, position) => ({ active: () => current === position,
        control: button([`${position + 1}. ${file.name}`, timeline && node("span", { class: "quiet" }, " " + clock(timeline.durations[position]))],
          () => load(position, 0, true)) })) : [];
      list.replaceChildren(...rows.map(({ control }) => node("li", {}, control)));
    }
    for (const { control, active } of rows) {
      if (active()) control.setAttribute("aria-current", "true");
      else control.removeAttribute("aria-current");
    }
    if ("mediaSession" in navigator) navigator.mediaSession.metadata = new MediaMetadata({ title: chapter?.title || title, album: title, artist: where });
    paintTime();
  }

  audio.addEventListener("loadedmetadata", () => {
    // A place saved at the very end of a part resumes there, not at its start.
    if (pendingSeek > 0) audio.currentTime = Number.isFinite(audio.duration) ? Math.min(pendingSeek, audio.duration) : pendingSeek;
    pendingSeek = 0;
    if (!timeline && files.length === 1 && Number.isFinite(audio.duration) && audio.duration > 0) timeline = Timeline.measuredTimeline([audio.duration]);
    paint();
  });
  audio.addEventListener("timeupdate", () => {
    const now = Date.now();
    if (!audio.paused) listened += Math.min(1, Math.max(0, (now - lastTick) / 1000));
    lastTick = now;
    const time = bookTime();
    if (chapterAt(time) !== shownChapter) paint();
    else paintTime();
    if ((sleep.until && now >= sleep.until) || (sleep.chapterEnd != null && time >= sleep.chapterEnd)) fallAsleep("The sleep timer paused playback.");
    // Audiobookshelf's cadence: first sync after 20 seconds of listening, then every 10.
    else if (listened >= (synced ? 10 : 20)) report();
  });
  audio.addEventListener("play", () => {
    toggle.textContent = "Pause";
    lastTick = Date.now();
  });
  audio.addEventListener("pause", () => {
    toggle.textContent = "Play";
    report(true);
  });
  audio.addEventListener("ended", () => {
    const last = current + 1 >= files.length;
    if (sleep.mode === "part") {
      fallAsleep("The sleep timer paused playback at the end of the part.");
      if (!last) load(current + 1, 0, false);
    } else if (!last) {
      Promise.resolve(load(current + 1, 0, true)).catch(() => {});
    }
    report(true);
  });
  audio.addEventListener("error", () => {
    part.textContent = audio.error?.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED ?
      "This part could not be loaded, or this browser cannot play its format. The download links still work." :
      "Playback stopped because this part could not be read. Check your connection and press Play.";
  });
  seek.addEventListener("input", () => { elapsed.textContent = clock(Number(seek.value)); });
  seek.addEventListener("change", () => seekTo(Number(seek.value)));

  if ("mediaSession" in navigator) {
    const actions = { play: () => audio.play(), pause: () => audio.pause(), seekbackward: () => skip(-jump), seekforward: () => skip(jump),
      previoustrack: previous, nexttrack: next,
      seekto: ({ seekTime }) => { audio.currentTime = seekTime; report(true); } };
    for (const [action, handler] of Object.entries(actions)) {
      try { navigator.mediaSession.setActionHandler(action, handler); } catch { /* not every browser offers every action */ }
    }
  }

  stage.replaceChildren(node("div", { class: "player" }, node("section", { class: "player-card", "aria-label": "Audiobook player" },
    node("h2", {}, title), part,
    node("div", { class: "seek" }, seek, node("div", { class: "times" }, elapsed, remaining)),
    transport, note, options, sleepNote, list)));
  paintOptions();
  load(current, pendingSeek, false);

  // A multi-part book without provider timing gets a timeline only if every part's length can be read.
  if (!timeline && files.length > 1) {
    (async () => {
      const durations = [];
      for (const file of files) {
        const duration = await measure(file.url, measuring.signal);
        if (duration == null) return;
        durations.push(duration);
      }
      timeline = Timeline.measuredTimeline(durations);
      paintOptions();
      paint();
      report();
    })();
  }

  return {
    footer: null,
    contents: () => [],
    display: () => [],
    restyle() {},
    key(event) {
      if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey) return false;
      if (event.key === " " || event.key === "k") toggle.click();
      else if (event.key === "ArrowLeft") skip(-jump);
      else if (event.key === "ArrowRight") skip(jump);
      else return false;
      event.preventDefault();
      return true;
    },
    destroy() {
      measuring.abort();
      audio.pause();
      audio.removeAttribute("src");
      audio.load();
    },
  };
}
