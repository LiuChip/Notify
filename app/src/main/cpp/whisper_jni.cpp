#include <jni.h>
#include <algorithm>
#include <cstring>
#include <memory>
#include <atomic>
#include <mutex>
#include <unordered_map>
#include <string>
#include <thread>
#include <vector>
#include "whisper.h"

namespace {
constexpr jsize kMaximumSamples = 9'600'000; // ten minutes at 16 kHz
constexpr size_t kMaximumTranscriptBytes = 128 * 1024;
std::mutex g_cancellation_mutex;
std::unordered_map<jlong, std::shared_ptr<std::atomic<bool>>> g_cancellation_tokens;
std::atomic<jlong> g_next_cancellation_token{1};

std::shared_ptr<std::atomic<bool>> find_cancellation_token(jlong token) {
    std::lock_guard<std::mutex> lock(g_cancellation_mutex);
    const auto found = g_cancellation_tokens.find(token);
    return found == g_cancellation_tokens.end() ? nullptr : found->second;
}

bool should_abort(void *user_data) {
    const auto *cancelled = static_cast<const std::atomic<bool> *>(user_data);
    return cancelled == nullptr || cancelled->load(std::memory_order_relaxed);
}

struct ContextDeleter {
    void operator()(whisper_context *context) const {
        if (context != nullptr) whisper_free(context);
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_qqaihelper_input_NativeWhisper_createCancellationTokenNative(JNIEnv *, jobject) {
    const jlong token = g_next_cancellation_token.fetch_add(1, std::memory_order_relaxed);
    auto state = std::make_shared<std::atomic<bool>>(false);
    std::lock_guard<std::mutex> lock(g_cancellation_mutex);
    g_cancellation_tokens.emplace(token, std::move(state));
    return token;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_qqaihelper_input_NativeWhisper_cancelNative(JNIEnv *, jobject, jlong token) {
    const auto state = find_cancellation_token(token);
    if (state) state->store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_qqaihelper_input_NativeWhisper_releaseCancellationTokenNative(JNIEnv *, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(g_cancellation_mutex);
    g_cancellation_tokens.erase(token);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_qqaihelper_input_NativeWhisper_transcribeNative(
    JNIEnv *env, jobject /* this */, jstring model_path, jfloatArray samples_array, jlong token) {
    const auto cancellation = find_cancellation_token(token);
    if (!cancellation || should_abort(cancellation.get()) || model_path == nullptr || samples_array == nullptr) return nullptr;
    const jsize sample_count = env->GetArrayLength(samples_array);
    if (sample_count <= 0 || sample_count > kMaximumSamples) return nullptr;

    const char *path_chars = env->GetStringUTFChars(model_path, nullptr);
    if (path_chars == nullptr) return nullptr;
    const std::string model_path_string(path_chars);
    env->ReleaseStringUTFChars(model_path, path_chars);

    std::vector<float> samples(static_cast<size_t>(sample_count));
    env->GetFloatArrayRegion(samples_array, 0, sample_count, samples.data());
    if (env->ExceptionCheck()) return nullptr;

    whisper_context_params context_params = whisper_context_default_params();
    context_params.use_gpu = false;
    std::unique_ptr<whisper_context, ContextDeleter> context(
        whisper_init_from_file_with_params(model_path_string.c_str(), context_params));
    if (!context || should_abort(cancellation.get())) return nullptr;

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    const unsigned int cores = std::max(1u, std::thread::hardware_concurrency());
    params.n_threads = static_cast<int>(std::min(4u, cores));
    params.no_context = true;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = "auto";
    params.max_len = 256;
    params.max_tokens = 256;
    params.abort_callback = should_abort;
    params.abort_callback_user_data = cancellation.get();

    if (whisper_full(context.get(), params, samples.data(), sample_count) != 0) return nullptr;
    if (should_abort(cancellation.get())) return nullptr;
    std::string transcript;
    const int segments = whisper_full_n_segments(context.get());
    for (int i = 0; i < segments; ++i) {
        const char *segment = whisper_full_get_segment_text(context.get(), i);
        if (segment == nullptr) continue;
        const size_t length = strnlen(segment, kMaximumTranscriptBytes + 1);
        if (length > kMaximumTranscriptBytes - transcript.size()) return nullptr;
        transcript.append(segment, length);
    }
    if (transcript.empty()) return nullptr;
    return env->NewStringUTF(transcript.c_str());
}
