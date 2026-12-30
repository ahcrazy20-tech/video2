"""Resolve exact public model file metadata; never download large weights."""
import hashlib
import json
import re
import urllib.parse
import urllib.request

BASE = "https://huggingface.co"
SHA = re.compile(r"^[0-9a-f]{64}$")
REV = re.compile(r"^[0-9a-f]{40}$")


def get(url, limit=2_000_000):
    with urllib.request.urlopen(url, timeout=30) as response:
        raw = response.read(limit + 1)
        if len(raw) > limit:
            raise ValueError("metadata exceeds size bound")
        return raw


def manifest(repo, paths, revision=None):
    info = json.loads(get(f"{BASE}/api/models/{repo}"))
    revision = revision or info["sha"]
    if not REV.fullmatch(revision):
        raise ValueError("invalid repository revision")
    entries = {}
    for path in paths:
        parent = path.rpartition("/")[0]
        suffix = f"/{parent}" if parent else ""
        listing = json.loads(get(f"{BASE}/api/models/{repo}/tree/{revision}{suffix}?expand=true"))
        matches = [f for f in listing if f.get("path") == path and f.get("type") == "file"]
        if len(matches) != 1:
            raise ValueError(f"missing or ambiguous {path}")
        f = matches[0]
        size = f["size"]
        if not isinstance(size, int) or size <= 0:
            raise ValueError("invalid file size")
        url = f"{BASE}/{repo}/resolve/{revision}/{urllib.parse.quote(path)}"
        if f.get("lfs"):
            digest = f["lfs"]["oid"]
            if f["lfs"]["size"] != size:
                raise ValueError("inconsistent LFS size")
        else:
            contents = get(url, 2_000_000)
            if len(contents) != size:
                raise ValueError("size mismatch")
            digest = hashlib.sha256(contents).hexdigest()
        if not SHA.fullmatch(digest):
            raise ValueError("invalid SHA-256")
        entries[path] = dict(bytes=size, sha256=digest, url=url)
    return dict(repo=repo, revision=revision, files=entries)


def main():
    voice = manifest("mohammedaly22/VoiceTut-TTS-GGUF", ["voicetut-tts-q8_0.gguf"],
                     "2570789589759d14a56e45e16ef48a990f92ea8f")
    expected = voice["files"]["voicetut-tts-q8_0.gguf"]
    if expected["bytes"] != 1350264224 or expected["sha256"] != "995a1fc8973cf376b490231aa107bd22ab1f5da003e89d11ada48f6d5058f67a":
        raise ValueError("VoiceTut published pin mismatch")
    print(json.dumps({"voicetut": voice}, indent=2), flush=True)
    habibi = manifest("trklou/audio.cpp", ["habibi-egy/habibi-egy-orig.gguf", "habibi-egy/vocab.txt"])
    print(json.dumps({"habibi": habibi}, indent=2), flush=True)
    with open("egyptian-model-pins.json", "w", encoding="utf-8") as out:
        json.dump({"voicetut": voice, "habibi": habibi}, out, indent=2)


if __name__ == "__main__":
    main()
