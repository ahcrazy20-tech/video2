#!/usr/bin/env python3
"""Offline A/B ASR scoring for manually verified, authorised source text and SRT outputs.

Do not use ASR WER to grade translation or dubbing meaning. Cue drift is only
computed if the operator confirms an identical, manually checked cue alignment.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import statistics
import unicodedata
from pathlib import Path


def tokens(text: str) -> list[str]:
    # Same normalization for reference/baseline/candidate; preserve numbers and
    # words. Do not remove stop words or normalize dialect into standard Arabic.
    text = unicodedata.normalize("NFKC", text).casefold()
    result = []
    for c in text:
        if unicodedata.category(c).startswith("M") or c == "ـ":
            continue
        try:
            result.append(str(unicodedata.decimal(c)))
            continue
        except (TypeError, ValueError):
            pass
        result.append(c if c.isalnum() else " ")
    return "".join(result).split()


def edit_distance(ref: list[str], hyp: list[str]) -> int:
    prev = list(range(len(hyp) + 1))
    for i, word in enumerate(ref, 1):
        row = [i]
        for j, other in enumerate(hyp, 1):
            row.append(min(prev[j] + 1, row[-1] + 1, prev[j - 1] + (word != other)))
        prev = row
    return prev[-1]


def parse_time(value: str) -> int:
    h, m, s, ms = map(int, re.split(r"[:,.]", value))
    if m > 59 or s > 59 or ms > 999:
        raise ValueError("Invalid SRT time")
    return (h * 3600 + m * 60 + s) * 1000 + ms


TIME = re.compile(r"^(\d+:\d{2}:\d{2}[,.]\d{3})\s*-->\s*(\d+:\d{2}:\d{2}[,.]\d{3})(?:\s+.*)?$")


def read_srt(path: Path) -> list[tuple[int, int, int, str]]:
    cues = []
    text = path.read_text(encoding="utf-8-sig")
    for block in re.split(r"\r?\n\s*\r?\n", text.strip()):
        if not block.strip():
            continue
        lines = block.splitlines()
        if len(lines) < 3 or not lines[0].strip().isdigit():
            raise ValueError(f"Invalid SRT cue in {path.name}")
        times = TIME.fullmatch(lines[1].strip())
        if not times:
            raise ValueError(f"Missing SRT time in {path.name}")
        start, end = map(parse_time, times.groups())
        if end < start:
            raise ValueError(f"Negative cue duration in {path.name}")
        cues.append((int(lines[0]), start, end, " ".join(lines[2:])))
    if len({c[0] for c in cues}) != len(cues):
        raise ValueError(f"Duplicate cue index in {path.name}")
    return cues


def load_track(path: Path):
    if path.suffix.lower() == ".srt":
        cues = read_srt(path)
        return tokens(" ".join(c[3] for c in cues)), cues
    return tokens(path.read_text(encoding="utf-8-sig")), None


def boundary_stats(ref, hyp, aligned: bool):
    if not aligned or ref is None or hyp is None:
        return None
    if [c[0] for c in ref] != [c[0] for c in hyp] or not ref:
        raise ValueError("Aligned timing requires the same ordered cue IDs in both files")
    values = sorted(abs(a[i] - b[i]) for a, b in zip(ref, hyp) for i in (1, 2))
    # nearest rank, with no interpolation that would hide a slow boundary
    p95 = values[(95 * len(values) + 99) // 100 - 1]
    return {"median_abs_ms": statistics.median(values), "p95_abs_ms": p95, "boundaries": len(values)}


def sha(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(64 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def score(reference: Path, output: Path, aligned: bool = False) -> dict:
    words, ref_cues = load_track(reference)
    got, hyp_cues = load_track(output)
    if not words:
        raise ValueError("Reference contains no spoken words; report silence/hallucinations separately")
    errors = edit_distance(words, got)
    return {"reference_words": len(words), "output_words": len(got), "errors": errors,
            "wer_percent": round(100 * errors / len(words), 3),
            "timing": boundary_stats(ref_cues, hyp_cues, aligned),
            "reference_sha256": sha(reference), "output_sha256": sha(output)}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--aligned", action="store_true", help="operator verified cue IDs/segmentation match")
    args = parser.parse_args()
    base = score(args.reference, args.baseline, args.aligned)
    candidate = score(args.reference, args.candidate, args.aligned)
    print(json.dumps({"baseline": base, "candidate": candidate,
                      "delta_wer_percentage_points": round(candidate["wer_percent"] - base["wer_percent"], 3)}, indent=2))


if __name__ == "__main__":
    main()
