# Hy-MT3 Android opt-in translation

Added official Tencent Q4_K_M GGUFs as separate optional models. Neither replaces Hy-MT2, and no default or overlap setting has changed.

| Model | Bytes | Source revision |
|---|---:|---|
| 1.8B | 1348432160 | cf2fb495b0d94a690c1ebda5ca4763d6aa306b57 |
| 7B | 5145531232 | eeaf9dfb00d9e3a423dd817acd374986f052fcd4 |

Official pointer files:
- https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/raw/main/Hy-MT3-1.8B-Q4_K_M.gguf
- https://huggingface.co/tencent/Hy-MT3-7B-GGUF/raw/main/Hy-MT3-7B-Q4_K_M.gguf

Both have compatible single-user templates as the two corresponding Hy-MT2 models; publisher generation config uses top_p 0.8 on both. Native token ID validation stays in place. The Java smoke probe accepts mt3-1.8b and mt3-7b. Full inference with official weights must still be tested; no claim of parity with Gemini. Existing source language list stays unchanged until tested; do not advertise all 102 languages in the app yet. The 7B option has a conservative free RAM gate; no new overlap or thermal assumptions.

Acceptance on device: verify each official download, translate the same saved English transcript with all four Hy-MT options, verify Arabic and preserved line count/timings, test cancellation, memory and resume, compare omitted/added words and negation. Try a short video before long jobs. The existing APK signature and application ID remain untouched.
