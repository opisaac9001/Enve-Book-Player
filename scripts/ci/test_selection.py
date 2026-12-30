import json
import subprocess
import unittest
from unittest.mock import patch

from ios_tests import LOCAL_SPEECH_TEST, batches, partition, result_ids
from plan import plan


def pull_request(*labels, base="develop"):
    return plan("pull_request", {"pull_request": {
        "base": {"ref": base}, "labels": [{"name": name} for name in labels]
    }})


class PullRequestChecks(unittest.TestCase):
    def test_develop_defaults_to_source_checks(self):
        self.assertEqual(pull_request(), ("none", "none"))
        self.assertEqual(pull_request("bug"), ("none", "none"))

    def test_labels_can_select_platforms_or_areas(self):
        self.assertEqual(pull_request("test:full"), ("all", "all"))
        self.assertEqual(pull_request("test:ios"), ("all", "none"))
        self.assertEqual(pull_request("test:android"), ("none", "all"))
        self.assertEqual(pull_request("test:servers"), ("servers,sync", "debug"))
        self.assertEqual(pull_request("test:playback", "test:reader"), ("narration,playback,reader,sync", "debug"))
        self.assertEqual(pull_request("test:reader", "test:android"), ("narration,reader,sync", "all"))
        self.assertEqual(pull_request("test:full", "test:servers"), ("all", "all"))

    def test_release_and_manual_runs_are_full(self):
        for base in ("main", "release/v1"):
            self.assertEqual(pull_request("test:reader", base=base), ("all", "all"))
        self.assertEqual(plan("push", {"ref": "refs/heads/main"}), ("all", "all"))
        self.assertEqual(plan("workflow_dispatch", {}), ("all", "all"))


class DevelopmentPush(unittest.TestCase):
    def setUp(self):
        self.push = {"ref": "refs/heads/develop", "repository": {"full_name": "owner/app"}, "after": "merge"}
        self.pr = {"merged_at": "now", "merge_commit_sha": "merge", "base": {"ref": "develop"}, "head": {"sha": "tested"}}
        self.status = {"context": "Local app tests", "creator": {"login": "owner"},
                       "state": "success", "description": "Tested tree abc"}

    def check(self, pulls, statuses):
        with patch("plan.subprocess.check_output", side_effect=["abc\n", json.dumps(pulls), json.dumps(statuses)]):
            return plan("push", self.push)

    def test_same_tree_after_squash_still_builds(self):
        self.assertEqual(self.check([self.pr], [self.status]), ("build", "build"))

    def test_only_current_owner_result_for_exact_tree_counts(self):
        for change in ({"description": "Tested tree other"}, {"creator": {"login": "another"}},
                       {"context": "unrelated"}, {"state": "failure"}, {"state": "pending"}):
            with self.subTest(change=change):
                self.assertEqual(self.check([self.pr], [{**self.status, **change}]), ("all", "all"))
        failure = dict(self.status, state="failure")
        self.assertEqual(self.check([self.pr], [failure, self.status]), ("all", "all"))

    def test_missing_or_unrelated_merge_runs_everything(self):
        for pulls in ([], [dict(self.pr, merged_at=None)], [dict(self.pr, merge_commit_sha="other")]):
            self.assertEqual(self.check(pulls, [self.status]), ("all", "all"))
        self.assertEqual(self.check([self.pr], []), ("all", "all"))

    def test_lookup_failure_runs_everything(self):
        with patch("plan.subprocess.check_output", side_effect=["abc", subprocess.TimeoutExpired("gh", 15)]):
            self.assertEqual(plan("push", self.push), ("all", "all"))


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

    def test_only_the_speech_rate_case_is_local_only(self):
        other = "enveTests/AnchoredAVTTSEngineTests/anotherTest()"
        tests = {LOCAL_SPEECH_TEST, other}
        for scope in ("all", "narration"):
            with patch.dict("os.environ", {"GITHUB_ACTIONS": "true"}):
                self.assertEqual(partition(tests, scope), {"narration": {other}})
            with patch.dict("os.environ", {"GITHUB_ACTIONS": "false"}):
                self.assertEqual(partition(tests, scope), {"narration": tests})

    def test_retries_count_once(self):
        test = {"nodeType": "Test Case", "nodeIdentifier": "ReaderTests/page()"}
        self.assertEqual(set(result_ids({"children": [test, test]})), {"enveTests/ReaderTests/page()"})
