import array
from pathlib import Path
import sys
import tempfile
import unittest
import wave
from egyptian_tts_bench import command, run_take, wav_stats

class BenchTests(unittest.TestCase):
    def test_routes(self):
        for engine, family in (("habibi-egy","habibi"), ("voicetut-q8","omnivoice")):
            cmd = command(Path("/cli"), Path("/model"), engine, Path("/ref.wav"),
                          "مرجع", "أهلا", Path("/out.wav"), "cpu", 4, 16)
            self.assertEqual(cmd[cmd.index("--family")+1], family)
            self.assertEqual(cmd[cmd.index("--reference-text")+1], "مرجع")
            self.assertIn("16", " ".join(cmd))
            self.assertEqual("--language" in cmd, engine == "voicetut-q8")

    def test_audio_and_failures(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "audio.wav"
            program = ("import wave,sys; w=wave.open(sys.argv[1],'wb'); "
                       "w.setparams((1,2,24000,0,'NONE','not compressed')); "
                       "w.writeframes(b'\\x00\\x10'*24000); w.close()")
            result = run_take([sys.executable, "-c", program, str(path)], path, 2, 10)
            self.assertEqual(result["status"], "ok")
            self.assertEqual(result["duration_ratio"], .5)
            self.assertEqual(wav_stats(path)["sample_rate"], 24000)
            path.unlink()
            result = run_take([sys.executable, "-c", "raise SystemExit(1)"], path, 2, 10)
            self.assertEqual(result["status"], "failed")
            self.assertFalse(path.exists())
            with wave.open(str(path), "wb") as w:
                w.setparams((1,2,24000,0,"NONE","not compressed"))
                w.writeframes(bytes(48000))
            with self.assertRaises(ValueError):
                wav_stats(path)

if __name__ == "__main__":
    unittest.main()
