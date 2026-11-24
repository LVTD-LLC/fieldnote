#include <jni.h>
#include <whisper.h>
#include <algorithm>
#include <fstream>
#include <vector>
#include <memory>
#include <string>
#include <cstdint>

static std::string utf8(JNIEnv *env, jstring input) {
    const char *chars = env->GetStringUTFChars(input, nullptr);
    std::string value(chars);
    env->ReleaseStringUTFChars(input, chars);
    return value;
}

// Input is the mono, 16 kHz, 16-bit PCM WAV produced by Capture.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_fieldnote_Speech_decode(JNIEnv *env, jobject, jstring model, jstring recording, jstring language) {
    auto config = whisper_context_default_params();
    config.use_gpu = false;
    std::ifstream wav(utf8(env, recording), std::ios::binary);
    wav.seekg(44);
    if (!wav) return nullptr;
    using Context = std::unique_ptr<whisper_context, decltype(&whisper_free)>;
    Context ctx(whisper_init_from_file_with_params(utf8(env, model).c_str(), config), whisper_free);
    if (!ctx || !whisper_is_multilingual(ctx.get())) return nullptr;
    const std::string spoken_language = utf8(env, language);
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = 4;
    params.language = spoken_language.c_str();
    params.translate = false;
    params.no_context = true;
    params.suppress_nst = true;
    params.print_progress = params.print_realtime = params.print_timestamps = false;
    std::string output;
    // Bound memory across long recordings. 5-minute windows use Whisper's internal segmentation.
    std::vector<int16_t> pcm(16000 * 300);
    while (wav.read(reinterpret_cast<char *>(pcm.data()), pcm.size() * sizeof(int16_t)) || wav.gcount() > 0) {
        size_t size = wav.gcount() / sizeof(int16_t);
        int peak = 0;
        for (size_t i = 0; i < size; ++i) peak = std::max(peak, std::abs(static_cast<int>(pcm[i])));
        if (peak < 40) continue;
        std::vector<float> samples(std::max<size_t>(size, 16000), 0.f);
        for (size_t i = 0; i < size; ++i) samples[i] = pcm[i] / 32768.f;
        if (whisper_full(ctx.get(), params, samples.data(), samples.size()) != 0) return nullptr;
        for (int i = 0; i < whisper_full_n_segments(ctx.get()); ++i) {
            if (whisper_full_get_segment_no_speech_prob(ctx.get(), i) < 0.75f)
                output += whisper_full_get_segment_text(ctx.get(), i);
        }
    }
    auto bytes = env->NewByteArray(output.size());
    env->SetByteArrayRegion(bytes, 0, output.size(), reinterpret_cast<const jbyte *>(output.data()));
    return bytes;
}
