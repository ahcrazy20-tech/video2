import tempfile
import unittest
from pathlib import Path

from score_device_asr import boundary_stats, edit_distance, score, tokens


class ScoreTest(unittest.TestCase):
    def test_word_error_and_arabic_normalization(self):
        self.assertEqual(tokens("دَلْوَقْتي، ١٢ صمام!"), ["دلوقتي", "12", "صمام"])
        self.assertEqual(edit_distance(tokens("one two three"), tokens("one four three five")), 2)

    def test_srt_and_alignment(self):
        with tempfile.TemporaryDirectory() as folder:
            ref = Path(folder) / "ref.srt"
            hyp = Path(folder) / "hyp.srt"
            ref.write_text("1\n00:00:01,000 --> 00:00:02,000\nGood morning\n\n2\n00:00:03,000 --> 00:00:04,000\nReady now\n", encoding="utf-8")
            hyp.write_text("1\n00:00:01,100 --> 00:00:02,050\nGood morning\n\n2\n00:00:03,200 --> 00:00:04,300\nReady\n", encoding="utf-8")
            result = score(ref, hyp, aligned=True)
            self.assertEqual(result["wer_percent"], 25.0)
            self.assertEqual(result["timing"]["median_abs_ms"], 150)
            self.assertEqual(result["timing"]["p95_abs_ms"], 300)
            self.assertIsNone(score(ref, hyp)["timing"])

    def test_bad_alignment_and_empty_reference(self):
        with self.assertRaises(ValueError):
            boundary_stats([(1, 0, 1000, "a")], [(2, 0, 1000, "a")], True)
        with tempfile.TemporaryDirectory() as folder:
            blank = Path(folder) / "blank.txt"
            blank.write_text("", encoding="utf-8")
            with self.assertRaises(ValueError):
                score(blank, blank)


if __name__ == "__main__":
    unittest.main()
