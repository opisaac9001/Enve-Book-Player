import { browserZone } from "/planning.mjs";

const monthNames = Array.from({ length: 12 }, (_, index) => new Intl.DateTimeFormat(undefined, { month: "long" }).format(new Date(2024, index, 1)));

function entryDay(value) {
  const [year, month, day] = value.split("-").map(Number);
  return new Intl.DateTimeFormat(undefined, { dateStyle: "long" }).format(new Date(year, month - 1, day));
}

export function createJournal(ui) {
  const { api, node, title, quiet, panel, line, list, badge, input, area, choices, button, form, draftForm, drafts, isDirty, toast, render,
    count, day, emptyState, cover, bookPicker, has } = ui;
  const thisYear = () => new Date().getFullYear();
  let tab = "entries";
  let year = "";
  let page;
  let editing;
  let editBook;
  let sharing;
  let newBook;
  let newRead;
  let bookFilter;
  let reviewYear = thisYear();

  function reset() {
    tab = "entries";
    year = "";
    page = undefined;
    editing = undefined;
    editBook = undefined;
    sharing = undefined;
    newBook = undefined;
    newRead = undefined;
    bookFilter = undefined;
    reviewYear = thisYear();
  }

  // The typed draft is kept, but its club read follows the place the writer just came from.
  function retargetDraft(read) {
    const saved = drafts.get("journal:new");
    if (saved) drafts.set("journal:new", { ...saved, readID: read?.id ?? "" });
    newRead = read;
  }

  function startEntry({ book, read } = {}) {
    tab = "entries";
    page = undefined;
    bookFilter = undefined;
    newBook = book;
    retargetDraft(read);
  }

  function showBook(book) {
    tab = "entries";
    page = undefined;
    year = "";
    bookFilter = book;
    newBook = book;
    retargetDraft(undefined);
  }

  function readOptions(selected) {
    const current = ui.clubs().filter(({ currentReadID }) => currentReadID).map((club) => [club.currentReadID, club.currentTitle + " · " + club.name]);
    const extra = selected && !current.some(([id]) => id === selected.id) ? [[selected.id, selected.title + " · " + selected.clubName]] : [];
    return [["", "Not tied to a club read"], ...extra, ...current];
  }

  function entryFields(entry, read) {
    return [
      node("div", { class: "pair" }, input("Date", "entryDate", { type: "date", required: true, value: entry?.entryDate ?? ui.dateInputValue(Date.now()), min: "1970-01-01" }),
        input("Title (optional)", "title", { value: entry?.title ?? "", maxlength: 120 })),
      area("Your thoughts", "body", entry?.body ?? "", { maxlength: 5000, placeholder: "What stayed with you today?" }),
      area("A quote worth keeping (optional)", "quote", entry?.quote ?? "", { maxlength: 2000, class: "short" }),
      node("div", { class: "pair" }, input("Where the quote appears (optional)", "quoteLocation", { value: entry?.quoteLocation ?? "", maxlength: 80, placeholder: "Chapter 4, page 112" }),
        choices("Club read", "readID", readOptions(read), read?.id ?? "")),
      input("Mark as a favorite", "isFavorite", { type: "checkbox", checked: entry?.isFavorite }),
    ];
  }

  function entryBody(data, book, entry) {
    const text = (name) => data.get(name).trim() || null;
    const body = { entryDate: data.get("entryDate"), title: text("title"), body: text("body"), quote: text("quote"), quoteLocation: text("quoteLocation"),
      isFavorite: Boolean(data.get("isFavorite")), bookID: book?.id ?? null, readID: data.get("readID") || null };
    if (!body.body && !body.quote) throw new Error("Write a thought or save a quote.");
    // An entry keeps a read the author can no longer see; an untouched select must not erase it.
    if (entry && body.readID === (entry.read?.id ?? null)) delete body.readID;
    return body;
  }

  function composer() {
    const attached = node("p", { class: "quiet", "aria-live": "polite" }, newBook ? "About: " + newBook.title : "");
    return node("section", { class: "composer" }, node("h2", {}, "New entry"),
      draftForm("journal:new", "Save to my journal", async (data) => {
        await api("me/journal", "POST", entryBody(data, newBook));
        newBook = bookFilter;
        newRead = undefined;
        page = undefined;
        toast("Saved to your private journal.");
        await render();
      }, entryFields(null, newRead), attached),
      has("books") && bookPicker(newBook, (book) => { newBook = book; attached.textContent = book ? "About: " + book.title : ""; }, { summary: "Attach the book this is about" }));
  }

  function shareForm(key, text, book, cancel) {
    const audiences = [["", "Choose who can see it"], ["followers", "People who follow me"], ["instance", "Everyone on this instance"],
      ...(ui.clubs().length ? [["club", "One of my clubs"]] : []), ["private", "Only me, as a post"]];
    const audienceField = choices("Who can see the post", "audience", audiences, "", { required: true });
    const clubField = ui.clubs().length > 0 && choices("Club", "clubID", ui.clubs().map(({ id, name }) => [id, name]), ui.clubs()[0].id);
    const sync = () => { if (clubField) clubField.hidden = audienceField.querySelector("select").value !== "club"; };
    audienceField.addEventListener("change", sync);
    sync();
    return node("div", { class: "share" }, node("h4", {}, "Share as a post"),
      quiet("This publishes a separate post with the words below. Your journal stays private, and editing or deleting the entry later does not change the post."),
      draftForm(key, "Publish post", async (data) => {
        await api("social/posts", "POST", { kind: book && data.get("recommend") ? "recommendation" : "update", body: data.get("body"), audience: data.get("audience"),
          ...(data.get("audience") === "club" ? { clubID: data.get("clubID") } : {}), ...(book ? { bookID: book.id } : {}), isSpoiler: Boolean(data.get("spoiler")) });
        sharing = undefined;
        toast("Shared as a post.");
        await render();
      }, area("Words to share", "body", text.slice(0, 3000), { required: true, maxlength: 3000 }),
      node("div", { class: "controls" }, audienceField, clubField),
      book && input("Post it as a recommendation of " + book.title, "recommend", { type: "checkbox" }),
      input("Hide behind a spoiler warning", "spoiler", { type: "checkbox" }),
      button("Cancel", () => { sharing = undefined; drafts.delete(key); return cancel(); })));
  }

  const shareText = (entry) => [entry.quote && "“" + entry.quote + "”" + (entry.quoteLocation ? " (" + entry.quoteLocation + ")" : ""), entry.body].filter(Boolean).join("\n\n");

  function entryCard(entry) {
    const path = "me/journal/" + entry.id;
    const editKey = "journal:edit:" + entry.id;
    const editor = editing === entry.id && [draftForm(editKey, "Save changes", async (data) => {
      await api(path, "PATCH", entryBody(data, editBook, entry));
      editing = undefined;
      toast("Entry saved.");
      await render();
    }, entryFields(entry, entry.read), button("Cancel", () => { editing = undefined; drafts.delete(editKey); return render(); })),
    has("books") && bookPicker(editBook, (book) => { editBook = book; }, { summary: "Attach the book this is about" })];
    return node("article", { class: "card entry" },
      node("header", {}, node("div", {}, node("time", { class: "eyebrow", datetime: entry.entryDate }, entryDay(entry.entryDate)), entry.title && node("h3", {}, entry.title)),
        button(entry.isFavorite ? "★ Favorite" : "☆ Favorite", async () => {
          await api(path, "PATCH", { isFavorite: !entry.isFavorite });
          await render();
        }, { "aria-pressed": String(entry.isFavorite), "aria-label": "Favorite" + (entry.title ? ": " + entry.title : " entry from " + entryDay(entry.entryDate)) })),
      editor || [entry.body && node("p", { class: "body pre" }, entry.body),
        entry.quote && node("figure", { class: "quote" }, node("blockquote", { class: "pre" }, entry.quote), entry.quoteLocation && node("figcaption", {}, entry.quoteLocation)),
        entry.book && node("div", { class: "attached" }, cover(entry.book, { open: () => ui.openBook(entry.book.pageID) }),
          node("div", {}, node("strong", {}, entry.book.title), entry.book.author && quiet(entry.book.author))),
        entry.read && line(badge("Club read"), button(entry.read.title + " · " + entry.read.clubName, () => ui.openClubRead(entry.read.clubID, entry.read.id), { class: "link" }))],
      !editor && node("div", { class: "actions" },
        button("Edit", () => { editing = entry.id; editBook = entry.book ?? undefined; sharing = undefined; return render(); }),
        has("social-feed") && sharing !== entry.id && button("Share…", () => { sharing = entry.id; editing = undefined; return render(); }),
        button("Delete", async () => {
          if (!confirm("Delete this journal entry? This cannot be undone.")) return;
          await api(path, "DELETE");
          await render();
        }, { class: "danger" })),
      sharing === entry.id && has("social-feed") && shareForm("journal:share:" + entry.id, shareText(entry), entry.book, render));
  }

  const yearChoices = (extra = []) => [...new Set([thisYear() + 1, ...Array.from({ length: 12 }, (_, index) => thisYear() - index), ...extra])].sort((a, b) => b - a);

  async function entries(favorites) {
    const params = new URLSearchParams();
    if (year) params.set("year", year);
    if (bookFilter) params.set("bookID", bookFilter.id);
    if (favorites) params.set("favorites", "true");
    if (page) params.set("before", page);
    const data = await api("me/journal" + (params.size ? "?" + params : ""));
    const years = choices("Year", "year", [["", "Every year"], ...yearChoices().filter((value) => value <= thisYear()).map((value) => [value, String(value)])], year, { class: "inline" });
    years.querySelector("select").addEventListener("change", (event) => { year = event.target.value; page = undefined; ui.perform(event.target, render); });
    const filtered = Boolean(year || bookFilter || favorites);
    return [
      node("div", { class: "toolbar" }, line(years, bookFilter && [badge("About " + bookFilter.title), button("Show every book", () => { bookFilter = undefined; page = undefined; return render(); })]),
        node("a", { class: "copy-download", href: "/v1/me/journal/export", download: "journal.json" }, "Export my journal")),
      data.entries.length ? node("ul", { class: "feed" }, data.entries.map((entry) => node("li", {}, entryCard(entry)))) :
        filtered ? emptyState("🔖", favorites ? "No favorites here yet" : "No entries match", favorites ? "Mark an entry as a favorite to keep it close." : "Try another year or clear the book filter.") :
          emptyState("🪶", "Your journal is empty", "Write the first entry above. No other member, host or administrator can open it here."),
      line(page && button("Newest entries", () => { page = undefined; return render(); }), data.before && button("Older entries", () => { page = data.before; return render(); })),
    ];
  }

  async function review() {
    const [data, goalList] = await Promise.all([api("me/year-review/" + reviewYear + "?" + new URLSearchParams({ timeZone: browserZone() })),
      has("reading-goals") ? api("me/goals") : { goals: [] }]);
    const years = choices("Year", "year", yearChoices(goalList.goals.map((goal) => goal.year)).map((value) => [value, String(value)]), reviewYear, { class: "inline" });
    years.querySelector("select").addEventListener("change", (event) => { reviewYear = Number(event.target.value); sharing = undefined; ui.perform(event.target, render); });
    const target = data.goal?.targetBooks;
    const finished = data.finished.count;
    const goalPanel = has("reading-goals") && panel(title("Reading goal for " + reviewYear),
      target ? [node("p", { class: "figure" }, finished + " of " + target), node("progress", { value: Math.min(finished, target), max: target, "aria-label": finished + " of " + target + " books finished" }),
        quiet(finished >= target ? "Goal reached." : count(target - finished, "book") + " to go.")] :
        quiet("No goal for this year. Goals stay in your private journal; no member or administrator is shown whether you meet them."),
      form(target ? "Change goal" : "Set goal", async (fields) => {
        await api("me/goals/" + reviewYear, "PUT", { targetBooks: Number(fields.get("target")) });
        toast("Goal saved.");
        await render();
      }, input("Books to finish in " + reviewYear, "target", { type: "number", min: 1, max: 1000, required: true, value: target ?? "" })),
      target && button("Remove goal", async () => {
        await api("me/goals/" + reviewYear, "DELETE");
        await render();
      }, { class: "danger" }),
      quiet("A book counts when your shelf marks it Finished with a finish date in " + reviewYear + "."));
    const stat = (value, text) => node("div", { class: "stat" }, node("strong", {}, String(value)), node("span", {}, text));
    const stats = panel(title("The year in numbers"), node("div", { class: "stats" }, stat(finished, finished === 1 ? "book finished" : "books finished"),
      stat(data.journal.entries, data.journal.entries === 1 ? "journal entry" : "journal entries"), stat(data.journal.quotes, data.journal.quotes === 1 ? "quote saved" : "quotes saved"),
      stat(data.journal.favorites, data.journal.favorites === 1 ? "favorite" : "favorites"), stat(data.journal.books, data.journal.books === 1 ? "book written about" : "books written about")));
    const busiest = Math.max(1, ...data.months.map((month) => Math.max(month.finished, month.entries)));
    const months = panel(title("Month by month"), node("div", { class: "scroll", tabindex: "0", role: "region", "aria-label": "Month by month" },
      node("table", { class: "months" }, node("thead", {}, node("tr", {}, node("th", { scope: "col" }, "Month"), node("th", { scope: "col" }, "Books finished"), node("th", { scope: "col" }, "Journal entries"))),
        node("tbody", {}, data.months.map((month) => node("tr", {}, node("th", { scope: "row" }, monthNames[month.month - 1]),
          node("td", {}, node("meter", { min: 0, max: busiest, value: month.finished, "aria-hidden": "true" }), " " + month.finished),
          node("td", {}, node("meter", { min: 0, max: busiest, value: month.entries, "aria-hidden": "true" }), " " + month.entries)))))));
    const books = panel(title("Finished in " + reviewYear), data.finished.books.length ? list(data.finished.books.map(({ book, finishedAt }) =>
      ui.bookRow(book, quiet("Finished " + day(finishedAt))))) : quiet("Nothing marked finished this year yet. Set a book’s shelf status to Finished from its page."),
      data.finished.count > data.finished.books.length && quiet("Showing the first " + data.finished.books.length + "."));
    const quotes = panel(title("Quotes you kept"), data.favoriteQuotes.length ? list(data.favoriteQuotes.map((entry) => node("figure", { class: "quote" },
      node("blockquote", { class: "pre" }, entry.quote),
      node("figcaption", {}, [entry.quoteLocation, entry.book?.title, entryDay(entry.entryDate)].filter(Boolean).join(" · "))))) :
      quiet("Quotes saved in your journal this year appear here, favorites first."));
    const summary = "My " + reviewYear + " in books: " + count(finished, "book") + " finished" + (target ? " of a goal of " + target : "") + ", " +
      count(data.journal.entries, "journal entry", "journal entries") + " and " + count(data.journal.quotes, "quote") + " saved.";
    const share = has("social-feed") && panel(title("Share your year"),
      sharing === "review" ? shareForm("journal:share:review:" + reviewYear, summary, null, render) :
        [quiet("Nothing on this page is shown to other members or administrators. If you want to share a summary, you write and publish it yourself."),
          button("Write a post about my year…", () => { sharing = "review"; return render(); })]);
    return [node("div", { class: "toolbar" }, years, quiet("Months follow your time zone, " + browserZone().replaceAll("_", " ") + ".")),
      goalPanel ? node("div", { class: "pair" }, goalPanel, stats) : stats, months, node("div", { class: "pair" }, books, quotes), share];
  }

  async function screen() {
    const tabs = [["entries", "Entries"], ["favorites", "Favorites"], has("year-review") && ["review", "Year in review"]].filter(Boolean);
    if (!tabs.some(([key]) => key === tab)) tab = "entries";
    const nav = node("nav", { class: "filters", "aria-label": "Journal sections" }, tabs.map(([key, text]) =>
      button(text, () => { tab = key; page = undefined; editing = undefined; sharing = undefined; return render(); }, { "aria-current": tab === key ? "page" : undefined })));
    const body = tab === "review" ? await review() : [tab === "entries" && node("details", { class: "compose", open: Boolean(newBook || newRead) || isDirty("journal:new") || undefined },
      node("summary", {}, "Write a new entry"), composer()), await entries(tab === "favorites")];
    return node("div", { class: "stack" },
      node("header", {}, node("span", { class: "eyebrow" }, "Journal"), node("h1", {}, "Your reading journal"),
        quiet("Private to you on this website and its API: club hosts and administrators cannot open it, and nothing is shared unless you publish a post yourself. Whoever operates the server can still read its database and backups.")),
      nav, body);
  }

  return { reset, screen, startEntry, showBook };
}
