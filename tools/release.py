"""Uploads the built jars to Modrinth.

The token is read from the MODRINTH_TOKEN environment variable or from ~/.gradle/gradle.properties.
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request
import uuid
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "tests"))
from run import VERSIONS, mod_jar  # noqa: E402

API = "https://api.modrinth.com/v2"
PROJECT = "pWxTsF2R"
FABRIC_API = "P7dR8mSH"


def token():
    if os.environ.get("MODRINTH_TOKEN"):
        return os.environ["MODRINTH_TOKEN"]
    properties = Path.home() / ".gradle" / "gradle.properties"
    match = re.search(r"^\s*MODRINTH_TOKEN\s*=\s*(\S+)", properties.read_text(encoding="utf-8"), re.M) if properties.exists() else None
    if not match:
        raise SystemExit("MODRINTH_TOKEN isn't set")
    return match.group(1)


def call(method, path, body=None, content_type=None):
    headers = {"User-Agent": "ravineclaw/ping-equalizer"}
    if method != "GET":
        headers["Authorization"] = token()
    if content_type:
        headers["Content-Type"] = content_type
    try:
        with urllib.request.urlopen(urllib.request.Request(API + path, data=body, method=method, headers=headers)) as response:
            return json.loads(response.read())
    except urllib.error.HTTPError as error:
        raise SystemExit(f"Modrinth answered {error.code}: {error.read().decode(errors='replace')}")


def changelog(notes, family):
    """The notes for one family. Those under a heading like "### 26.x" are only for that one and come first."""
    common, *rest = re.split(r"^### (.+)\n", notes, flags=re.M)
    own = dict(zip(rest[::2], rest[1::2])).get(family, "")
    return "\n".join(part.strip() for part in (own, common) if part.strip())


def upload(jar, number, family, notes):
    data = {
        "project_id": PROJECT,
        "name": f"Ravenclaw's Ping Equalizer {number}",
        "version_number": number,
        "changelog": notes,
        "dependencies": [{"project_id": FABRIC_API, "dependency_type": "required"}],
        "game_versions": VERSIONS[family],
        "version_type": "release",
        "loaders": ["fabric"],
        "featured": False,
        "file_parts": ["file"],
        "primary_file": "file",
    }
    boundary = uuid.uuid4().hex
    line = "\r\n"
    body = line.join([
        f"--{boundary}", 'Content-Disposition: form-data; name="data"', "", json.dumps(data),
        f"--{boundary}", f'Content-Disposition: form-data; name="file"; filename="{jar.name}"', "Content-Type: application/java-archive", "", "",
    ]).encode() + jar.read_bytes() + f"{line}--{boundary}--{line}".encode()
    return call("POST", "/version", body, f"multipart/form-data; boundary={boundary}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("notes", type=Path, help="Markdown file with the changelog. Entries under a heading like '### 26.x' are only used for that jar")
    parser.add_argument("families", nargs="*", metavar="family", help=f"what to upload: {', '.join(VERSIONS)} (default: all)")
    parser.add_argument("--dry-run", action="store_true", help="show what would be uploaded")
    options = parser.parse_args()
    families = options.families or list(VERSIONS)
    if set(families) - set(VERSIONS):
        parser.error(f"choose from {', '.join(VERSIONS)}")

    notes = options.notes.read_text(encoding="utf-8")
    published = {version["version_number"] for version in call("GET", f"/project/{PROJECT}/version")}
    releases = []
    for family in families:
        jar = mod_jar(family)
        number = jar.stem.split("-", 1)[1]
        if number in published:
            raise SystemExit(f"{number} is already on Modrinth")
        releases.append((jar, number, family, changelog(notes, family)))
    for jar, number, family, text in releases:
        print(f"{jar.name} for {', '.join(VERSIONS[family])}\n{text}\n")
        if not options.dry_run:
            print(f"uploaded as https://modrinth.com/mod/{PROJECT}/version/{upload(jar, number, family, text)['id']}\n")


if __name__ == "__main__":
    main()
