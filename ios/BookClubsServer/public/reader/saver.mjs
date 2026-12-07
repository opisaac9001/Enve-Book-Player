// Saves the newest place, one write at a time. Transient failures retry with a growing delay; refusals stop saving.

const spacing = 10_000;
const refusal = (error) => error.status === 401 || error.status === 403 || error.status === 404 || error.code === "copy_changed";

// write(fields, keepalive) and remove() talk to the server; refused(error) and troubled() tell the reader what happened.
export function createSaver({ write, remove, refused, troubled }) {
  const writes = new Set();
  let latest = null;
  let holding = false;
  let stopped = false;
  let timer = null;
  let notBefore = 0;
  let failures = 0;

  const schedule = (delay) => {
    if (writes.size || holding) return;
    clearTimeout(timer);
    timer = setTimeout(() => flush(), Math.max(0, delay));
  };

  async function attempt(fields, keepalive) {
    try {
      await write(fields, keepalive);
      failures = 0;
    } catch (error) {
      if (refusal(error)) {
        stop();
        refused(error);
        return;
      }
      // A place the server calls invalid is not sent again; other failures are, unless a newer place waits or a forget is under way.
      if (error.status !== 400 && !holding) latest ??= fields;
      if (!failures++) troubled();
    }
  }

  // `leaving` (page hidden or closing) sends the newest place at once, even past a write in flight; the server orders them by observedAt.
  function flush(leaving = false) {
    clearTimeout(timer);
    timer = null;
    const fields = latest;
    if (!fields || stopped || holding || (writes.size && !leaving)) return;
    latest = null;
    const pending = attempt(fields, leaving).finally(() => {
      writes.delete(pending);
      notBefore = Date.now() + (failures ? Math.min(60_000, 5_000 * 2 ** (failures - 1)) : spacing);
      if (latest && !stopped) schedule(notBefore - Date.now());
    });
    writes.add(pending);
  }

  function stop() {
    stopped = true;
    latest = null;
    clearTimeout(timer);
    timer = null;
  }

  return {
    flush,
    stop,
    queue(fields, immediate = false) {
      if (stopped) return;
      latest = fields;
      schedule(immediate && !failures ? 0 : notBefore - Date.now());
    },
    // Waits for every write in flight so none can land after the delete, and drops whatever was observed before the delete finished.
    async forget() {
      holding = true;
      clearTimeout(timer);
      timer = null;
      latest = null;
      try {
        await Promise.all(writes);
        await remove();
      } finally {
        latest = null;
        holding = false;
      }
    },
  };
}
