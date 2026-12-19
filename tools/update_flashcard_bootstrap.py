"""Embed verified Web flashcard data, never private/custom decks. No network."""

from argparse import ArgumentParser
import hashlib
import json
from pathlib import Path
import re

TARGET = Path(__file__).resolve().parents[1] / "app/src/main/assets/flashcards.html"


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True).encode("utf-8")).hexdigest()


def embed(source, expected_sha, target=TARGET):
    raw = source.read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected_sha.lower():
        raise ValueError("Unexpected source SHA-256")
    catalog = json.loads(raw)
    revision = catalog.pop("revision")
    if catalog.get("version") != 1 or digest(catalog) != revision:
        raise ValueError("Unexpected source schema or revision")
    catalog["decks"] = [d for d in catalog["decks"] if d["source"] == "meta" and d["id"].startswith("meta:pvpoke:")]
    if not catalog["decks"]:
        raise ValueError("No public preset decks")
    catalog["revision"] = digest(catalog)
    payload = json.dumps(catalog, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
    html, count = re.subn(
        r"window\.FLASHCARD_BOOTSTRAP=[^\r\n]*?;</script>",
        lambda _: "window.FLASHCARD_BOOTSTRAP=" + payload + ";</script>",
        target.read_text(encoding="utf-8"),
    )
    if count != 1:
        raise ValueError("Expected exactly one embedded bootstrap")
    target.write_text(html, encoding="utf-8")
    return catalog["revision"]


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("--sha256", required=True)
    args = parser.parse_args()
    print(embed(args.source, args.sha256))
