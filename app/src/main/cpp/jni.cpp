#include <jni.h>

#include "translator_core.h"

// Texts cross the border as UTF-8 bytes, because JNI strings use a different encoding.
static std::string to_string(JNIEnv * env, jbyteArray bytes) {
    std::string s(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, (jsize) s.size(), reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

static void fail(JNIEnv * env, const std::string & message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message.c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_de_thailive_translator_device_LlamaModel_nativeLoad(JNIEnv * env, jclass, jbyteArray path, jint threads) {
    std::string error;
    auto model = LocalModel::load(to_string(env, path), threads, error);
    if (!model) { fail(env, error); return 0; }
    return reinterpret_cast<jlong>(model.release());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_de_thailive_translator_device_LlamaModel_nativeComplete(JNIEnv * env, jclass, jlong handle, jbyteArray prompt, jint max_tokens) {
    std::string answer, error;
    if (!reinterpret_cast<LocalModel *>(handle)->complete(to_string(env, prompt), max_tokens, answer, error)) {
        fail(env, error);
        return nullptr;
    }
    jbyteArray out = env->NewByteArray((jsize) answer.size());
    if (out) env->SetByteArrayRegion(out, 0, (jsize) answer.size(), reinterpret_cast<const jbyte *>(answer.data()));
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_de_thailive_translator_device_LlamaModel_nativeCancel(JNIEnv *, jclass, jlong handle) {
    reinterpret_cast<LocalModel *>(handle)->cancel();
}

extern "C" JNIEXPORT void JNICALL
Java_de_thailive_translator_device_LlamaModel_nativeFree(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<LocalModel *>(handle);
}
