import unittest
from unittest.mock import patch

from ios_tests import batches, partition, result_ids
from plan import plan, select


class PullRequestChecks(unittest.TestCase):
    def test_documentation_skips_both_builds(self):
        self.assertEqual(select(["README.md", "ios/DEVELOPMENT.md", "android/docs/guide.md"], set()),
                         ("none", "none"))
        self.assertEqual(select(["docs/example.sh"], set()), ("all", "all"))

    def test_shared_or_ambiguous_changes_run_everything(self):
        for paths in ([], [".github/workflows/ios.yml"], ["scripts/check-public"], [".gitmodules"],
                      ["android/gradlew", "new-file"], ["README.md", "ios/file", "android/file"]):
            with self.subTest(paths=paths):
                self.assertEqual(select(paths, set()), ("all", "all"))

    def test_platform_and_release_scope(self):
        self.assertEqual(select(["android/gradle/wrapper/gradle-wrapper.jar"], set()), ("none", "all"))
        self.assertEqual(select(["ios/enve.xcodeproj/project.pbxproj"], set()), ("all", "none"))
        self.assertEqual(select(["ios/enve/Persistence/Book.swift"], set()), ("all", "none"))
        ui = "android/app/src/main/java/com/enve/app/ui/screens/Player.kt"
        self.assertEqual(select([ui], set()), ("none", "debug"))
        for path in ("android/app/src/main/AndroidManifest.xml", "android/engine/build.gradle.kts",
                     "android/core/src/main/java/Db.kt", "android/app/proguard-rules.pro"):
            self.assertEqual(select([path, ui], set()), ("none", "all"))

    def test_mixed_progress_change(self):
        paths = ["ios/enve/Networking/Providers/SiloProvider.swift",
                 "ios/enve/Services/Sync/SyncCoordinator.swift",
                 "ios/enveTests/StorytellerPositionSyncTests.swift",
                 "android/silo/src/main/java/com/enve/silo/SiloRepository.kt"]
        self.assertEqual(select(paths, set()), ("database,servers,sync", "all"))

    def test_labels_only_expand_the_plan(self):
        docs = ["CHANGELOG.md"]
        self.assertEqual(select(docs, {"test:full"}), ("all", "all"))
        self.assertEqual(select(docs, {"test:ios"}), ("all", "none"))
        self.assertEqual(select(docs, {"test:android"}), ("none", "all"))
        for label in ("servers", "reader", "playback"):
            ios, android = select(["android/build.gradle.kts"], {"test:" + label})
            self.assertIn(label, ios.split(","))
            self.assertEqual(android, "all")
        self.assertEqual(select(["ios/enve/App/Launch.swift"], {"test:reader", "test:servers"}), ("all", "debug"))
        self.assertEqual(select(["ios/enve/Services/Sync/A.swift"], {"test:reader", "test:playback"}),
                         ("database,narration,playback,reader,servers,sync", "debug"))

    def test_full_runs_and_release_targets_ignore_labels(self):
        for event in ("push", "workflow_dispatch"):
            self.assertEqual(plan(event, {}), ("all", "all"))
        for base in ("main", "release/v1"):
            self.assertEqual(plan("pull_request", {"pull_request": {"base": {"ref": base}}}), ("all", "all"))

    @patch("plan.subprocess.check_output")
    def test_rename_keeps_both_sides_and_newlines_do_not_split_paths(self, git):
        payload = {"pull_request": {"base": {"ref": "develop", "sha": "abc"}, "labels": []}}
        git.side_effect = ["abc\n", b"ios/enve/Reader/Old.swift\0android/new\nname.kt\0"]
        self.assertEqual(plan("pull_request", payload), ("narration,reader,sync", "all"))
        self.assertIn("--no-renames", git.call_args.args[0])
        git.side_effect = ["other\n"]
        self.assertEqual(plan("pull_request", payload), ("all", "all"))


class SimulatorGroups(unittest.TestCase):
    tests = {"enveTests/SiloV2ContractTests/a()", "enveTests/ReaderSyncTests/b()",
             "enveTests/MediaOverlayPlayerTests/c()", "enveTests/UnknownTests/d()"}

    def test_full_partition_runs_every_test_exactly_once(self):
        groups = partition(self.tests, "all")
        self.assertEqual(set().union(*groups.values()), self.tests)
        self.assertEqual(sum(map(len, groups.values())), len(self.tests))
        self.assertIn("enveTests/UnknownTests/d()", groups["other"])

    def test_focused_groups_include_overlapping_suites(self):
        self.assertEqual(partition(self.tests, "reader"), {"reader": {"enveTests/ReaderSyncTests/b()"}})
        self.assertEqual(partition(self.tests, "playback"), {"playback": {"enveTests/MediaOverlayPlayerTests/c()"}})

    def test_empty_or_unrecognized_selection_fails(self):
        for scope in ("none", "missing", "database"):
            with self.assertRaises(ValueError):
                partition(self.tests, scope)
        with self.assertRaises(ValueError):
            partition([], "all")

    def test_speech_suites_are_isolated_only_when_selected(self):
        engine = "enveTests/AnchoredAVTTSEngineTests/a()"
        playback = "enveTests/EbookTTSServicePlaybackTests/b()"
        tests = self.tests | {engine, playback}
        full = list(batches(partition(tests, "all")))
        self.assertEqual([batch for _, batch in full], [{engine}, {playback}, self.tests])
        focused = list(batches(partition(tests, "sync,servers")))
        self.assertEqual([batch for _, batch in focused],
                         [{"enveTests/SiloV2ContractTests/a()", "enveTests/ReaderSyncTests/b()"}])
        self.assertEqual(len(list(batches(partition({engine}, "narration")))), 1)

    def test_retries_count_once(self):
        test = {"nodeType": "Test Case", "nodeIdentifier": "ReaderTests/page()"}
        self.assertEqual(set(result_ids({"children": [test, test]})), {"enveTests/ReaderTests/page()"})
