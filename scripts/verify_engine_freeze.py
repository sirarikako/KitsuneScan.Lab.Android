"""Pre-tag verification before creating an immutable engine-v* annotated tag in Lab."""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import sys
from typing import Sequence

TAG_RE = re.compile(r"^engine-v(\d+\.\d+\.\d+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?)$")
SHA_RE = re.compile(r"^[0-9a-f]{40}$")
ENGINE_BUILD_PATHS = (
    "engine-android",
    "gradle",
    "build.gradle.kts",
    "gradle.properties",
    "settings.gradle.kts",
)
ENGINE_GRADLE = "engine-android/build.gradle.kts"
VERSION_DEFAULT_RE = re.compile(
    r'^(val engineVersion = providers\.gradleProperty\("engineVersion"\)\.orElse\(")'
    r'([0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?)("\)\.get\(\))$',
    re.MULTILINE,
)
REQUIRED_ARCHIVE_FIELDS = (
    "Owner approval: confirmed",
    "Personal-use license review: confirmed",
    "ARM64 real-device acceptance: passed",
)


class FreezeError(Exception):
    pass


def git(repo: Path, *args: str) -> str:
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


def git_ok(repo: Path, *args: str) -> bool:
    return (
        subprocess.run(
            ["git", "-C", str(repo), *args],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            check=False,
        ).returncode
        == 0
    )


def resolve_main_ref(repo: Path, explicit_main_ref: str = "") -> str:
    if explicit_main_ref:
        if not git_ok(repo, "rev-parse", "--verify", f"{explicit_main_ref}^{{commit}}"):
            raise FreezeError(f"Main ref {explicit_main_ref!r} does not resolve to a commit")
        return explicit_main_ref
    for candidate in ("refs/remotes/origin/main", "refs/heads/main"):
        if git_ok(repo, "rev-parse", "--verify", f"{candidate}^{{commit}}"):
            return candidate
    raise FreezeError("Cannot locate origin/main or local main branch")


def check_tag_absent(repo: Path, tag: str, *, offline: bool) -> None:
    if git_ok(repo, "rev-parse", "--verify", "--quiet", f"refs/tags/{tag}"):
        raise FreezeError(f"Tag {tag} already exists locally")
    if not offline and git_ok(repo, "remote", "get-url", "origin"):
        remote_tags = git(repo, "ls-remote", "--tags", "origin", f"refs/tags/{tag}")
        if remote_tags:
            raise FreezeError(f"Tag {tag} already exists on origin")


def compare_engine_inputs(repo: Path, tested: str, target: str) -> None:
    changed = [
        line
        for line in git(repo, "diff", "--name-only", tested, target, "--", *ENGINE_BUILD_PATHS).splitlines()
        if line.strip()
    ]
    if not changed:
        return
    if changed == [ENGINE_GRADLE]:
        old = git(repo, "show", f"{tested}:{ENGINE_GRADLE}")
        new = git(repo, "show", f"{target}:{ENGINE_GRADLE}")
        old_config, old_count = VERSION_DEFAULT_RE.subn(r"\g<1><version>\g<3>", old)
        new_config, new_count = VERSION_DEFAULT_RE.subn(r"\g<1><version>\g<3>", new)
        old_mode = git(repo, "ls-tree", tested, "--", ENGINE_GRADLE).split()[0]
        new_mode = git(repo, "ls-tree", target, "--", ENGINE_GRADLE).split()[0]
        if old != new and old_mode == new_mode and old_count == new_count == 1 and old_config == new_config:
            return
    raise FreezeError(
        f"Engine source or shared build inputs at {target} differ from tested commit {tested}: {', '.join(changed)}"
    )


