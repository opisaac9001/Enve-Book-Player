"""Select pull request checks from the merge diff and additive test labels."""

import json
import os
from pathlib import Path
import subprocess

from ios_tests import areas_for


IOS_PATHS = {
    "Networking/Providers/": {"servers", "sync"},
    "Services/Sync/": {"sync", "servers", "database"},
    "Services/Progress/": {"sync", "playback", "reader"},
    "Services/ListeningPosition/": {"sync", "playback"},
    "Services/Audio/": {"playback", "narration"},
    "Services/Player/": {"playback", "sync"},
    "Screens/Player/": {"playback"},
    "CarPlay/": {"playback"},
    "Services/StoryAlign/": {"narration", "reader"},
    "Services/Reader/": {"reader", "narration", "sync"},
    "Screens/Reader/": {"reader", "narration", "sync"},
    "Reader/": {"reader", "narration", "sync"},
}
LABELS = {
    "test:reader": {"reader", "narration", "sync"},
    "test:playback": {"playback", "narration", "sync"},
    "test:servers": {"servers", "sync"},
}
DOCS = {"README.md", "CHANGELOG.md", "CONTRIBUTING.md", "CODE_OF_CONDUCT.md", "SUPPORT.md",
        "DEVELOPMENT.md", "ARCHITECTURE.md", "RELEASES.md", "AGENTS.md", "CLAUDE.md"}


def documentation(path):
    relative = path.split("/", 1)[1] if path.startswith(("ios/", "android/")) else path
    return relative in DOCS or (
        relative.startswith(("docs/", "screenshots/"))
        and relative.endswith((".md", ".png", ".jpg", ".webp"))
    )


def ios_scope(path):
    if path.startswith("ios/enveTests/") and path.endswith("Tests.swift"):
        return areas_for(Path(path).stem) or {"all"}
    if path.endswith(".swift"):
        for prefix, areas in IOS_PATHS.items():
            if path.startswith("ios/enve/" + prefix):
                return areas | areas_for(Path(path).stem)
    return {"all"}


def select(paths, labels):
    ios = set()
    android = "none"
    if not paths or "test:full" in labels:
        return "all", "all"
    for path in paths:
        if documentation(path):
            continue
        if path.startswith("ios/"):
            ios.update(ios_scope(path))
        elif path.startswith("android/"):
            # Keep R8 on build, manifest, library, persistence and dependency changes.
            debug = path.endswith(".kt") and (
                "/src/test/" in path or "/src/androidTest/" in path or
                path.startswith("android/app/src/main/java/com/enve/app/ui/")
            )
            if android != "all":
                android = "debug" if debug else "all"
        else:
            return "all", "all"
    for label, areas in LABELS.items():
        if label in labels:
            ios.update(areas)
            if android == "none":
                android = "debug"
    if "test:ios" in labels or "all" in ios:
        ios = {"all"}
    if "test:android" in labels:
        android = "all"
    return ",".join(sorted(ios)) or "none", android


def plan(event, payload):
    pr = payload.get("pull_request")
    if event != "pull_request" or not pr or pr["base"]["ref"] != "develop":
        return "all", "all"
    base = pr["base"]["sha"]
    if subprocess.check_output(["git", "rev-parse", "HEAD^1"], text=True).strip() != base:
        return "all", "all"
    # Treat renames as deletion plus addition so moves across platforms check both.
    diff = subprocess.check_output(["git", "diff", "--no-renames", "--name-only", "-z", base, "HEAD", "--"])
    paths = [os.fsdecode(path) for path in diff.split(b"\0") if path]
    return select(paths, {label["name"] for label in pr["labels"]})


if __name__ == "__main__":
    ios, android = plan(os.environ["GITHUB_EVENT_NAME"], json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()))
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print(f"ios={ios}", f"android={android}", sep="\n", file=output)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        print(f"iOS `{ios}` · Android `{android}`", file=summary)
