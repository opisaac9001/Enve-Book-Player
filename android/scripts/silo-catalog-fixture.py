#!/usr/bin/env python3
import argparse
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

state = {"requests": [], "mode": "ready", "count": 120, "mixed": False, "expired": []}
user = {"id": "7", "username": "fixture", "email": "", "role": "user", "permissions": [],
        "download_allowed": True, "password_change_required": False}


def library_media(lib):
    return "ebook" if state["mixed"] and lib == "4" else "audiobook"


def library_items(lib):
    media = library_media(lib)
    label = "Updated Book" if state["mode"] == "cursor_expired" else "Book"
    count = state["count"]
    items = []
    for i in range(count):
        authors = ["Early Author" if i < 60 else "Beyond Preview Author",
                   f"Fixture Author {i:03}", f"Fixture Author {i + count:03}"]
        items.append({"content_id": f"{media}:{lib}-{i:03}", "type": media,
                      "title": f"Silo Fixture {lib} {label} {i:03}", "genres": ["Fiction"], "keywords": [],
                      "original_language": "en", "duration_seconds": 600, "status": "matched",
                      "sort_metrics": {"author": ", ".join(authors), "narrator": "Fixture Narrator",
                                       "series_name": "Fixture Series" if i < 60 else f"Fixture Series {i:03}",
                                       "progress_ratio": 0.4 if 60 <= i < 90 else 0},
                      "user_state": {"played": i >= 90}})
    return items


def item_names(item, field):
    metrics = item["sort_metrics"]
    if field == "author":
        return metrics["author"].split(", ")
    if field == "narrator":
        return [metrics["narrator"]] if item["type"] == "audiobook" else []
    return [metrics["series_name"]]


def library_names(lib, media, field):
    counts = {}
    if lib in ["3", "4"] and media in [None, library_media(lib)]:
        for item in library_items(lib):
            for name in item_names(item, field):
                counts[name] = counts.get(name, 0) + 1
    return sorted(counts.items(), key=lambda entry: entry[0].lower())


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
        if url.path == "/api/v2/catalog/filters":
            libs = query.get("library_id", ["3", "4"])
            media = query.get("type", [None])[0]
            names = {field: sorted({name for lib in libs for name, _ in library_names(lib, media, field)},
                                   key=str.lower)[:1000] for field in ["author", "narrator", "series"]}
            return self.reply({"authors": names["author"], "narrators": names["narrator"], "series": names["series"]})
        if url.path == "/api/v2/catalog/filters/search":
            facet = query.get("facet", [""])[0]
            search = query.get("q", [""])[0].lower()
            limit = int(query.get("limit", ["20"])[0])
            if facet in ["author", "narrator", "series"]:
                counts = {}
                for lib in query.get("library_id", ["3", "4"]):
                    for name, count in library_names(lib, query.get("type", [None])[0], facet):
                        counts[name] = counts.get(name, 0) + count
                found = [{"value": name, "count": count}
                         for name, count in sorted(counts.items(), key=lambda entry: entry[0].lower())
                         if search and name.lower().startswith(search)]
            else:
                found = [{"value": value, "count": 60}
                         for value in {"genre": ["Fiction", "History"], "original_language": ["en"]}.get(facet, [])
                         if search in value.lower()]
            return self.reply({"values": found[:limit], "values_has_more": len(found) > limit})
        if url.path == "/api/v2/catalog/audiobook-groups":
            cursor = query.get("cursor", [None])[0]
            lib = query.get("library_id", [""])[0]
            field = query.get("group_by", [""])[0]
            if lib not in ["3", "4"] or library_media(lib) != "audiobook" or field not in ["author", "narrator", "series"]:
                return self.problem(400, "invalid_request")
            if state["mode"] == "failure" or (state["mode"] == "page_failure" and cursor) or (state["mode"] == "partial_failure" and cursor and lib == "3"):
                return self.problem(503)
            if cursor and not cursor.startswith("group:"):
                return self.problem(400, "invalid_cursor")
            if state["mode"] == "cursor_expired" and cursor and "group:" + lib not in state["expired"]:
                state["expired"].append("group:" + lib)
                return self.problem(400, "invalid_cursor")
            prefix = query.get("q", [""])[0].lower()
            names = [entry for entry in library_names(lib, None, field) if entry[0].lower().startswith(prefix)]
            start = int(cursor[len("group:"):]) if cursor else 0
            end = min(start + min(int(query.get("limit", ["50"])[0]), 200), len(names))
            page = {"has_more": end < len(names)}
            if page["has_more"]:
                page["next_cursor"] = f"group:{end}"
            return self.reply({"items": [{"name": name, "item_count": count, "total_duration_seconds": count * 600,
                                          "in_progress_count": 0, "finished_count": 0, "poster_urls": []}
                                         for name, count in names[start:end]],
                               "page": page, "total": len(names), "total_exact": False})
        if url.path in ["/api/v2/catalog", "/api/v2/catalog/query"]:
            cursor = query.get("cursor", [None])[0]
            if state["mode"] == "failure" or (state["mode"] == "page_failure" and cursor) or (state["mode"] == "partial_failure" and cursor and query.get("library_id", [""])[0] == "3"):
                return self.problem(503)
            if state["mode"] == "slow":
                time.sleep(3)
            lib = query.get("library_id", ["3"])[0]
            if cursor and not cursor.isdigit():
                return self.problem(400, "invalid_cursor")
            if state["mode"] == "cursor_expired" and cursor and lib not in state["expired"]:
                state["expired"].append(lib)
                return self.problem(400, "invalid_cursor")
            items = library_items(lib)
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
                return value in item_names(item, field)
            search = query.get("q", [""])[0].lower()
            media_filter = query.get("type", [None])[0]
            items = [x for x in items if search in x["title"].lower()
                     and (media_filter is None or x["type"] == media_filter)
                     and all(any(matches(rule, x) for rule in group["rules"]) for group in groups)]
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
    parser.add_argument("--port", type=int, default=18764)
    parser.add_argument("--books-per-library", type=int, default=120)
    args = parser.parse_args()
    state["count"] = args.books_per_library
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()
