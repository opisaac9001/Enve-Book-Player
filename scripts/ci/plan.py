"""Choose app checks for pull requests, branch pushes and manual runs."""

import json
import os
from pathlib import Path
import subprocess


LABELS = {
    "test:reader": {"reader", "narration", "sync"},
    "test:playback": {"playback", "narration", "sync"},
    "test:servers": {"servers", "sync"},
}


def local_tests_passed(repo, sha):
    def api(endpoint):
        return json.loads(subprocess.check_output(
            ["gh", "api", f"repos/{repo}/{endpoint}"], timeout=15
        ))

    try:
        # A squash changes the commit ID. Compare the recorded tree with the actual checkout.
        tree = subprocess.check_output(["git", "rev-parse", "HEAD^{tree}"], text=True).strip()
        for pr in api(f"commits/{sha}/pulls"):
            if not pr["merged_at"] or pr["merge_commit_sha"] != sha or pr["base"]["ref"] != "develop":
                continue
            head = pr["head"]["sha"]
            for status in api(f"commits/{head}/statuses"):
                if status["context"] == "Local app tests" and status["creator"]["login"] == repo.split("/")[0]:
                    return status["state"] == "success" and status["description"] == f"Tested tree {tree}"
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError):
        print("Could not verify local tests. Running full checks.")
    return False


def plan(event, payload):
    if event == "push" and payload["ref"] == "refs/heads/develop":
        if local_tests_passed(payload["repository"]["full_name"], payload["after"]):
            return "build", "build"
    pr = payload.get("pull_request")
    if event != "pull_request" or not pr or pr["base"]["ref"] != "develop":
        return "all", "all"
    labels = {label["name"] for label in pr["labels"]}
    if "test:full" in labels:
        return "all", "all"
    areas = set().union(*(group for label, group in LABELS.items() if label in labels))
    ios = "all" if "test:ios" in labels else ",".join(sorted(areas)) or "none"
    android = "all" if "test:android" in labels else "debug" if areas else "none"
    return ios, android


if __name__ == "__main__":
    ios, android = plan(os.environ["GITHUB_EVENT_NAME"], json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()))
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print(f"ios={ios}", f"android={android}", sep="\n", file=output)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        if ios == android == "none":
            print("Source and CI checks only. App builds run after merge.", file=summary)
        elif ios == android == "build":
            print("Local tests passed on this tree. Building both apps without repeating tests.", file=summary)
        else:
            print(f"iOS `{ios}` · Android `{android}`", file=summary)
