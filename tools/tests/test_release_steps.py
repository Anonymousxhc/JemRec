"""The workflow steps that decide on a release, run as GitHub runs them:
release.yml's decide, checked and publish steps and build.yml's version step, each
taken from its workflow file and run with the shell GitHub gives it - `bash
--noprofile --norc -eo pipefail` for a step that names `shell: bash`, `bash -e`
for one that names none (docs.github.com, workflow syntax,
jobs.<job_id>.steps[*].shell) - in a git repository of one commit, with a stand-in gh answering as
gh 2.106.1 did on 2026-12-07: the REST "release by tag" leaving drafts out
and saying "(HTTP 404)" for none, `gh release view` seeing drafts and saying
"release not found" for none, and a connection error for GitHub not reached.
What 1.16.1 changed: a version released under either spelling (1.16.1 or
v1.16.1), GitHub not reached never read as "not released", a draft made by
hand never given a second release beside it, and no version in
gradle.properties said as such."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]

# The stand-in gh. GH_STATE holds a line "<tag> <kind>" for each release:
# apk (published, with its APK), noapk (published, without it) or draft;
# "runs <kind>" is what gh api says of build.yml's push run on the commit
# the checked step asks about, as its --jq would print it: success or
# failure (completed success, completed failure), running (in_progress
# null); or "* unreached" for GitHub not reached. Every call is logged to GH_LOG.
GH = r"""#!/bin/sh
echo "gh $*" >>"$GH_LOG"
if grep -qx '\* unreached' "$GH_STATE"; then
  echo 'Get "https://api.github.com/x": dial tcp: lookup api.github.com: no such host' >&2
  exit 1
fi
kind_of() { awk -v t="$1" '$1 == t { print $2 }' "$GH_STATE"; }
case "$1" in
  api)
    case "$2" in
      */actions/workflows/build.yml/runs?*)
        case $(kind_of runs) in
          success) echo "completed success" ;;
          failure) echo "completed failure" ;;
          running) echo "in_progress null" ;;
          *) echo '{"message":"Not Found","status":"404"}'; echo "gh: Not Found (HTTP 404)" >&2; exit 1 ;;
        esac ;;
      *)
        tag=${2##*/}
        case $(kind_of "$tag") in
          apk) echo "jemrec-${tag#v}.apk" ;;
          noapk) [ "$3" = --silent ] || echo SHA256SUMS ;;
          *) echo '{"message":"Not Found","status":"404"}'; echo "gh: Not Found (HTTP 404)" >&2; exit 1 ;;
        esac ;;
    esac ;;
  release)
    if [ "$2" = view ]; then
      case $(kind_of "$3") in
        draft) echo draft ;;
        apk|noapk) echo published ;;
        *) echo "release not found" >&2; exit 1 ;;
      esac
    fi ;;
