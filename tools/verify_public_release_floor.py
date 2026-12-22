"""Release preparation guard. Read paginated GitHub release metadata from stdin."""
import json
import os
import re
import sys

MAX_VERSION = 2_100_000_000


def version(value):
    if not isinstance(value, str) or not re.fullmatch(r"[1-9][0-9]{0,9}", value):
        raise ValueError("versionCode must be an explicit positive integer")
    number = int(value)
    if number > MAX_VERSION:
        raise ValueError("versionCode exceeds the Android limit")
    return number


def public_floor(pages):
    if not isinstance(pages, list) or not pages or not all(isinstance(p, list) for p in pages):
        raise ValueError("Release inventory is incomplete or invalid")
    numbers = []
    for page in pages:
        for release in page:
            if not isinstance(release, dict) or type(release.get("draft")) is not bool:
                raise ValueError("Release metadata is invalid")
            if release["draft"]:
                continue
            assets = release.get("assets")
            if not isinstance(assets, list) or not all(
                isinstance(a, dict) and isinstance(a.get("name"), str) and a["name"].strip()
                for a in assets):
                raise ValueError("Release asset metadata is invalid")
            names = {a["name"] for a in assets}
            if any(name.strip().lower().endswith(".apk") and name != "PokemonIVReader-signed.apk"
                   for name in names):
                raise ValueError("Published APK filename is unverified")
            if "PokemonIVReader-signed.apk" not in names:
                continue
            # Even a partial release with the APK can be installed. Count it.
            tag = release.get("tag_name")
            body = release.get("body")
            if not isinstance(tag, str) or not isinstance(body, str):
                raise ValueError("Published APK versionCode is unverified")
            match = re.match(r"Signed Android reader APK, versionCode ([1-9][0-9]{0,9})\.", body)
            canonical = re.fullmatch(r"v1\.5\.([1-9][0-9]{0,9})", tag)
            if not match and not canonical:
                raise ValueError("Published APK versionCode is unverified")
            # Never lower the floor on contradictory policy-controlled metadata.
            numbers.append(max(version(m[1]) for m in (match, canonical) if m))
    if not numbers:
        raise ValueError("No published signed APK version could be verified")
    return max(numbers)


def check(pages, installed, candidate):
    floor = public_floor(pages)
    if version(candidate) <= max(floor, version(installed)):
        raise ValueError("Candidate versionCode must exceed both the installed and published signed versions")
    return floor


if __name__ == "__main__":
    try:
        floor = check(json.load(sys.stdin), os.environ.get("INSTALLED_VERSION_CODE"), os.environ.get("EXPECTED_VERSION_CODE"))
    except (ValueError, TypeError) as exc:
        print(f"::error::Signed APK preparation stopped: {exc}", file=sys.stderr)
        sys.exit(1)
    print(f"Checked highest published signed versionCode: {floor}")
