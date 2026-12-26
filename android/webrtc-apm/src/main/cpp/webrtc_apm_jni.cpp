#include <jni.h>

#include <cstdint>
#include <memory>

#include "api/audio/audio_processing.h"
#include "api/audio/builtin_audio_processing_builder.h"
#include "api/environment/environment_factory.h"

namespace {

constexpr int kSampleRate = 48000;
constexpr int kFrameSamples = 480;

struct ApmContext {
    webrtc::AudioProcessing::Config config;
    webrtc::scoped_refptr<webrtc::AudioProcessing> apm;
    webrtc::StreamConfig stream{kSampleRate, 1};
};

ApmContext* fromHandle(jlong handle) {
    return reinterpret_cast<ApmContext*>(static_cast<intptr_t>(handle));
}

template <typename Processor>
bool processFrames(JNIEnv* env, jshortArray audio, ApmContext* context, Processor processor) {
    if (audio == nullptr || context == nullptr || !context->apm) {
        return false;
    }

    const jsize length = env->GetArrayLength(audio);
    if (length <= 0 || length % kFrameSamples != 0) {
        return false;
    }

    jboolean isCopy = JNI_FALSE;
    jshort* samples = env->GetShortArrayElements(audio, &isCopy);
    if (samples == nullptr) {
        return false;
    }

    bool success = true;
    for (jsize offset = 0; offset < length; offset += kFrameSamples) {
        const int result = processor(context, samples + offset);
        if (result != 0) {
            success = false;
            break;
        }
    }

    env->ReleaseShortArrayElements(audio, samples, success ? 0 : JNI_ABORT);
    return success;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_de_maxhenkel_voicechat_voice_client_AndroidWebRtcApm_nativeCreate(JNIEnv*, jclass) {
    try {
        auto* context = new ApmContext();
        context->config.high_pass_filter.enabled = true;
        context->config.noise_suppression.enabled = true;
        context->config.noise_suppression.level =
                webrtc::AudioProcessing::Config::NoiseSuppression::kHigh;
        // AEC3 is enabled only when a real render-reference stream is connected.
        // Android's hardware AcousticEchoCanceler remains active on AudioRecord.
        context->config.echo_canceller.enabled = false;
        context->apm = webrtc::BuiltinAudioProcessingBuilder(context->config)
                               .Build(webrtc::CreateEnvironment());
        if (!context->apm) {
            delete context;
            return 0;
        }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(context));
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_de_maxhenkel_voicechat_voice_client_AndroidWebRtcApm_nativeProcessCapture(
        JNIEnv* env, jclass, jlong handle, jshortArray audio) {
    ApmContext* context = fromHandle(handle);
    return processFrames(env, audio, context, [](ApmContext* ctx, const int16_t* samples) {
        if (ctx->config.echo_canceller.enabled) {
            ctx->apm->set_stream_delay_ms(40);
        }
        return ctx->apm->ProcessStream(samples, ctx->stream, ctx->stream,
                                        const_cast<int16_t*>(samples));
    }) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_de_maxhenkel_voicechat_voice_client_AndroidWebRtcApm_nativeProcessRender(
        JNIEnv* env, jclass, jlong handle, jshortArray audio) {
    ApmContext* context = fromHandle(handle);
    return processFrames(env, audio, context, [](ApmContext* ctx, const int16_t* samples) {
        return ctx->apm->ProcessReverseStream(samples, ctx->stream, ctx->stream,
                                               const_cast<int16_t*>(samples));
    }) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_de_maxhenkel_voicechat_voice_client_AndroidWebRtcApm_nativeSetEchoCancellationEnabled(
        JNIEnv*, jclass, jlong handle, jboolean enabled) {
    ApmContext* context = fromHandle(handle);
    if (context == nullptr || !context->apm) {
        return;
    }
    context->config.echo_canceller.enabled = enabled == JNI_TRUE;
    context->apm->ApplyConfig(context->config);
}

extern "C" JNIEXPORT void JNICALL
Java_de_maxhenkel_voicechat_voice_client_AndroidWebRtcApm_nativeDestroy(
        JNIEnv*, jclass, jlong handle) {
    delete fromHandle(handle);
}
