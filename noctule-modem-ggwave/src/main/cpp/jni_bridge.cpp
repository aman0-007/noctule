#include "modem.hpp"

#include <jni.h>

#include <exception>
#include <stdexcept>
#include <vector>

namespace {

// The only place that names a Java class. Methods are registered explicitly, so no exported symbol
// carries the package name.
constexpr const char * kNativeClass = "io/github/aman0007/noctule/modem/ggwave/GgwaveNative";

// Owns the scratch buffers too, so decoding does not allocate once warmed up.
struct DecoderHandle {
    DecoderHandle(const std::vector<noctule::Profile> & profiles, const std::vector<int> & sizes)
        : decoder(profiles, sizes) {}

    noctule::Decoder decoder;
    std::vector<float> samples;
    std::vector<noctule::Payload> payloads;
};

DecoderHandle * fromHandle(jlong handle) { return reinterpret_cast<DecoderHandle *>(handle); }

// Runs `body`, turning C++ exceptions into a Java RuntimeException. C++ exceptions must not cross JNI.
template <typename Result, typename Body>
Result guarded(JNIEnv * env, Result onError, Body body) {
    const char * message = "unknown native error";
    try {
        return body();
    } catch (const std::exception & e) {
        message = e.what();
        if (!env->ExceptionCheck()) {
            if (jclass type = env->FindClass("java/lang/RuntimeException")) env->ThrowNew(type, message);
        }
    } catch (...) {
        if (!env->ExceptionCheck()) {
            if (jclass type = env->FindClass("java/lang/RuntimeException")) env->ThrowNew(type, message);
        }
    }
    return onError;
}

void throwIllegalArg(JNIEnv * env, const char * message) {
    if (!env->ExceptionCheck()) {
        if (jclass type = env->FindClass("java/lang/IllegalArgumentException")) env->ThrowNew(type, message);
    }
}

std::vector<jint> toVector(JNIEnv * env, jintArray array) {
    if (array == nullptr) throw std::invalid_argument("array must not be null");
    const jsize len = env->GetArrayLength(array);
    std::vector<jint> out(len);
    if (len > 0) {
        env->GetIntArrayRegion(array, 0, len, out.data());
        if (env->ExceptionCheck()) throw std::runtime_error("failed to read int array");
    }
    return out;
}

jfloatArray encode(JNIEnv * env, jobject, jint profile, jbyteArray payload) {
    if (payload == nullptr) {
        throwIllegalArg(env, "payload must not be null");
        return nullptr;
    }
    return guarded<jfloatArray>(env, nullptr, [&]() -> jfloatArray {
        const jsize len = env->GetArrayLength(payload);
        std::vector<uint8_t> bytes(len);
        if (len > 0) {
            env->GetByteArrayRegion(payload, 0, len, reinterpret_cast<jbyte *>(bytes.data()));
            if (env->ExceptionCheck()) return nullptr;
        }
        const auto pcm = noctule::encode(static_cast<noctule::Profile>(profile), bytes.data(), static_cast<int>(bytes.size()));
        jfloatArray out = env->NewFloatArray(static_cast<jsize>(pcm.size()));
        if (out != nullptr) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(pcm.size()), pcm.data());
        return out; // If null, an OutOfMemoryError is already pending.
    });
}

jlong openDecoder(JNIEnv * env, jobject, jintArray profiles, jintArray payloadSizes) {
    if (profiles == nullptr || payloadSizes == nullptr) {
        throwIllegalArg(env, "profiles and payloadSizes must not be null");
        return 0;
    }
    return guarded<jlong>(env, 0, [&]() -> jlong {
        std::vector<noctule::Profile> nativeProfiles;
        for (const jint id : toVector(env, profiles)) nativeProfiles.push_back(static_cast<noctule::Profile>(id));
        const auto sizes = toVector(env, payloadSizes);
        return reinterpret_cast<jlong>(new DecoderHandle(nativeProfiles, { sizes.begin(), sizes.end() }));
    });
}

// Returns null if nothing was decoded, else records of: profile(1) size(1) payload(size).
jbyteArray decode(JNIEnv * env, jobject, jlong handle, jfloatArray pcm, jint length) {
    if (handle == 0) {
        throwIllegalArg(env, "decoder handle must not be zero");
        return nullptr;
    }
    if (pcm == nullptr) {
        throwIllegalArg(env, "pcm must not be null");
        return nullptr;
    }
    if (length < 0) {
        throwIllegalArg(env, "length must not be negative");
        return nullptr;
    }
    return guarded<jbyteArray>(env, nullptr, [&]() -> jbyteArray {
        auto & state = *fromHandle(handle);
        if (length > env->GetArrayLength(pcm)) {
            throwIllegalArg(env, "length exceeds pcm buffer size");
            return nullptr;
        }
        state.samples.resize(static_cast<size_t>(length));
        if (length > 0) {
            env->GetFloatArrayRegion(pcm, 0, length, state.samples.data());
            if (env->ExceptionCheck()) return nullptr;
        }

        state.payloads.clear();
        state.decoder.decode(state.samples.data(), state.samples.size(), state.payloads);
        if (state.payloads.empty()) return nullptr;

        std::vector<uint8_t> records;
        for (const auto & payload : state.payloads) {
            if (payload.bytes.size() > 255) throw std::runtime_error("decoded payload exceeds 255 bytes");
            records.push_back(static_cast<uint8_t>(payload.profile));
            records.push_back(static_cast<uint8_t>(payload.bytes.size()));
            records.insert(records.end(), payload.bytes.begin(), payload.bytes.end());
        }
        const auto size = static_cast<jsize>(records.size());
        jbyteArray out = env->NewByteArray(size);
        if (out != nullptr) env->SetByteArrayRegion(out, 0, size, reinterpret_cast<const jbyte *>(records.data()));
        return out;
    });
}

void resetDecoder(JNIEnv * env, jobject, jlong handle) {
    if (handle == 0) {
        throwIllegalArg(env, "decoder handle must not be zero");
        return;
    }
    guarded<int>(env, 0, [&] { fromHandle(handle)->decoder.reset(); return 0; });
}

void closeDecoder(JNIEnv *, jobject, jlong handle) { delete fromHandle(handle); }

jint liveDecoders(JNIEnv *, jobject) { return noctule::Decoder::liveCount(); }

const JNINativeMethod kMethods[] = {
    { const_cast<char *>("encode"),       const_cast<char *>("(I[B)[F"),  reinterpret_cast<void *>(encode) },
    { const_cast<char *>("openDecoder"),  const_cast<char *>("([I[I)J"),  reinterpret_cast<void *>(openDecoder) },
    { const_cast<char *>("decode"),       const_cast<char *>("(J[FI)[B"), reinterpret_cast<void *>(decode) },
    { const_cast<char *>("resetDecoder"), const_cast<char *>("(J)V"),     reinterpret_cast<void *>(resetDecoder) },
    { const_cast<char *>("closeDecoder"), const_cast<char *>("(J)V"),     reinterpret_cast<void *>(closeDecoder) },
    { const_cast<char *>("liveDecoders"), const_cast<char *>("()I"),      reinterpret_cast<void *>(liveDecoders) },
};

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * vm, void *) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass type = env->FindClass(kNativeClass);
    if (type == nullptr) return JNI_ERR;
    const jint status = env->RegisterNatives(type, kMethods, sizeof(kMethods) / sizeof(kMethods[0]));
    env->DeleteLocalRef(type);
    return status == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
