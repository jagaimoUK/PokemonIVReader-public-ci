import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import atexit

import yaml

here = Path(__file__).resolve().parents[1]
# Isolated Git repository; no real remote or signing environment.
test_repo = tempfile.TemporaryDirectory()
atexit.register(test_repo.cleanup)
repo = Path(test_repo.name)
subprocess.run(["git","init","-q",str(repo)],check=True)
subprocess.run(["git","-C",str(repo),"-c","user.name=fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false","commit","--allow-empty","-qm","fixture"],check=True)
safe_env = {"PATH":os.environ["PATH"],"LANG":"C.UTF-8"}
review = yaml.safe_load((here/".github/workflows/android-signed-release.yml").read_text())
steps = {step.get("name"): step for step in review["jobs"]["release"]["steps"]}
names = list(steps)
assert names.index("Check published Android version floor") < names.index("Sign and verify installed-app identity")
head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
# Model a canonical release, historical mismatch, partial release and older pages.
def apk(tag, version, draft=False):
    return {"draft":draft,"tag_name":f"v1.5.{tag}",
            "body":f"Signed Android reader APK, versionCode {version}.",
            "assets":[{"name":"PokemonIVReader-signed.apk"}]}
data = [[apk(1097,1097), apk(79,104), apk(1095,1095)],[apk(1007,1007)]]
data[0].append({"draft":True,"tag_name":"v1.5.2000","assets":[{"name":"PokemonIVReader-signed.apk"}]})
data[0].append({"draft":False,"tag_name":"v1.5.1900","assets":[]})
cases = [
    ("blank installed and candidate lower","", "1096", data, False, "Verify and enter"),
    ("blank installed and candidate equal","", "1097", data, False, "Verify and enter"),
    ("stale installed and candidate lower","1084","1096",data,False,"exceed both"),
    ("stale installed and candidate equal","1084","1097",data,False,"exceed both"),
    ("known installed newer than releases","1100","1098",data,False,"exceed both"),
    ("candidate newer than both","1097","1098",data,True,"1097"),
    ("prerelease on later page also counts","1097","1098",[data[0][1:],data[0][:1]+[{"draft":False,"tag_name":"v1.5.1098","body":"Signed Android reader APK, versionCode 1098.","assets":[{"name":"PokemonIVReader-signed.apk"}]}]],False,"exceed both"),
    ("malformed published asset blocks", "1097", "1098", [data[0]+[{"draft":False,"tag_name":"v1.5.1100","assets":[{}]}]],False,"asset metadata is invalid"),
    ("alternate published APK blocks", "1097", "1098", [data[0]+[{"draft":False,"tag_name":"v1.5.1100","assets":[{"name":"Renamed.APK"}]}]],False,"filename is unverified"),
    ("inventory read failure","1097","1098",None,False,"metadata read failed"),
]
gate_names = ["Verify requested and checked-out release source","Resolve release version","Check published Android version floor"]
with tempfile.TemporaryDirectory() as folder:
    tmp = Path(folder)
    fake = tmp/"gh"
    fake.write_text('#!/bin/bash\nif [[ "$FAKE_RELEASE_FAIL" == 1 ]]; then echo "metadata read failed" >&2; exit 3; fi\ncat "$FAKE_RELEASE_FILE"\n')
    fake.chmod(0o755)
    cwd = repo
    # Keep the source gate in the real isolated Git worktree, then use the exact preparation script in the candidate directory.
    for name,installed,wanted,fixture,passed,marker in cases:
        file = tmp/"pages.json"
        envfile = tmp/"github-env"
        envfile.write_text("")
        file.write_text(json.dumps(fixture))
        env = safe_env | {"INPUT_SOURCE_SHA":head,"GITHUB_SHA":head,"INPUT_INSTALLED":installed,"INPUT_EXPECTED":wanted,
          "INPUT_TAG":"","RUN_NUMBER":"98","GITHUB_ENV":str(envfile),"GITHUB_REPOSITORY":"synthetic/fixture",
          "PATH":f"{tmp}:{os.environ['PATH']}","FAKE_RELEASE_FAIL":str(int(fixture is None)),"FAKE_RELEASE_FILE":str(file)}
        outputs=[]
        for phase in gate_names:
            if envfile.stat().st_size:
                env.update(dict(line.split("=",1) for line in envfile.read_text().splitlines()))
            result = subprocess.run(["bash","-c",steps[phase]["run"]],env=env,cwd=cwd if phase==gate_names[0] else here,text=True,capture_output=True)
            outputs.append(result.stdout+result.stderr)
            if result.returncode:
                break
        assert (not bool(result.returncode)) == passed, (name, outputs)
        assert marker in "".join(outputs),(name,outputs)
        print("PASS",name)

