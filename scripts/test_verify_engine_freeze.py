import subprocess
import tempfile
import unittest
from pathlib import Path

from verify_engine_freeze import ENGINE_GRADLE, FreezeError, verify_freeze


def git(repo: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


class VerifyEngineFreezeTest(unittest.TestCase):
    VERSION_LINE = 'val engineVersion = providers.gradleProperty("engineVersion").orElse("{ver}").get()\n'

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.repo = Path(tmp.name)
        git(self.repo, "init", "-q", "-b", "main")
        git(self.repo, "config", "user.name", "Test")
        git(self.repo, "config", "user.email", "test@example.invalid")
        self.write("engine-android/src.kt", "v1\n")
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc1"))
        self.base_sha = self.commit("base")

    def write(self, rel: str, content: str) -> None:
        target = self.repo / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content)

    def commit(self, msg: str) -> str:
        git(self.repo, "add", ".")
        git(self.repo, "commit", "-qm", msg)
        return git(self.repo, "rev-parse", "HEAD")

    def write_archive(self, tag: str, tested_sha: str) -> None:
        self.write(
            f"docs/releases/{tag}.md",
            f"""# Archive {tag}
Owner approval: confirmed
Personal-use license review: confirmed
ARM64 real-device acceptance: passed
Tested engine commit: {tested_sha}
Acceptance evidence: KitsuneScan PR #27 (vc1131)
""",
        )

    def test_accepts_same_pr_freeze_merged_with_merge_commit(self):
        git(self.repo, "checkout", "-qb", "feat/brush")
        self.write("engine-android/src.kt", "v2 brush\n")
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-pr26"))
        tested_sha = self.commit("candidate engine")

        # Append archive + version bump on the SAME Lab feature PR.
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc2"))
        self.write_archive("engine-v1.0.0-rc2", tested_sha)
        self.commit("append acceptance archive")

        # Merge into main using --no-ff Merge commit.
        git(self.repo, "checkout", "-q", "main")
        git(self.repo, "merge", "--no-ff", "-qm", "Merge PR #16", "feat/brush")
        merge_sha = git(self.repo, "rev-parse", "HEAD")

        result = verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target=merge_sha, offline=True)
        self.assertEqual(result["tested_sha"], tested_sha)
        self.assertEqual(result["target_sha"], merge_sha)
        self.assertEqual(result["engine_version"], "1.0.0-rc2")

    def test_rejects_squashed_tested_commit_not_ancestor_of_target(self):
        git(self.repo, "checkout", "-qb", "feat/brush")
        self.write("engine-android/src.kt", "v2 brush\n")
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-pr26"))
        tested_sha = self.commit("candidate engine")

        # Simulate a squash merge onto main where tested_sha is NOT an ancestor of main.
        git(self.repo, "checkout", "-q", "main")
        self.write("engine-android/src.kt", "v2 brush\n")
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc2"))
        self.write_archive("engine-v1.0.0-rc2", tested_sha)
        squashed_sha = self.commit("squash merge PR #16")

        with self.assertRaisesRegex(FreezeError, "not an ancestor"):
            verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target=squashed_sha, offline=True)

    def test_rejects_version_mismatch_or_engine_code_drift_or_unmerged_target(self):
        git(self.repo, "checkout", "-qb", "feat/test")
        self.write("engine-android/src.kt", "v2\n")
        tested_sha = self.commit("candidate")
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc9"))
        self.write_archive("engine-v1.0.0-rc2", tested_sha)
        unmerged_sha = self.commit("archive on branch")

        # Target not on main
        with self.assertRaisesRegex(FreezeError, "not merged into"):
            verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target=unmerged_sha, offline=True)

        # Merge to main -> version mismatch caught
        git(self.repo, "checkout", "-q", "main")
        git(self.repo, "merge", "--no-ff", "-qm", "merge", "feat/test")
        with self.assertRaisesRegex(FreezeError, "does not match tag"):
            verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target="HEAD", offline=True)

        # Fix version but also drift engine source -> caught
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc2"))
        self.write("engine-android/src.kt", "drifted\n")
        self.commit("drift")
        with self.assertRaisesRegex(FreezeError, "differ from tested commit"):
            verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target="HEAD", offline=True)

    def test_rejects_existing_tag(self):
        self.write(ENGINE_GRADLE, self.VERSION_LINE.format(ver="1.0.0-rc2"))
        self.write_archive("engine-v1.0.0-rc2", self.base_sha)
        self.commit("freeze")
        git(self.repo, "tag", "-a", "engine-v1.0.0-rc2", "-m", "exists")
        with self.assertRaisesRegex(FreezeError, "already exists"):
            verify_freeze(self.repo, tag="engine-v1.0.0-rc2", target="HEAD", offline=True)


if __name__ == "__main__":
    unittest.main()
