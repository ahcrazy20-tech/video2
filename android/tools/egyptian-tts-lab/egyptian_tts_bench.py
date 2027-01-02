#!/usr/bin/env python3
"""Experimental offline comparison of the two Egyptian TTS candidates.

Runs a separately built audio.cpp CLI. No downloads, server, Android changes,
or inference fallback. Each process includes model load time in its latency.
"""
import argparse
import array
import hashlib
import json
import math
from pathlib import Path
import subprocess
import sys
import time
import wave

SAMPLES = (
    ("greeting", "أهلا بيك، عامل إيه النهارده؟", 3.0),
    ("question", "ممكن تقول لي إيه اللي حصل بالظبط؟", 3.5),
    ("emotion", "بجد مش مصدق! دي أخبار حلوة أوي.", 3.5),
    ("numbers", "المعاد الساعة تلاتة ونص، والسعر ميتين وخمسين جنيه.", 5.0),
    ("mixed", "عندي meeting بكرة الصبح، وبعدها هنكمل الشغل.", 5.0),
)
VOICE_TUT_Q8_SHA256 = "995a1fc8973cf376b490231aa107bd22ab1f5da003e89d11ada48f6d5058f67a"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def wav_stats(path):
    with wave.open(str(path), "rb") as wav:
        rate, frames = wav.getframerate(), wav.getnframes()
        if wav.getnchannels() != 1 or wav.getsampwidth() != 2 or not rate or not frames:
            raise ValueError("expected nonempty mono PCM16 WAV")
        if frames > rate * 60:
            raise ValueError("unexpected audio longer than 60 seconds")
        pcm = array.array("h", wav.readframes(frames))
    if sys.byteorder == "big":
        pcm.byteswap()
    if len(pcm) != frames:
        raise ValueError("truncated PCM")
    peak = max(abs(v) for v in pcm)
    rms = math.sqrt(sum(v * v for v in pcm) / frames)
    if peak < 100 or rms < 20:
        raise ValueError("silent/nearly silent audio")
    return {"seconds": frames / rate, "sample_rate": rate,
            "peak": peak, "rms": round(rms, 2),
            "clipped_fraction": sum(abs(v) >= 32767 for v in pcm) / frames}


def command(cli, model, engine, ref, transcript, text, output, backend, threads, steps):
    cmd = [str(cli), "--task", "tts", "--family",
           "habibi" if engine == "habibi-egy" else "omnivoice",
           "--model", str(model), "--backend", backend, "--threads", str(threads),
           "--voice-ref", str(ref), "--reference-text", transcript,
           "--text", text, "--out", str(output)]
    if engine == "habibi-egy":
        cmd += ["--request-option", "num_inference_steps=" + str(steps),
                "--request-option", "seed=42"]
    elif engine == "voicetut-q8":
        cmd += ["--language", "arz", "--num-inference-steps", str(steps),
                "--seed", "42"]
    else:
        raise ValueError("unknown engine")
    return cmd


def run_take(cmd, output, slot, timeout):
    started = time.monotonic()
    try:
        proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              timeout=timeout, check=False)
        if proc.returncode:
            raise RuntimeError(f"CLI exit {proc.returncode}: " +
                               proc.stdout[-2000:].decode("utf-8", errors="replace"))
        stats = wav_stats(output)
        elapsed = time.monotonic() - started
        return {"status": "ok", "elapsed_seconds": round(elapsed, 3),
                "cold_rtf": round(elapsed / stats["seconds"], 3),
                "slot_seconds": slot, "duration_ratio": round(stats["seconds"] / slot, 3),
                "wav": output.name, **stats}
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired, wave.Error, EOFError) as exc:
        output.unlink(missing_ok=True)
        return {"status": "failed", "error": str(exc), "elapsed_seconds": round(time.monotonic() - started, 3)}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--cli", type=Path, required=True)
    p.add_argument("--habibi", type=Path, required=True, help="specialized EGY GGUF directory")
    p.add_argument("--voicetut", type=Path, required=True, help="official Q8_0 GGUF file")
    p.add_argument("--references", type=Path, required=True,
                   help="JSON list of consented voices: id, wav, transcript")
    p.add_argument("--out", type=Path, required=True, help="new directory (never overwritten)")
    p.add_argument("--backend", choices=("cpu", "vulkan", "cuda", "metal"), default="cpu")
    p.add_argument("--threads", type=int, default=4)
    p.add_argument("--steps", type=int, nargs="+", default=[16, 32])
    p.add_argument("--timeout", type=int, default=300)
    args = p.parse_args()
    if not 1 <= args.threads <= 16 or not 1 <= args.timeout <= 1800 or any(s not in (16, 32) for s in args.steps):
        p.error("threads 1..16, timeout 1..1800, steps 16 or 32")
    if len(args.steps) != len(set(args.steps)):
        p.error("duplicate steps")
    if not args.cli.is_file() or not (args.habibi / "habibi-egy-orig.gguf").is_file() or not (args.habibi / "vocab.txt").is_file():
        p.error("missing CLI or specialized Habibi EGY package")
    if not args.voicetut.is_file() or sha256(args.voicetut) != VOICE_TUT_Q8_SHA256:
        p.error("VoiceTut must be the verified official Q8_0 model")
    refs = json.loads(args.references.read_text(encoding="utf-8"))
    if not isinstance(refs, list) or not 1 <= len(refs) <= 8:
        p.error("provide 1..8 consented reference voices")
    clean_refs = []
    seen = set()
    for ref in refs:
        ident = ref["id"]
        if not isinstance(ident, str) or not ident.isascii() or not ident.replace("-", "").replace("_", "").isalnum() or ident in seen:
            p.error("unique ASCII reference ids required")
        seen.add(ident)
        wav = (args.references.parent / ref["wav"]).resolve()
        transcript = ref["transcript"].strip()
        stats = wav_stats(wav)
        if not transcript or not 1 <= stats["seconds"] <= 4.8:
            p.error("reference must be 1..4.8s mono PCM16 with matching transcript")
        clean_refs.append((ident, wav, transcript))
    args.out.mkdir(parents=True, exist_ok=False)
    report = {"backend": args.backend, "threads": args.threads, "cold_runs": True,
              "habibi_sha256": sha256(args.habibi / "habibi-egy-orig.gguf"),
              "voicetut_sha256": VOICE_TUT_Q8_SHA256, "takes": []}
    for engine, model in (("habibi-egy", args.habibi), ("voicetut-q8", args.voicetut)):
        for ident, ref, transcript in clean_refs:
            for steps in args.steps:
                for sample, text, slot in SAMPLES:
                    output = args.out / f"{engine}-{ident}-{steps}-{sample}.wav"
                    cmd = command(args.cli.resolve(), model.resolve(), engine, ref, transcript,
                                  text, output.resolve(), args.backend, args.threads, steps)
                    result = run_take(cmd, output, slot, args.timeout)
                    report["takes"].append({"engine": engine, "voice": ident, "steps": steps,
                                            "sample": sample, "text": text, **result})
                    (args.out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
                    print(engine, ident, steps, sample, result["status"], flush=True)
    return int(any(t["status"] != "ok" for t in report["takes"]))


if __name__ == "__main__":
    raise SystemExit(main())