esac
"""


def run_block(workflow, marker):
    """The `run: |` block of the step whose lines include [marker], and
    the command GitHub runs it with: its `shell: bash`'s, or with none the
    default's (the module's docstring). The publish step names none, and was
    run here with pipefail that GitHub does not give it (review round 2)."""
    lines = (REPO / ".github/workflows" / workflow).read_text().splitlines()
    at = next(i for i, line in enumerate(lines) if marker in line)
    dash = next(i for i in range(at, -1, -1) if lines[i].lstrip().startswith("- "))
    step_indent = len(lines[dash]) - len(lines[dash].lstrip())
    end = next((i for i in range(dash + 1, len(lines)) if lines[i].strip()
                and len(lines[i]) - len(lines[i].lstrip()) <= step_indent), len(lines))
    named = any(re.match(r"\s+(- )?shell: bash\s*$", lines[i]) for i in range(dash, end))
    shell = ["bash", "--noprofile", "--norc", "-eo", "pipefail"] if named else ["bash", "-e"]
    start = next(i for i in range(at, len(lines)) if re.match(r"\s+run: \|$", lines[i]))
    indent, body = None, []
    for line in lines[start + 1:]:
        if not line.strip():
            body.append("")
            continue
        n = len(line) - len(line.lstrip())
        if indent is None:
            indent = n
        if n < indent:
            break
        body.append(line[indent:])
    return "\n".join(body) + "\n", shell


class Shells(unittest.TestCase):
    def test_each_step_runs_with_the_shell_github_gives_it(self):
        self.assertEqual(run_block("release.yml", "Decide what to release")[1][-2:], ["-eo", "pipefail"])
        self.assertEqual(run_block("release.yml", "Publish the release")[1], ["bash", "-e"])


class Steps(unittest.TestCase):
    def run_step(self, workflow, marker, releases, env=None, version="1.16.1", files=None):
        """The step's exit status, what it wrote to GITHUB_OUTPUT, what it
        printed, and the gh calls it made. [files] maps paths in the
        checkout to the contents they start with."""
        with tempfile.TemporaryDirectory() as t:
            tmp = Path(t)
            bin_ = tmp / "bin"
            bin_.mkdir()
            (bin_ / "gh").write_text(GH)
            (bin_ / "gh").chmod(0o755)
            work = tmp / "work"
            (work / "tools").mkdir(parents=True)
            (work / "tools/released.sh").write_text((REPO / "tools/released.sh").read_text())
            (work / "tools/released.sh").chmod(0o755)
            (work / "gradle.properties").write_text(f"jemrecVersionName={version}\n" if version else "org=1\n")
            for name, content in (files or {}).items():
                (work / name).parent.mkdir(parents=True, exist_ok=True)
                (work / name).write_text(content)

            def git(*args):
                return subprocess.run(["git", "-c", "user.email=a@b", "-c", "user.name=a", *args], cwd=work,
                                      check=True, capture_output=True, text=True).stdout.strip()

            git("init", "-q")
            git("add", ".")
            git("commit", "-qm", "x")
            sha = git("rev-parse", "HEAD")
            git("update-ref", "refs/remotes/origin/main", sha)
            (tmp / "state").write_text("".join(f"{tag} {kind}\n" for tag, kind in releases.items()))
            out, log = tmp / "out", tmp / "gh.log"
            out.write_text("")
            log.write_text("")
            script = tmp / "step.sh"
            block, shell = run_block(workflow, marker)
            script.write_text(block)
            full = dict(os.environ, PATH=f"{bin_}{os.pathsep}{os.environ['PATH']}", GITHUB_OUTPUT=str(out),
                        GITHUB_SHA=sha, GITHUB_REPOSITORY="jemcik/JemRec", GH_LOG=str(log), GH_STATE=str(tmp / "state"),
                        GITHUB_REF_TYPE="branch", GITHUB_REF_NAME="main", GITHUB_EVENT_NAME="push",
                        TAG="1.16.1", SHA=sha, VERSION="1.16.1")
            full.update(env or {})
            done = subprocess.run([*shell, str(script)], cwd=work,
                                  env=full, capture_output=True, text=True)
            return done.returncode, out.read_text().strip(), done.stdout + done.stderr, log.read_text()


HAND_TAG = {"GITHUB_REF_TYPE": "tag", "GITHUB_REF_NAME": "1.16.1"}
HAND_V_TAG = {"GITHUB_REF_TYPE": "tag", "GITHUB_REF_NAME": "v1.16.1"}


class Decide(Steps):
    def decide(self, releases, env=None, version="1.16.1"):
        return self.run_step("release.yml", "id: decide", releases, env, version)

    def test_a_merge_of_a_released_version_releases_nothing(self):
        code, output, said, _ = self.decide({"1.16.1": "apk"})
        self.assertEqual((code, output), (0, ""))
        self.assertIn("1.16.1 is already released", said)

    def test_a_merge_of_a_version_released_as_v_releases_nothing(self):
        code, output, _, _ = self.decide({"v1.16.1": "apk"})
        self.assertEqual((code, output), (0, ""))

    def test_a_merge_of_a_new_version_releases_it(self):
        code, output, _, _ = self.decide({})
        self.assertEqual(code, 0)
        self.assertIn("tag=1.16.1", output)

    def test_a_release_without_its_apk_is_finished(self):
        code, output, _, _ = self.decide({"1.16.1": "noapk"})
        self.assertIn("tag=1.16.1", output)

    def test_a_draft_is_not_a_release(self):
        # The publish step stops at it (Publish).
        code, output, _, _ = self.decide({"1.16.1": "draft"})
        self.assertIn("tag=1.16.1", output)

    def test_github_not_reached_stops_the_run(self):
        code, output, said, _ = self.decide({"*": "unreached"})
        self.assertEqual((code, output), (1, ""))
        self.assertIn("::error::Could not tell whether 1.16.1 is released", said)

    def test_no_version_is_said_as_such(self):
        code, output, said, gh = self.decide({}, version=None)
        self.assertEqual((code, output), (1, ""))
        self.assertIn("has no jemrecVersionName", said)
        self.assertEqual(gh, "")

    def test_a_hand_tag_of_a_released_version_builds_nothing(self):
        for env, releases in ((HAND_TAG, {"1.16.1": "apk"}), (HAND_TAG, {"v1.16.1": "apk"}),
                              (HAND_V_TAG, {"1.16.1": "apk"}), (HAND_V_TAG, {"v1.16.1": "apk"})):
            with self.subTest(tag=env["GITHUB_REF_NAME"], released=next(iter(releases))):
                code, output, said, _ = self.decide(releases, env)
                self.assertEqual((code, output), (0, ""))
                self.assertIn("already released with its APK", said)

    def test_a_hand_tag_of_a_new_version_builds_it(self):
        code, output, _, _ = self.decide({}, HAND_V_TAG)
        self.assertEqual(code, 0)
        self.assertIn("tag=v1.16.1", output)

    def test_a_hand_tag_with_github_not_reached_stops_the_run(self):
        code, output, said, _ = self.decide({"*": "unreached"}, HAND_TAG)
        self.assertEqual((code, output), (1, ""))
        self.assertIn("::error::Could not tell", said)


class Publish(Steps):
    def publish(self, releases, tag="1.16.1"):
        code, _, said, gh = self.run_step("release.yml", "name: Publish the release", releases, {"TAG": tag})
        return code, said, gh

    def test_no_release_yet_is_made_then_given_its_apk(self):
        code, _, gh = self.publish({})
        self.assertEqual(code, 0)
        self.assertIn("gh release create 1.16.1 --target", gh)
        self.assertIn("gh release upload 1.16.1", gh)

    def test_a_release_there_gets_its_apk(self):
        code, said, gh = self.publish({"1.16.1": "noapk"})
        self.assertEqual(code, 0)
        self.assertIn("exists already: the APK goes to it", said)
        self.assertNotIn("release create", gh)
        self.assertIn("gh release upload 1.16.1", gh)

    def test_a_draft_made_by_hand_stops_it(self):
        code, said, gh = self.publish({"1.16.1": "draft"})
        self.assertEqual(code, 1)
        self.assertIn("::error::'1.16.1' is a draft release, made by hand", said)
        self.assertNotIn("release create", gh)
        self.assertNotIn("release upload", gh)

    def test_a_release_under_the_other_spelling_stops_it(self):
        for tag, releases in (("1.16.1", {"v1.16.1": "noapk"}), ("v1.16.1", {"1.16.1": "draft"})):
            with self.subTest(tag=tag):
                code, said, gh = self.publish(releases, tag)
                self.assertEqual(code, 1)
                self.assertIn("release of 1.16.1 exists as", said)
                self.assertNotIn("release create", gh)
                self.assertNotIn("release upload", gh)

    def test_github_not_reached_stops_it(self):
        code, said, gh = self.publish({"*": "unreached"})
        self.assertEqual(code, 1)
        self.assertIn("::error::Could not tell", said)
        self.assertNotIn("release create", gh)
        self.assertNotIn("release upload", gh)


class Checked(Steps):
    """release.yml's checked: the release goes on only when build.yml passed."""

    def checked(self, runs):
        return self.run_step("release.yml", "name: Wait for build.yml on this commit", runs)

    def test_a_passed_build_goes_on(self):
        code, _, said, gh = self.checked({"runs": "success"})
        self.assertEqual(code, 0)
        self.assertIn("build.yml passed on", said)
        self.assertIn("actions/workflows/build.yml/runs?head_sha=", gh)

    def test_a_failed_build_stops_the_release(self):
        code, _, said, _ = self.checked({"runs": "failure"})
        self.assertEqual(code, 1)
        self.assertIn("::error::build.yml on", said)
        self.assertIn("ended completed failure: not released", said)

    def test_github_not_reached_stops_the_run(self):
        code, _, said, _ = self.checked({"*": "unreached"})
        self.assertEqual(code, 1)
        self.assertIn("::error::Could not tell how build.yml is doing", said)
        self.assertIn("no such host", said)


