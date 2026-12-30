package com.ahcrazy.video2.data.offline

// These IDs also namespace the jobs, checkpoints and private install directories.
// A different weights revision gets a different ID, not an in-place replacement.
internal const val MOONSHINE_ID = "moonshine-small-en-260821"
internal const val FIREFOX_ID = "firefox-en-ar-22"
internal const val FIREFOX_ES_ID = "firefox-es-en-ar-20-22"
internal const val FIREFOX_IT_ID = "firefox-it-en-ar-20-22"
private const val MOONSHINE_EN = "https://download.moonshine.ai/model/small-streaming-en/quantized_26_08_21"
private const val FIREFOX_CDN = "https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models"

private fun pinnedAsset(id: String, name: String, url: String, bytes: Long, sha: String) =
    ModelAsset(name, PinnedModel(url, bytes, sha), "$id-${sha.take(12)}-$name", name)

// Moonshine official dated CDN; sizes/digests cross-checked against the two independent manifests
// linked in docs/fast-local-subtitles.md. Word timings and spelling assets are not used.
internal val moonshineAssets = listOf(
    moonshine("adapter.ort", 2_870_368, "c665f742364febad597cc9ac1e0b341ffbee0e24a1466e2f3bde95e6e4771762"),
    moonshine("cross_kv.ort", 5_356_536, "e2d3417144e9514055ebfefe8dcc4c0a55a55adcb8530435844c75c53e352bf6"),
    moonshine("decoder_kv.ort", 81_878_600, "1a05465b1dd955858dfcbee039c0020fb5dd982b0f5094c34e61735d518d771b"),
    moonshine("encoder.ort", 44_148_576, "2d4d973e91e8aca08c51e7e7efa28a46ab265b63d809d5294d18b86bcd85b993"),
    moonshine("frontend.model.ort", 26_944, "09b1210ae30dc5f0f3e45f0ebab914c254741323114f53fbbe5ae62cca35058f"),
    moonshine("frontend.weights.ort", 7_769_464, "7ef97521bd4bad3928f5bb6808586f4fcc6e92bd5990394112eed7d4052ec338"),
    moonshine("streaming_config.json", 512, "26f02b6afb22d60871a5efd85c3d38e569cc0ddb6c5eb6e93d3260152ae8a47a"),
    moonshine("tokenizer.bin", 249_974, "6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d")
)

private fun moonshine(name: String, bytes: Long, sha: String) = pinnedAsset(MOONSHINE_ID, name, "$MOONSHINE_EN/$name", bytes, sha)

// Mozilla Remote Settings EN→AR v2.2, also independently mirrored with the same file hashes.
internal val firefoxAssets = listOf(
    firefox("model.enar.intgemm.alphas.bin", "e282aa49-a77e-466e-b1b7-f98f34a9ea58.bin", 31_561_787, "ae659d7045fc2e5d6ba50583586a5d94ee4358d92c019847e37b57a0e627faa8"),
    firefox("lex.50.50.enar.s2t.bin", "d821aec4-485b-4747-b643-6e63cda5117d.bin", 3_139_692, "2b7194817c5dd9225ca90c0d908cc92e1d6d1f45625781a5feb037ac568d6a61"),
    firefox("vocab.enar.spm", "793d9667-7929-4375-855d-96bbed2f113d.spm", 863_591, "8d93c54aa5e2044c416ec680b5ff9af0227bd698521666e8b1a1ea1b041fbae8")
)

// Each pivot route installs its first leg only. The second leg is the existing EN→AR bundle.
internal val firefoxSpanishAssets = listOf(
    firefox("model.esen.intgemm.alphas.bin", "d7256ea9-7731-4f15-866c-62998eef93b9.bin", 31_561_787, "4aed7734152ae0045d1a69ae49c86cfda18f53c61f90e95e1d1de1c7c7c3b033", FIREFOX_ES_ID),
    firefox("lex.50.50.esen.s2t.bin", "a55a9cf2-8a8c-4942-a528-91e93d081746.bin", 4_636_248, "e2610211d3b9577d012638fe7e7e74ed7b4b708ce96b9e792e67c282a6492daa", FIREFOX_ES_ID),
    firefox("vocab.esen.spm", "8695cc3d-7897-4c29-808b-bc983a93d1cd.spm", 816_054, "5ae254fa9b15aa182e70fd2a6186b1333c63a29a48043a9224c6aa4fcac058ad", FIREFOX_ES_ID)
)

