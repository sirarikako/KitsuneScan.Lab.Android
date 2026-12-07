import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import private_release as pr


class FakeRunner:
    def __init__(
        self,
        *,
        is_private=True,
        release_exists=False,
        existing_name="Lab QNN Experimental (pr-14 · v0.2.8-engine-contract+b34.aaaaaaa · vc350)",
        existing_body="- Version: `0.2.8-engine-contract+b34.aaaaaaa` (versionCode `350`)",
        fail_create=False,
    ):
        self.is_private = is_private
        self.release_exists = release_exists
        self.existing_name = existing_name
        self.existing_body = existing_body
        self.fail_create = fail_create
        self.calls = []
        self.captured_notes = ""
        self.captured_checksums = ""

    def __call__(self, cmd, env):
        self.calls.append((list(cmd), dict(env)))
        for idx, arg in enumerate(cmd):
            if arg == "--notes-file" and idx + 1 < len(cmd):
                self.captured_notes = Path(cmd[idx + 1]).read_text(encoding="utf-8")
            if arg.endswith("-sha256.txt") and Path(arg).is_file():
                self.captured_checksums = Path(arg).read_text(encoding="utf-8")
        if cmd[:2] == ["gh", "api"]:
            return subprocess.CompletedProcess(
                cmd, 0, stdout=json.dumps({"private": self.is_private}), stderr=""
            )
        if cmd[:3] == ["gh", "release", "view"]:
            if self.release_exists:
                payload = {
                    "tagName": "lab-qnn-pr-14",
                    "name": self.existing_name,
                    "body": self.existing_body,
                }
                return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(payload), stderr="")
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
    def test_pr_channel_isolation_and_rejects_branch(self):
        self.assertEqual(pr.resolve_release_target("lab-qnn", "refs/pull/1/merge")[0], "lab-qnn-pr-1")
        self.assertEqual(pr.resolve_release_target("lab-qnn", "refs/pull/2/merge")[0], "lab-qnn-pr-2")
        with self.assertRaises(ValueError):
            pr.resolve_release_target("lab-qnn", "refs/heads/feature")

    def _make_apks(self, root: Path):
        rel = root / "app-qnnExperimental-release.apk"
        dbg = root / "app-qnnExperimental-debug.apk"
        rel.write_bytes(b"fake-release-apk-bytes")
        dbg.write_bytes(b"fake-debug-apk-bytes")
        return rel, dbg

    def test_skips_when_secrets_missing_and_optional(self):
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

    def test_fails_when_delivery_required_and_both_secrets_missing(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner()
            with self.assertRaisesRegex(ValueError, "delivery is required"):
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
                    version_code="370",
                    require_delivery=True,
                    env={},
                    runner=runner,
                )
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

    def test_refuses_ephemeral_signing_when_fixed_signing_required(self):
        with tempfile.TemporaryDirectory() as tmp:
            rel, dbg = self._make_apks(Path(tmp))
            runner = FakeRunner()
            with self.assertRaisesRegex(ValueError, "fixed signing is required"):
                pr.publish_private_release(
                    release_apk=rel,
                    debug_apk=dbg,
                    tag_prefix="lab-qnn",
                    asset_prefix="kitsunescan-lab-qnnExperimental",
                    source_repo="sirarikako/KitsuneScan.Lab.Android",
                    ref="refs/pull/14/merge",
                    sha="a" * 40,
                    run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/1",
                    signing_mode="ephemeral",
                    version_code="380",
                    require_delivery=True,
                    require_fixed_signing=True,
                    env={
                        "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                        "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                    },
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
                    version_code="360",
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

    def test_creates_main_release_and_records_dual_shas(self):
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
                build_sha="c" * 40,
                run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/3",
                signing_mode="fixed",
                version_name="0.2.8-engine-contract+b37.ccccccc",
                version_code="380",
                require_delivery=True,
                require_fixed_signing=True,
                env={
                    "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                    "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                    "GITHUB_TOKEN": "public_token",
                },
                runner=runner,
            )
            self.assertTrue(uploaded)
            self.assertEqual(
                [c[0][:3] for c in runner.calls],
                [
                    ["gh", "api", "repos/owner/secret-builds"],
                    ["gh", "release", "view"],
                    ["gh", "release", "create"],
                ],
            )
            create_cmd = runner.calls[2][0]
            self.assertIn("lab-qnn-main", create_cmd)
            self.assertIn("--latest", create_cmd)
            self.assertNotIn("--prerelease", create_cmd)
            self.assertIn("Source commit SHA", runner.captured_notes)
            self.assertIn("Built checkout SHA", runner.captured_notes)
            self.assertIn(f"source_sha={'c' * 40}", runner.captured_checksums)
            self.assertIn(f"build_sha={'c' * 40}", runner.captured_checksums)

    def test_updates_existing_pr_release_uploads_before_edit_and_records_pr_and_build_sha(self):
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
                build_sha="9" * 40,
                run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/4",
                signing_mode="fixed",
                version_name="0.2.8-engine-contract+b36.ddddddd",
                version_code="370",
                require_delivery=True,
                require_fixed_signing=True,
                env={
                    "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                    "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                },
                runner=runner,
            )
            self.assertTrue(uploaded)
            self.assertEqual(
                [c[0][:3] for c in runner.calls],
                [
                    ["gh", "api", "repos/owner/secret-builds"],
                    ["gh", "release", "view"],
                    ["gh", "release", "upload"],
                    ["gh", "release", "edit"],
                ],
            )
            self.assertIn("--clobber", runner.calls[2][0])
            edit_cmd = runner.calls[3][0]
            self.assertIn("lab-qnn-pr-14", edit_cmd)
            self.assertIn("--prerelease", edit_cmd)
            self.assertIn(
                "Lab QNN Experimental (pr-14 · v0.2.8-engine-contract+b36.ddddddd · vc370)",
                edit_cmd,
            )
            self.assertIn(f"`{'d' * 40}`", runner.captured_notes)
            self.assertIn(f"`{'9' * 40}`", runner.captured_notes)
            self.assertIn(f"source_sha={'d' * 40} build_sha={'9' * 40}", runner.captured_checksums)

    def test_refuses_downgrade_or_equal_version_code(self):
        for incoming in ("340", "350"):
            with self.subTest(incoming=incoming):
                with tempfile.TemporaryDirectory() as tmp:
                    rel, dbg = self._make_apks(Path(tmp))
                    runner = FakeRunner(is_private=True, release_exists=True)
                    with self.assertRaisesRegex(RuntimeError, "not newer than existing versionCode 350"):
                        pr.publish_private_release(
                            release_apk=rel,
                            debug_apk=dbg,
                            tag_prefix="lab-qnn",
                            asset_prefix="kitsunescan-lab-qnnExperimental",
                            source_repo="sirarikako/KitsuneScan.Lab.Android",
                            ref="refs/pull/14/merge",
                            sha="d" * 40,
                            run_url="https://github.com/sirarikako/KitsuneScan.Lab.Android/actions/runs/4",
                            signing_mode="fixed",
                            version_name="0.2.8-engine-contract+b33.ddddddd",
                            version_code=incoming,
                            require_delivery=True,
                            require_fixed_signing=True,
                            env={
                                "PRIVATE_RELEASE_TOKEN": "tok_secret_123",
                                "PRIVATE_RELEASE_REPO": "owner/secret-builds",
                            },
                            runner=runner,
                        )
                    self.assertEqual(
                        [c[0][:3] for c in runner.calls],
                        [
                            ["gh", "api", "repos/owner/secret-builds"],
                            ["gh", "release", "view"],
                        ],
                    )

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
                    version_code="380",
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