class Unsigned(Steps):
    """release.yml's Refuse to publish an APK that is not signed."""

    def unsigned(self, files=None):
        return self.run_step("release.yml", "name: Refuse to publish an APK that is not signed", {}, files=files)

    def test_no_apk_directory_stops_the_release(self):
        code, _, said, _ = self.unsigned()
        self.assertEqual(code, 1)
        self.assertIn("::error::app/build/outputs/apk/release/app-release.apk is missing", said)
        self.assertIn("app/build/outputs/apk/release was not created", said)

    def test_an_unsigned_apk_is_listed_and_stops_the_release(self):
        code, _, said, _ = self.unsigned({"app/build/outputs/apk/release/app-release-unsigned.apk": "x"})
        self.assertEqual(code, 1)
        self.assertIn("::error::app/build/outputs/apk/release/app-release.apk is missing", said)
        self.assertIn("app-release-unsigned.apk", said)
        self.assertNotIn("was not created", said)


class Version(Steps):
    """build.yml's version: whether R8 runs again."""

    def version(self, releases, event="push"):
        code, output, said, _ = self.run_step("build.yml", "id: released", releases, {"GITHUB_EVENT_NAME": event})
        return code, output, said

    def test_released(self):
        self.assertEqual(self.version({"1.16.1": "apk"})[:2], (0, "unreleased=false"))
        self.assertEqual(self.version({"v1.16.1": "apk"})[:2], (0, "unreleased=false"))
        self.assertIn("has a release with its APK: yes", self.version({"1.16.1": "apk"})[2])

    def test_not_released(self):
        code, output, said = self.version({"1.16.1": "draft"})
        self.assertEqual((code, output), (0, "unreleased=true"))
        self.assertIn("has a release with its APK: no", said)

    def test_github_not_reached_runs_r8_again_said(self):
        code, output, said = self.version({"*": "unreached"})
        self.assertEqual((code, output), (0, "unreleased=true"))
        self.assertIn("has a release with its APK: could not tell", said)
        self.assertIn("::warning::Could not tell", said)

    def test_a_run_by_hand_runs_r8_again(self):
        self.assertEqual(self.version({"1.16.1": "apk"}, "workflow_dispatch")[:2], (0, "unreleased=true"))


if __name__ == "__main__":
    unittest.main()
