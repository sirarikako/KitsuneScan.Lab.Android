import subprocess
import tempfile
import unittest
from pathlib import Path

from ci_scope import classify_scope, evaluate_gate, git_changed_files_for_pr, is_doc_path


def git(repo: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


class CiScopeTest(unittest.TestCase):
    def test_is_doc_path_only_allows_markdown(self):
        self.assertTrue(is_doc_path("README.md"))
        self.assertTrue(is_doc_path("docs/ENGINE_DELIVERY.md"))
        self.assertTrue(is_doc_path("docs/releases/engine-v1.0.0-rc3.md"))
        self.assertFalse(is_doc_path("engine-android/build.gradle.kts"))
        self.assertFalse(is_doc_path(".github/workflows/validate.yml"))
        self.assertFalse(is_doc_path("scripts/verify_engine_freeze.py"))
        self.assertFalse(is_doc_path(""))
        self.assertFalse(is_doc_path("../README.md"))

    def test_classify_scope_fail_closed_and_non_pr(self):
        self.assertEqual(classify_scope("push", ["README.md"])["run_android"], True)
        self.assertEqual(classify_scope("workflow_dispatch", ["README.md"])["run_android"], True)
        self.assertEqual(classify_scope("pull_request", [])["run_android"], True)
        self.assertEqual(classify_scope("pull_request", None, error="git failed")["run_android"], True)

    def test_classify_scope_pr_docs_vs_mixed(self):
        docs = classify_scope("pull_request", ["AGENTS.md", "docs/ENGINE_DELIVERY.md"])
        self.assertTrue(docs["docs_only"])
        self.assertFalse(docs["run_android"])

        mixed = classify_scope(
            "pull_request",
            ["docs/releases/engine-v1.0.0-rc3.md", "engine-android/build.gradle.kts"],
        )
        self.assertFalse(mixed["docs_only"])
        self.assertTrue(mixed["run_android"])

    def test_git_changed_files_for_pr_checks_entire_pr_not_last_commit_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            git(repo, "init", "-q", "-b", "main")
            git(repo, "config", "user.name", "Test")
            git(repo, "config", "user.email", "test@example.invalid")
            (repo / "README.md").write_text("base\n")
            git(repo, "add", ".")
            git(repo, "commit", "-qm", "base")

            git(repo, "checkout", "-qb", "feat")
            (repo / "engine-android").mkdir()
            (repo / "engine-android/code.kt").write_text("val x = 1\n")
            git(repo, "add", ".")
            git(repo, "commit", "-qm", "code change")

            # Follow-up commit touches only docs (like appending an acceptance archive).
            (repo / "docs").mkdir()
            (repo / "docs/note.md").write_text("archive\n")
            git(repo, "add", ".")
            git(repo, "commit", "-qm", "docs follow-up")

            # Simulate GitHub PR merge commit: HEAD^1 = main, HEAD^2 = feat.
            git(repo, "checkout", "-q", "main")
            git(repo, "merge", "--no-ff", "-qm", "PR merge", "feat")

            files = git_changed_files_for_pr(repo)
            self.assertEqual(sorted(files), ["docs/note.md", "engine-android/code.kt"])
            scope = classify_scope("pull_request", files)
            self.assertFalse(scope["docs_only"])
            self.assertTrue(scope["run_android"])

    def test_evaluate_gate_strictly_rejects_skipped_code_jobs(self):
        ok, _ = evaluate_gate(
            event="pull_request",
            detect_result="success",
            docs_only="true",
            run_android="false",
            android_result="skipped",
            smoke_result="skipped",
            compat_result="skipped",
        )
        self.assertTrue(ok)

        ok, msg = evaluate_gate(
            event="pull_request",
            detect_result="success",
            docs_only="false",
            run_android="true",
            android_result="success",
            smoke_result="skipped",
            compat_result="success",
        )
        self.assertFalse(ok)
        self.assertIn("android-native-smoke=skipped", msg)

        ok, msg = evaluate_gate(
            event="pull_request",
            detect_result="success",
            docs_only="false",
            run_android="true",
            android_result="success",
            smoke_result="success",
            compat_result="failure",
        )
        self.assertFalse(ok)
        self.assertIn("pr-merge-compat=failure", msg)

        ok, _ = evaluate_gate(
            event="pull_request",
            detect_result="success",
            docs_only="false",
            run_android="true",
            android_result="success",
            smoke_result="success",
            compat_result="success",
        )
        self.assertTrue(ok)


if __name__ == "__main__":
    unittest.main()