internal val firefoxItalianAssets = listOf(
    firefox("model.iten.intgemm.alphas.bin", "a6e3de84-6612-4546-a4ef-b658ee23ca08.bin", 31_561_787, "21b70978ce2f3b4da7a06b5de86a09abe3acd30b9eee1b2ebb3582b9bad790bf", FIREFOX_IT_ID),
    firefox("lex.50.50.iten.s2t.bin", "122ac310-0f7b-40d5-b49d-bcee81077c85.bin", 4_713_616, "0700d6d70b30490e68ff9deca0b45b80310745b491855bde3a13e1692d0cbce1", FIREFOX_IT_ID),
    firefox("vocab.iten.spm", "51b5a437-9daa-481e-a9bc-311f2b3f490c.spm", 812_724, "3ef0211d4ae6db21440892f180f2019fe2bfc110a330ffa9d2eca9665e4f2bc5", FIREFOX_IT_ID)
)

private fun firefox(name: String, attachment: String, bytes: Long, sha: String, id: String = FIREFOX_ID) =
    pinnedAsset(id, name, "$FIREFOX_CDN/$attachment", bytes, sha)

internal fun supportsLocalPair(source: String, target: String, speech: OfflineModel, translator: OfflineModel): Boolean =
    (!speech.isMoonshine || source == "en") && (!speech.isQwen || source in qwenSourceNames) &&
        (translator.firefoxSource?.let { it == source && target == "ar" } ?: true)

internal fun supportsSilenceGate(source: String, speech: OfflineModel) =
    source in hymtSourceLanguages && speech in OfflineModel.speechModels && !speech.isMoonshine && !speech.isQwen

internal const val QWEN17_ID = "qwen3-asr-17-q8-261210"
private const val QWEN17 = "https://huggingface.co/mccma/sherpa-onnx-qwen3-asr-1.7B-q8-2026-12-10/resolve/f3a7b44c355ddfa4c2ecdd571e16a2bd7c127b24"

// Community weight-only decoder: MatMulNBits and GatherBlockQuantized. The
// external decoder data must remain beside the graph under its exact name.
// Flat backup names are deliberately unique; generic tokenizer filenames are
// not imported from a user folder without an identifying name.
private fun qwen17(name: String, bytes: Long, sha: String) =
    ModelAsset(name, PinnedModel("$QWEN17/$name", bytes, sha), "$QWEN17_ID-${sha.take(12)}-${name.replace('/', '-')}")
internal val qwen17Assets = listOf(
    qwen17("conv_frontend.onnx", 48_080_441, "fa894a4ba53da6a4238f2a6ca0b09362e505d39cecbd646051b033e2e8d7e2fb"),
    qwen17("encoder.int8.onnx", 314_222_162, "436fbd910a0c8914851e5ac1354e807be9f283d08a5da728adaa609731c41469"),
    qwen17("decoder.int8.onnx", 894_226, "3fe2fa1e02234e073802f1518dcdee52f7de71da5760aec1bedba0871b5ab385"),
    qwen17("decoder.q8a4g4.onnx.data", 1_939_988_480, "67cc4a922100d65b77e87f0a41bf28b579cd2aa1a633625eeaa7b15c8c66ef6f"),
    qwen17("tokenizer/merges.txt", 1_671_853, "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5"),
    qwen17("tokenizer/tokenizer_config.json", 12_487, "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c"),
    qwen17("tokenizer/vocab.json", 2_776_833, "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910")
)
