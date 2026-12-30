"""Run disjoint parts of the compiled AllTests plan on a single simulator."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time


LOCAL_SPEECH_TEST = "enveTests/AnchoredAVTTSEngineTests/appleSpeechRateStaysWithinTheSynthesizerRange(rate:)"


# A suite matching several areas only needs to run once.
AREAS = {
    "sync": r"Sync|Progress|Position|Conflict|Rewind|Resume|Checkpoint|Bookmark|KOReader|KOSync",
    "narration": r"ReadAloud|ReadAlong|Narrat|TTS|Speech|StoryAlign|Alignment|LinkedBook|MediaOverlay|SMIL|Voice|Kokoro",
    "reader": r"Reader|Reading|EPUB|Ebook|Foliate|Readium|PDF|Comic|Manga|Bilingual|PageTurn|Annotation|Highlight|Azw3",
    "playback": r"Playback|Player|Audio|CarPlay|Chapter|Listening|NowPlaying|Sleep|Casting|AirPlay|Stream|Handoff",
    "database": r"Database|Store|Persistence|Migration|SwiftData|Repository|Cache|Record|Profile",
    "servers": (
        r"Provider|Server|Transport|Authentication|Credential|Catalog|Network|Session|Download|"
        r"^ABS|Audiobookshelf|BookOrbit|Booklore|Grimmory|EnveLibrary|Jellyfin|Emby|Kavita|"
        r"Komga|OPDS|OneDrive|Plex|Premiumize|RealDebrid|Silo|Storyteller|TorBox|WebDAV|SMB|Hardcover"
    ),
}


def areas_for(suite):
    return {area for area, pattern in AREAS.items() if re.search(pattern, suite, re.I)}


def partition(identifiers, scope):
    selected = set(AREAS) if scope == "all" else set(scope.split(","))
    if not selected <= AREAS.keys() or not identifiers:
        raise ValueError("Invalid test scope or empty AllTests plan")
    groups = {name: set() for name in (*AREAS, "other")}
    for identifier in identifiers:
        target, suite, test = identifier.split("/", 2)
        if target != "enveTests" or not suite or not test:
            raise ValueError(f"Unexpected test identifier {identifier}")
        if identifier == LOCAL_SPEECH_TEST and os.environ.get("GITHUB_ACTIONS") == "true":
            continue
        matches = areas_for(suite) & selected
        if matches:
            group = next(name for name in AREAS if name in matches)
        elif scope == "all":
            group = "other"
        else:
            continue
        groups[group].add(identifier)
    if not any(groups.values()):
        raise ValueError("No tests selected")
    return {name: tests for name, tests in groups.items() if tests}


def batches(groups):
    remaining = set().union(*groups.values())
    # Give the two speech fixtures separate app processes and audio sessions.
    for suite in ("AnchoredAVTTSEngineTests", "EbookTTSServicePlaybackTests"):
        tests = {test for test in remaining if test.startswith(f"enveTests/{suite}/")}
        if tests:
            yield suite, tests
            remaining -= tests
    if remaining:
        yield "Selected suites", remaining


def result_ids(node):
    if node.get("nodeType") == "Test Case":
        yield "enveTests/" + node["nodeIdentifier"]
    for child in node.get("children", []):
        yield from result_ids(child)


def run_batch(command, folder, name, expected):
    result = folder / f"{name}.xcresult"
    suites = sorted({identifier.rsplit("/", 1)[0] for identifier in expected})
    # Selecting the entire speech suite would restore the local-only test.
    targets = sorted(expected) if name == "AnchoredAVTTSEngineTests" else suites
    args = [f"-only-testing:{target}" for target in targets]
    print(f"::group::{name} ({len(expected)} tests)", flush=True)
    start = time.monotonic()
    # Keep application logs out of public builds. Count final results, not retry output.
    with subprocess.Popen([
        *command, *args, "-resultBundlePath", str(result),
        "-test-timeouts-enabled", "YES", "-default-test-execution-time-allowance", "240",
        "-retry-tests-on-failure", "-test-iterations", "2", "-test-repetition-relaunch-enabled", "YES",
        "-collect-test-diagnostics", "never",
    ], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace") as process:
        for line in process.stdout:
            issue = re.search(r"recorded an issue.*? at (\w+\.swift:\d+)", line)
            if issue:
                print(f"::warning::Test issue at {issue[1]}", flush=True)
    print("::endgroup::", flush=True)
    if not (result / "Info.plist").exists():
        raise RuntimeError(f"{name} produced no test result (xcodebuild exit {process.returncode})")

    def report(kind):
        return json.loads(subprocess.check_output([
            "xcrun", "xcresulttool", "get", "test-results", kind, "--path", str(result)
        ]))

    summary = report("summary")
    actual = {item for node in report("tests")["testNodes"] for item in result_ids(node)}
    passed, skipped, failed = (summary[key] for key in ("passedTests", "skippedTests", "failedTests"))
    line = f"{name} — {passed} passed, {skipped} skipped, {failed} failed ({time.monotonic() - start:.0f}s)"
    print(line, flush=True)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as output:
            print(f"- {line}", file=output)
    for failure in summary.get("testFailures", []):
        print("Failed test:", failure.get("testIdentifierString"))
    if actual != expected:
        print(f"::error::{name} ran a different set of tests. Missing {len(expected - actual)}, unexpected {len(actual - expected)}")
        return False
    return process.returncode == 0 and summary["result"] == "Passed" and not failed and passed > 0


def main(scope, options):
    command = ["xcodebuild", "test-without-building", "-parallel-testing-enabled", "NO", *options]
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        manifest = folder / "tests.json"
        subprocess.run([
            *command, "-quiet", "-enumerate-tests", "-test-enumeration-style", "flat",
            "-test-enumeration-format", "json", "-test-enumeration-output-path", str(manifest)
        ], check=True)
        plan = json.loads(manifest.read_text())
        if plan.get("errors") or len(plan["values"]) != 1:
            raise RuntimeError("Could not enumerate the AllTests configuration")
        tests = [test["identifier"] for test in plan["values"][0]["enabledTests"]]
        groups = partition(tests, scope)
        print(f"Selected {sum(map(len, groups.values()))} of {len(tests)} tests", flush=True)
        counts = ", ".join(f"{name} {len(group)}" for name, group in groups.items())
        print(counts, flush=True)
        if os.environ.get("GITHUB_STEP_SUMMARY"):
            with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as output:
                print(f"Selected tests by area — {counts}\n", file=output)
        results = [run_batch(command, folder, name, batch) for name, batch in batches(groups)]
        return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2:]))
