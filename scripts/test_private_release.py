import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import private_release as pr


class FakeRunner:
    def __init__(self, *, is_private=True, release_exists=False, fail_create=False):
        self.is_private = is_private
        self.release_exists = release_exists
        self.fail_create = fail_create
        self.calls = []

    def __call__(self, cmd, env):
        self.calls.append((list(cmd), dict(env)))
        if cmd[:2] == ["gh", "api"]:
            return subprocess.CompletedProcess(
                cmd, 0, stdout=json.dumps({"private": self.is_private}), stderr=""
            )
        if cmd[:3] == ["gh", "release", "view"]:
            if self.release_exists:
                return subprocess.CompletedProcess(cmd, 0, stdout='{"tagName":"lab-qnn-main"}', stderr="")
            return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="release not found")
        if cmd[:3] == ["gh", "release", "create"] and self.fail_create:
            return subprocess.CompletedProcess(
                cmd,
                1,
                stdout="",
                stderr="HTTP 422: Repository is empty for owner/secret-builds with tok_secret_123",
            )
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")


class PrivateReleaseTest(unittest.TestCase):
    def _make_apks(self, root: Path):
        rel = root / "app-qnnExperimental-release.apk"
        dbg = root / "app-qnnExperimental-debug.apk"
        rel.write_bytes(b"fake-release-apk-bytes")
        dbg.write_bytes(b"fake-debug-apk-bytes")
        return rel, dbg

    def test_skips_when_secrets_missing(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner()
            uploaded = pr.publish_private_release(
                release_apk=rel,
                debug_apk=dbg,
                tag_prefix="lab-qnn",
                asset_prefix="kitsunescan-lab-qnnExperimental",
                source_repo="sirarikako/KitsuneScan.Lab.Android",
                ref="refs/heads/main",
                sha="a" * 40,
                run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/1",
                signing_mode="fixed",
                env={},
                runner=runner,
            )
            self.assertFalse(uploaded)
            self.assertEqual(runner.calls, [])

    def test_fails_when_only_one_secret_is_configured(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner()
            with self.assertRaisesRegex(ValueError, "PRIVATE_RELEASE_REPO secret is missing"):
                pr.publish_private_release(
                    release_apk=rel,
                    debug_apk=dbg,
                    tag_prefix="lab-qnn",
                    asset_prefix="kitsunescan-lab-qnnExperimental",
                    source_repo="sirarikako/KitsuneScan.Lab.Android",
                    ref="refs/heads/main",
                    sha="a" * 40,
                    run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/1",
                    signing_mode="fixed",
                    env={"PRIVATE_RELEASE_TOKEN": "tok_secret_123"},
                    runner=runner,
                )
            self.assertEqual(runner.calls, [])

    def test_refuses_public_target_repo(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner(is_private=False)
            with self.assertRaisesRegex(RuntimeError, "not private"):
                pr.publish_private_release(
                    release_apk=rel,
                    debug_apk=dbg,
                    tag_prefix="lab-qnn",
                    asset_prefix="kitsunescan-lab-qnnExperimental",
                    source_repo="sirarikako/KitsuneScan.Lab.Android",
                    ref="refs/heads/main",
                    sha="b" * 40,
                    run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/2",
                    signing_mode="fixed",
                    env={
                        "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                        "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                        "GITHUB_TOKEN": "public_token_should_be_stripped",
                    },
                    runner=runner,
                )
            self.assertEqual(len(runner.calls), 1)
            self.assertEqual(runner.calls[0][0][:2], ["gh", "api"])
            self.assertNotIn("GITHUB_TOKEN", runner.calls[0][1])
            self.assertEqual(runner.calls[0][1]["GH_TOKEN"], "tok_secret_123")

    def test_creates_main_release_and_strips_github_token(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner(is_private=True, release_exists=False)
            uploaded = pr.publish_private_release(
                release_apk=rel,
                debug_apk=dbg,
                tag_prefix="lab-qnn",
                asset_prefix="kitsunescan-lab-qnnExperimental",
                source_repo="sirarikako/KitsuneScan.Lab.Android",
                ref="refs/heads/main",
                sha="c" * 40,
                run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/3",
                signing_mode="fixed",
                env={
                    "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                    "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                    "GITHUB_TOKEN": "public_token",
                },
                runner=runner,
            )
            self.assertTrue(uploaded)
            self.assertEqual([c[0][:3] for c in runner.calls], [
                ["gh", "api", "repos/owner/secret-builds"],
                ["gh", "release", "view"],
                ["gh", "release", "create"],
            ])
            create_cmd = runner.calls[2][0]
            self.assertIn("lab-qnn-main", create_cmd)
            self.assertIn("--latest", create_cmd)
            self.assertNotIn("--prerelease", create_cmd)
            self.assertTrue(any(a.endswith("kitsunescan-lab-qnnExperimental-release.apk") for a in create_cmd))
            self.assertTrue(any(a.endswith("kitsunescan-lab-qnnExperimental-debug.apk") for a in create_cmd))
            self.assertTrue(any(a.endswith("kitsunescan-lab-qnnExperimental-sha256.txt") for a in create_cmd))

    def test_updates_existing_dev_release_with_clobber(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner(is_private=True, release_exists=True)
            uploaded = pr.publish_private_release(
                release_apk=rel,
                debug_apk=dbg,
                tag_prefix="lab-qnn",
                asset_prefix="kitsunescan-lab-qnnExperimental",
                source_repo="sirarikako/KitsuneScan.Lab.Android",
                ref="refs/pull/14/merge",
                source_ref="PR #14 (refs/heads/feat/qnn-test)",
                sha="d" * 40,
                run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/4",
                signing_mode="ephemeral",
                version_name="0.2.8-engine-contract+b34.ddddddd",
                version_code="350",
                env={
                    "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                    "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                },
                runner=runner,
            )
            self.assertTrue(uploaded)
            self.assertEqual([c[0][:3] for c in runner.calls], [
                ["gh", "api", "repos/owner/secret-builds"],
                ["gh", "release", "view"],
                ["gh", "release", "edit"],
                ["gh", "release", "upload"],
            ])
            edit_cmd = runner.calls[2][0]
            self.assertIn("lab-qnn-dev", edit_cmd)
            self.assertIn("--prerelease", edit_cmd)
            self.assertIn(
                "Lab QNN Experimental (dev · v0.2.8-engine-contract+b34.ddddddd · vc350)",
                edit_cmd,
            )
            self.assertIn("--clobber", runner.calls[3][0])

    def test_redacts_secrets_in_errors(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner(is_private=True, release_exists=False, fail_create=True)
            with self.assertRaises(RuntimeError) as ctx:
                pr.publish_private_release(
                    release_apk=rel,
                    debug_apk=dbg,
                    tag_prefix="lab-qnn",
                    asset_prefix="kitsunescan-lab-qnnExperimental",
                    source_repo="sirarikako/KitsuneScan.Lab.Android",
                    ref="refs/heads/main",
                    sha="e" * 40,
                    run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/5",
                    signing_mode="fixed",
                    env={
                        "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                        "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                    },
                    runner=runner,
                )
            msg = str(ctx.exception)
            self.assertNotIn("tok_secret_123", msg)
            self.assertNotIn("secret-builds", msg)
            self.assertIn("initial commit", msg)

    def test_rejects_invalid_repo_slug_without_leaking(self):
        with self.assertRaises(ValueError) as ctx:
            pr.validate_repo_slug("https://github.com/owner/secret-builds")
        self.assertNotIn("secret-builds", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