# Replay the exact publishing step with no access to GitHub, secrets or signing.
publish = next(s for n, s in steps.items() if n and n.startswith("Publish new"))
assert "github.triggering_actor == 'jagaimoUK'" in review["jobs"]["release"]["if"]
assert "github.run_attempt == '1'" in review["jobs"]["release"]["if"]
with tempfile.TemporaryDirectory() as folder:
    tmp = Path(folder)
    fake = tmp/"gh"
    fake.write_text("""#!/bin/bash
set -eu
printf '%s\\n' "$*" >> "$FAKE_CALLS"
case "$1:$2" in
  api:--paginate) cat "$FAKE_RELEASE_FILE";;
  api:--method) if [[ "$FAKE_TAG" == conflict ]]; then exit 1; fi; printf '%s\\n' "$FAKE_TAG";;
  release:create) [[ "$*" == *--verify-tag* ]] && [[ "$FAKE_UPLOAD" != fail ]];;
  *) exit 99;;
esac
""")
    fake.chmod(0o755)
    newer = [data[0]+[{"draft":False,"tag_name":"v1.5.1098","body":"","assets":[{"name":"PokemonIVReader-signed.apk"}]}]]
    for case, metadata, tag, upload, passed, count in [
        ("new higher release stops before tag mutation", newer, head, "ok", False, 1),
        ("concurrent tag creation stops before upload", data, "conflict", "ok", False, 2),
        ("response with wrong target stops before upload", data, "a"*40, "ok", False, 2),
        ("checked floor and exact tag target allow upload", data, head, "ok", True, 3),
        ("partial upload requires manual inspection, no rerun", data, head, "fail", False, 3),
    ]:
        (tmp/"metadata").write_text(json.dumps(metadata))
        (tmp/"calls").write_text("")
        env = safe_env | {"PATH":f"{tmp}:{os.environ['PATH']}", "FAKE_RELEASE_FILE":str(tmp/"metadata"),
            "FAKE_CALLS":str(tmp/"calls"), "FAKE_TAG":tag, "FAKE_UPLOAD":upload, "GITHUB_SHA":head, "GITHUB_REPOSITORY":"synthetic/fixture",
            "INSTALLED_VERSION_CODE":"1097", "EXPECTED_VERSION_CODE":"1098", "RELEASE_TAG":"v1.5.1098"}
        run = subprocess.run(["bash","-c",publish["run"]],env=env,cwd=here,text=True,capture_output=True)
        lines = (tmp/"calls").read_text().splitlines()
        assert (run.returncode == 0, len(lines)) == (passed, count), (case, run.stdout, run.stderr, lines)
        if upload == "fail" or tag != head:
            assert "Do not rerun or delete" in run.stdout, (case, run.stdout)
        if count >= 2:
            assert f"sha={head}" in lines[1] and "ref=refs/tags/v1.5.1098" in lines[1]
        print("PASS",case)


# Check the real Resolve workflow step, including that unsafe inputs cannot write GITHUB_ENV.
with tempfile.TemporaryDirectory() as folder:
    envfile = Path(folder)/"github-env"
    resolve = steps["Resolve release version"]["run"]
    for case, installed, wanted, tag, run_number, passed in [
        ("valid auto", "1097", "", "", "98", True),
        ("valid explicit", "1097", "1098", "v1.5.1098", "98", True),
        ("candidate at Android max", "2099999999", "2100000000", "", "98", True),
        ("installed newline", "1097\nOTHER=1", "1098", "", "98", False),
        ("candidate newline", "1097", "1098\nOTHER=1", "", "98", False),
        ("tag newline", "1097", "1098", "v1.5.1098\nOTHER=1", "98", False),
        ("inconsistent tag", "1097", "1098", "v1.5.2000000000", "98", False),
        ("version zero", "1097", "0", "", "98", False),
        ("leading zero", "1097", "01098", "", "98", False),
        ("candidate equal to installed", "1098", "1098", "", "98", False),
        ("candidate over Android max", "1097", "2100000001", "", "98", False),
        ("installed over Android max", "2100000001", "2100000000", "", "98", False),
        ("malformed run number", "1097", "", "", "98+1", False),
        ("overflow auto version", "1097", "", "", "2100000000", False),
        ("empty installed", "", "1098", "", "98", False),
    ]:
        envfile.write_text("")
        env = safe_env | {"INPUT_INSTALLED": installed, "INPUT_EXPECTED": wanted,
            "INPUT_TAG":tag, "RUN_NUMBER":run_number, "GITHUB_ENV":str(envfile)}
        run = subprocess.run(["bash","-c",resolve], env=env, cwd=here, text=True, capture_output=True)
        assert (run.returncode == 0) == passed, (case, run.stdout, run.stderr)
        if passed:
            fields = dict(line.split("=",1) for line in envfile.read_text().splitlines())
            assert len(fields) == 5 and fields["RELEASE_TAG"] == "v1.5."+fields["EXPECTED_VERSION_CODE"]
        else:
            assert envfile.stat().st_size == 0, (case, envfile.read_text())
        print("PASS",case)
