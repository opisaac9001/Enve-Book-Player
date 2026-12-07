#!/usr/bin/env python3
import argparse
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

state = {"requests": [], "mode": "ready", "count": 120, "names": 230, "mixed": False, "expired": []}
user = {"id": "7", "username": "fixture", "email": "", "role": "user", "permissions": [],
        "download_allowed": True, "password_change_required": False}


VOCABULARY_CAP = 1000
GROUP_CURSOR = "groups-"


def library_kind(lib):
    return "ebook" if state["mixed"] and lib == "4" else "audiobook"


# Two names carry the books; the rest exist only to push each directory past one page.
def directory(lib, facet):
    kind = library_kind(lib)
    if facet == "narrator" and kind == "ebook":
        return []
    label = "Ebook" if kind == "ebook" else "Fixture"
    booked = {"author": ["Early Author", "Beyond Preview Author"], "narrator": ["Fixture Narrator"],
              "series": ["Fixture Series"]}[facet]
    noun = {"author": "Author", "narrator": "Narrator", "series": "Series"}[facet]
    return sorted(booked + [f"{label} {noun} {i:03}" for i in range(state["names"])], key=str.lower)


def scoped_names(query, facet):
    libs = query.get("library_id") or ["3", "4"]
    media = query.get("type", [None])[0]
    names = set()
    for lib in libs:
        if media is None or media == library_kind(lib):
            names.update(directory(lib, facet))
    return sorted(names, key=str.lower)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.handle_request()

    def do_POST(self):
        self.handle_request()

    def handle_request(self):
        url = urlparse(self.path)
        query = parse_qs(url.query)
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if url.path == "/__fixture/state":
            return self.reply(state)
        if url.path == "/__fixture/mode":
            control = json.loads(body)
            state["mode"] = control["mode"]
            state["mixed"] = control.get("mixed", False)
            state["expired"] = []
            state["requests"] = []
            return self.reply({})
        if url.path == "/api/v2/catalog/query":
            payload = json.loads(body)
            query.update({key: [str(value).lower() if isinstance(value, bool) else str(value)]
                          for key, value in payload.items() if key != "groups" and value is not None})
            groups = payload.get("groups", [])
        else:
            groups = []
        state["requests"].append({"path": url.path, "query": query, "groups": groups})
        if url.path in ["/api/v2/auth/login", "/api/v2/auth/refresh"]:
            return self.reply({"access_token": "fixture-access", "refresh_token": "fixture-refresh",
                               "expires_in": 3600, "user": user})
        if url.path == "/api/v2/account/me":
            return self.reply(user)
        if url.path == "/api/v2/profiles":
            return self.reply({"items": [{"id": "fixture-profile", "name": "Fixture", "is_primary": True}],
                               "avatar_upload_enabled": False, "max_advisory_age_supported": True,
                               "require_advisory_age_supported": True})
        if url.path == "/api/v2/user/libraries":
            return self.reply({"items": [{"id": str(i), "name": f"Silo Fixture {i}", "type": "ebooks" if state["mixed"] and i == 4 else "audiobooks",
                                          "sort_order": i, "box_sets_enabled": False} for i in [3, 4]]})
        if url.path == "/api/v2/catalog/search/capabilities":
            return self.reply({"facet_value_search": True})
        if url.path == "/api/v2/catalog/audiobook-groups":
            lib = query.get("library_id", [""])[0]
            facet = query.get("group_by", [""])[0]
            cursor = query.get("cursor", [None])[0]
            if lib not in ["3", "4"] or library_kind(lib) != "audiobook" or facet not in ["author", "narrator", "series"]:
                return self.problem(422, "validation")
            if cursor is not None and not (cursor.startswith(GROUP_CURSOR) and cursor[len(GROUP_CURSOR):].isdigit()):
                return self.problem(400, "invalid_cursor")
            if state["mode"] == "names_page_failure" and cursor:
                return self.problem(503)
            prefix = query.get("q", [""])[0].lower()
            names = [name for name in directory(lib, facet) if name.lower().startswith(prefix)]
            start = int(cursor[len(GROUP_CURSOR):]) if cursor else 0
            end = min(start + min(int(query.get("limit", ["50"])[0]), 200), len(names))
            page = {"has_more": end < len(names)}
            if page["has_more"]:
                page["next_cursor"] = GROUP_CURSOR + str(end)
            return self.reply({"items": [{"name": name, "item_count": 1, "total_duration_seconds": 600,
                                          "in_progress_count": 0, "finished_count": 0, "poster_urls": []}
                                         for name in names[start:end]],
                               "page": page, "total": len(names), "total_exact": query.get("skip_total") != ["true"]})
        if url.path == "/api/v2/catalog/filters":
            return self.reply({"genres": ["Fiction", "History"], "studios": [], "networks": [], "countries": [],
                               "original_languages": ["en"], "content_ratings": [],
                               "authors": scoped_names(query, "author")[:VOCABULARY_CAP],
                               "narrators": scoped_names(query, "narrator")[:VOCABULARY_CAP],
                               "series": scoped_names(query, "series")[:VOCABULARY_CAP]})
        if url.path == "/api/v2/catalog/filters/search":
            facet = query.get("facet", [""])[0]
            search = query.get("q", [""])[0].lower()
            limit = min(int(query.get("limit", ["20"])[0]), 100)
            if facet in ["author", "narrator", "series"]:
                values = [value for value in scoped_names(query, facet) if value.lower().startswith(search)]
            else:
                values = [value for value in {"genre": ["Fiction", "History"], "original_language": ["en"]}.get(facet, [])
                          if search in value.lower()]
            return self.reply({"matches": values[:limit] if search else [], "has_more": len(values) > limit,
                               "values": [{"value": value, "count": 60} for value in values[:limit]],
                               "values_has_more": len(values) > limit})
        if url.path in ["/api/v2/catalog", "/api/v2/catalog/query"]:
            cursor = query.get("cursor", [None])[0]
            if state["mode"] == "failure" or (state["mode"] == "page_failure" and cursor):
                return self.problem(503)
            if state["mode"] == "slow":
                time.sleep(3)
            lib = query.get("library_id", ["3"])[0]
            if state["mode"] == "cursor_expired" and cursor and lib not in state["expired"]:
                state["expired"].append(lib)
                return self.problem(400, "invalid_cursor")
            media = "ebook" if state["mixed"] and lib == "4" else "audiobook"
            label = "Updated Book" if state["mode"] == "cursor_expired" else "Book"
            items = [{"content_id": f"{media}:{lib}-{i:03}", "type": media,
                      "title": f"Silo Fixture {lib} {label} {i:03}", "genres": ["Fiction"], "keywords": [],
                      "original_language": "en", "duration_seconds": 600, "status": "matched",
                      "sort_metrics": {"author": "Early Author" if i < 60 else "Beyond Preview Author",
                                       "narrator": "Fixture Narrator", "series_name": "Fixture Series",
                                       "progress_ratio": 0.4 if 60 <= i < 90 else 0},
                      "user_state": {"played": i >= 90}} for i in range(state["count"])]
            def matches(rule, item):
                field, value = rule["field"], rule["value"]
                if field == "genre":
                    return value in item["genres"]
                if field == "original_language":
                    return value == item["original_language"]
                if field == "watched":
                    return value == item["user_state"]["played"]
                if field == "in_progress":
                    return value == (item["sort_metrics"]["progress_ratio"] > 0)
                return value == item["sort_metrics"].get("series_name" if field == "series" else field)
            search = query.get("q", [""])[0].lower()
            media_filter = query.get("type", [None])[0]
            items = [x for x in items if search in x["title"].lower()
                     and (media_filter is None or x["type"] == media_filter)
                     and all(any(matches(rule, x) for rule in group["rules"]) for group in groups)]
            if cursor is not None and not cursor.isdigit():
                return self.problem(400, "invalid_cursor")
            start = int(cursor or "0")
            limit = int(query.get("limit", ["50"])[0])
            end = min(start + limit, len(items))
            page = {"has_more": end < len(items)}
            if page["has_more"]:
                page["next_cursor"] = str(end)
            return self.reply({"items": items[start:end], "page": page, "total": len(items), "total_exact": True})
        if url.path.endswith("/collections"):
            return self.reply({"items": [], "collections": [], "page": {"has_more": False}})
        if url.path.endswith("/progress") or url.path.endswith("/activity"):
            return self.reply({"items": [], "page": {"has_more": False}})
        return self.problem(404)

    def problem(self, status, identifier="fixture"):
        self.reply({"type": "https://siloserver.org/docs/api/v2/problems/" + identifier,
                    "title": "Fixture unavailable", "status": status, "detail": "Fixture failure"}, status)

    def reply(self, value, status=200):
        data = json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json" if status == 200 else "application/problem+json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except BrokenPipeError:
            pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=57881)
    parser.add_argument("--books-per-library", type=int, default=120)
    parser.add_argument("--names-per-directory", type=int, default=230)
    args = parser.parse_args()
    state["count"] = args.books_per_library
    state["names"] = args.names_per_directory
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()
