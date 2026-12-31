// Android-only experimental JNI bridge for the pinned audio.cpp C ABI.
#include <jni.h>
#include <audiocpp.h>
#include <cmath>
#include <algorithm>
#include <cstdint>
#include <fstream>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void checked(audiocpp_status status) {
    if (status != AUDIOCPP_OK) throw std::runtime_error(audiocpp_last_error());
}
std::string utf8(JNIEnv* env, jbyteArray a, size_t limit) {
    if (!a) throw std::invalid_argument("missing UTF-8");
    const auto n = env->GetArrayLength(a);
    if (n <= 0 || static_cast<size_t>(n) > limit) throw std::invalid_argument("invalid UTF-8 length");
    std::string value(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte*>(value.data()));
    if (env->ExceptionCheck() || value.find('\0') != std::string::npos)
        throw std::invalid_argument("invalid UTF-8 input");
    return value;
}
void failure(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) {
        auto cls = env->FindClass("java/lang/IllegalStateException");
        if (cls) env->ThrowNew(cls, message);
    }
}
struct Engine {
    audiocpp_registry* registry = nullptr;
    audiocpp_model* model = nullptr;
    audiocpp_session* session = nullptr;
    bool voice_tut = false;
    ~Engine() {
        audiocpp_session_free(session);
        audiocpp_model_free(model);
        audiocpp_registry_free(registry);
    }
};
void write16(std::ostream& out, uint16_t x) {
    const char b[] = {static_cast<char>(x), static_cast<char>(x >> 8)};
    out.write(b, 2);
}
void write32(std::ostream& out, uint32_t x) {
    write16(out, static_cast<uint16_t>(x)); write16(out, static_cast<uint16_t>(x >> 16));
}
void write_wave(const std::string& path, const float* samples, size_t frames, int rate, int channels) {
    if (!samples || channels != 1 || rate < 8000 || rate > 48000 || frames == 0 ||
        frames > static_cast<size_t>(rate) * 60) throw std::runtime_error("invalid synthesis PCM");
    double energy = 0.0f; float peak = 0.0f;
    for (size_t i = 0; i < frames; ++i) {
        if (!std::isfinite(samples[i])) throw std::runtime_error("nonfinite synthesis");
        const float x = std::min(1.f, std::abs(samples[i]));
        energy += x * x; peak = std::max(x, peak);
    }
    if (peak < 0.003f || energy / frames < 0.0000004) throw std::runtime_error("silent synthesis");
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) throw std::runtime_error("cannot open output");
    const auto bytes = static_cast<uint32_t>(frames * 2);
    out.write("RIFF", 4); write32(out, bytes + 36); out.write("WAVEfmt ", 8); write32(out, 16);
    write16(out, 1); write16(out, 1); write32(out, rate); write32(out, rate * 2);
    write16(out, 2); write16(out, 16); out.write("data", 4); write32(out, bytes);
    for (size_t i = 0; i < frames; ++i) {
        const auto pcm = static_cast<int16_t>(std::lround(std::max(-1.f, std::min(1.f, samples[i])) * 32767.f));
        write16(out, static_cast<uint16_t>(pcm));
    }
    out.flush();
    if (!out) throw std::runtime_error("cannot write output");
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_ahcrazy_video2_data_dubbing_EgyptianNative_open(JNIEnv* env, jobject, jbyteArray modelPath,
                                                        jboolean voiceTut, jint threads) {
    try {
        const uint32_t abi = audiocpp_abi_version();
        if ((abi >> 16) != 0 || ((abi >> 8) & 255) < 8) throw std::runtime_error("incompatible audio.cpp ABI");
        auto e = std::make_unique<Engine>();
        e->voice_tut = voiceTut;
        const auto path = utf8(env, modelPath, 4096);
        checked(audiocpp_registry_create(nullptr, &e->registry));
        audiocpp_model_config model_cfg{};
        model_cfg.family_hint = voiceTut ? "omnivoice" : "f5_tts";
        checked(audiocpp_model_load(e->registry, path.c_str(), &model_cfg, nullptr, &e->model));
        if (!audiocpp_model_supports(e->model, "tts", "offline")) throw std::runtime_error("model lacks offline TTS");
        audiocpp_backend_config backend{"cpu", 0, std::max(1, std::min(6, static_cast<int>(threads)))};
        checked(audiocpp_session_create(e->model, "tts", "offline", &backend, nullptr, &e->session));
        return reinterpret_cast<jlong>(e.release());
    } catch (const std::exception& err) { failure(env, err.what()); return 0; }
    catch (...) { failure(env, "native audio open failed"); return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_ahcrazy_video2_data_dubbing_EgyptianNative_speak(JNIEnv* env, jobject, jlong handle,
                                                         jbyteArray text, jshortArray reference,
                                                         jint rate, jbyteArray transcript, jbyteArray output,
                                                         jint steps) {
    try {
        auto* e = reinterpret_cast<Engine*>(handle);
        if (!e || !reference || rate < 8000 || rate > 48000 || (steps != 16 && steps != 32))
            throw std::invalid_argument("invalid synthesis request");
        const auto frames = env->GetArrayLength(reference);
        if (frames < rate || frames > rate * 5) throw std::invalid_argument("reference must be 1-5 seconds");
        const auto words = utf8(env, text, 4096), ref = utf8(env, transcript, 4096), path = utf8(env, output, 4096);
        std::vector<jshort> pcm(frames);
        env->GetShortArrayRegion(reference, 0, frames, pcm.data());
        if (env->ExceptionCheck()) return;
        std::vector<float> audio(frames);
        double energy = 0;
        for (int i = 0; i < frames; ++i) {
            audio[i] = pcm[i] / 32768.f; energy += audio[i] * audio[i];
        }
        if (energy / frames < 0.000001) throw std::invalid_argument("silent reference");
        using Req = std::unique_ptr<audiocpp_request, decltype(&audiocpp_request_free)>;
        using Res = std::unique_ptr<audiocpp_result, decltype(&audiocpp_result_free)>;
        Req req(audiocpp_request_create(), audiocpp_request_free);
        if (!req) throw std::bad_alloc();
        checked(audiocpp_request_set_text(req.get(), words.c_str(), e->voice_tut ? "arz" : nullptr));
        checked(audiocpp_request_set_voice_audio(req.get(), audio.data(), frames, rate, 1));
        checked(audiocpp_request_set_option(req.get(), "reference_text", ref.c_str()));
        if (!e->voice_tut) checked(audiocpp_request_set_option(req.get(), "dialect", "EGY"));
        const auto count = std::to_string(steps);
        checked(audiocpp_request_set_option(req.get(), "num_inference_steps", count.c_str()));
        checked(audiocpp_request_set_option(req.get(), "seed", "42"));
        audiocpp_result* raw = nullptr;
        checked(audiocpp_session_run(e->session, req.get(), &raw));
        Res result(raw, audiocpp_result_free);
        const float* samples = nullptr; size_t length = 0; int sample_rate = 0, channels = 0;
        checked(audiocpp_result_audio(result.get(), &samples, &length, &sample_rate, &channels));
        write_wave(path, samples, length, sample_rate, channels);
    } catch (const std::exception& err) { failure(env, err.what()); }
    catch (...) { failure(env, "native synthesis failed"); }
}

// Call cancel only during speak; discard session after cancellation (upstream ABI contract).
extern "C" JNIEXPORT void JNICALL
Java_com_ahcrazy_video2_data_dubbing_EgyptianNative_cancel(JNIEnv*, jobject, jlong handle) {
    if (auto* e = reinterpret_cast<Engine*>(handle)) audiocpp_cancel_session(e->session);
}
extern "C" JNIEXPORT void JNICALL
Java_com_ahcrazy_video2_data_dubbing_EgyptianNative_close(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}