def verify_freeze(
    repo: Path,
    *,
    tag: str,
    target: str = "HEAD",
    main_ref: str = "",
    offline: bool = False,
) -> dict[str, str]:
    match = TAG_RE.fullmatch(tag)
    if not match:
        raise FreezeError(f"Invalid engine tag name {tag!r}; expected engine-vX.Y.Z[-prerelease]")
    expected_version = match.group(1)

    check_tag_absent(repo, tag, offline=offline)

    if not git_ok(repo, "rev-parse", "--verify", f"{target}^{{commit}}"):
        raise FreezeError(f"Target {target!r} does not resolve to a valid commit")
    target_sha = git(repo, "rev-parse", f"{target}^{{commit}}")

    resolved_main = resolve_main_ref(repo, main_ref)
    if not git_ok(repo, "merge-base", "--is-ancestor", target_sha, resolved_main):
        raise FreezeError(f"Target commit {target_sha} is not merged into {resolved_main}")

    gradle_contents = git(repo, "show", f"{target_sha}:{ENGINE_GRADLE}")
    version_matches = VERSION_DEFAULT_RE.findall(gradle_contents)
    if len(version_matches) != 1:
        raise FreezeError(f"Expected one default engineVersion declaration in {ENGINE_GRADLE} at {target_sha}")
    actual_version = version_matches[0][1]
    if actual_version != expected_version:
        raise FreezeError(
            f"Default engineVersion {actual_version!r} in {ENGINE_GRADLE} does not match tag {tag} ({expected_version!r})"
        )

    archive_path = f"docs/releases/{tag}.md"
    if not git_ok(repo, "cat-file", "-e", f"{target_sha}:{archive_path}") or git(
        repo, "cat-file", "-t", f"{target_sha}:{archive_path}"
    ) != "blob":
        raise FreezeError(f"Missing acceptance archive {archive_path} at {target_sha}")

    archive_text = git(repo, "show", f"{target_sha}:{archive_path}")
    lines = archive_text.splitlines()
    missing_fields = [field for field in REQUIRED_ARCHIVE_FIELDS if lines.count(field) != 1]
    if missing_fields:
        raise FreezeError(f"Missing confirmed acceptance fields in {archive_path}: {', '.join(missing_fields)}")

    tested = re.findall(r"^Tested engine commit: ([0-9a-f]{40})$", archive_text, re.MULTILINE)
    evidence = re.findall(r"^Acceptance evidence: (\S.*)$", archive_text, re.MULTILINE)
    if len(tested) != 1 or len(evidence) != 1:
        raise FreezeError(
            f"Record exactly one 40-char Tested engine commit and one Acceptance evidence line in {archive_path}"
        )
    tested_sha = tested[0]
    if not SHA_RE.fullmatch(tested_sha) or not git_ok(repo, "cat-file", "-e", f"{tested_sha}^{{commit}}"):
        raise FreezeError(f"Tested engine commit {tested_sha} is not present as a commit in this repository")
    if not git_ok(repo, "merge-base", "--is-ancestor", tested_sha, target_sha):
        raise FreezeError(
            f"Tested engine commit {tested_sha} is not an ancestor of freeze target {target_sha} "
            "(merge Lab PR with Merge commit so tested SHA stays in main history)"
        )

    compare_engine_inputs(repo, tested_sha, target_sha)

    return {
        "tag": tag,
        "target_sha": target_sha,
        "main_ref": resolved_main,
        "engine_version": actual_version,
        "tested_sha": tested_sha,
        "archive": archive_path,
        "evidence": evidence[0],
    }


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True, help="Target annotated tag name, e.g. engine-v1.0.0-rc3")
    parser.add_argument("--target", default="HEAD", help="Commit to tag (default: HEAD)")
    parser.add_argument("--main-ref", default="", help="Main branch ref to verify ancestry against")
    parser.add_argument("--repo", type=Path, default=Path.cwd(), help="Lab repository root")
    parser.add_argument("--offline", action="store_true", help="Skip remote origin tag existence check")
    args = parser.parse_args(argv)

    try:
        result = verify_freeze(
            args.repo,
            tag=args.tag,
            target=args.target,
            main_ref=args.main_ref,
            offline=args.offline,
        )
    except (FreezeError, subprocess.CalledProcessError, ValueError) as exc:
        print(f"Engine freeze check failed: {exc}", file=sys.stderr)
        return 1

    print(
        f"Engine freeze pre-tag check PASSED:\n"
        f"  tag:            {result['tag']}\n"
        f"  target commit:  {result['target_sha']} (ancestor of {result['main_ref']})\n"
        f"  engineVersion:  {result['engine_version']}\n"
        f"  tested commit:  {result['tested_sha']} (ancestor of target, inputs equivalent)\n"
        f"  archive:        {result['archive']}\n"
        f"Next step:\n"
        f"  git tag -a {result['tag']} {result['target_sha']} -m \"Freeze {result['tag']}\"\n"
        f"  git push origin {result['tag']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
