import unittest
from scripts.post_merge_cleanup import source_blocker, ref_blocker


class PostMergeCleanupTest(unittest.TestCase):
    def setUp(self):
        self.pr = dict(state="MERGED", mergeCommit={"oid": "merge"},
                       isCrossRepository=False, baseRefName="main",
                       headRefName="feat/topic")

    def test_merged_main_source_is_eligible(self):
        self.assertIsNone(source_blocker(self.pr, set(), "main"))

    def test_open_or_closed_without_merge_is_blocked(self):
        for state in ("OPEN", "CLOSED"):
            self.assertIsNotNone(source_blocker(dict(self.pr, state=state), set(), "main"))

    def test_integration_fork_and_protected_are_blocked(self):
        for change in ({"baseRefName": "integration/v1.2"},
                       {"isCrossRepository": True},
                       {"headRefName": "main"}, {"headRefName": "release/v2"},
                       {"headRefName": "integration/v2"}):
            self.assertIsNotNone(source_blocker(dict(self.pr, **change), set(), "main"))

    def test_active_pr_dependency_is_blocked(self):
        self.assertIsNotNone(source_blocker(self.pr, {"feat/topic"}, "main"))

    def test_exact_sha_and_missing_ref_are_safe_but_new_commits_are_not(self):
        self.assertIsNone(ref_blocker("abc", "abc"))
        self.assertIsNone(ref_blocker("", "abc"))
        self.assertIsNotNone(ref_blocker("new", "abc"))


if __name__ == "__main__":
    unittest.main()
