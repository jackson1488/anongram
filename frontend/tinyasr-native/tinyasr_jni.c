/*
 * AnonGram Android bridge to TinyASR V10; vendored TinyASR source has its own
 * Apache-2.0 license (vendor/tinyasr/LICENSE).
 */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <time.h>
#include "tinyasr.h"
#include "tinylid.h"

#define JNI_METHOD(name) Java_com_anongram_app_features_chats_media_voice_stt_tinyasr_TinyAsrNative_##name

/* A model outlives all its streams, even if the host releases its own reference first.
 * Kotlin serializes all native calls. Only the engine owner may use these handles. */
typedef struct { tinyasr_models *model; unsigned references; } model_ref;
typedef struct { tinyasr_session *session; model_ref *owner; } live_ref;
typedef struct { tinyasr_file *file; model_ref *owner; } file_ref;
#define REF(type, handle) ((type *)(intptr_t)(handle))
#define HANDLE(ptr) ((jlong)(intptr_t)(ptr))

static void fail(JNIEnv *env, const char *reason) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls) (*env)->ThrowNew(env, cls, reason && *reason ? reason : "TinyASR initialization failed");
}
static void release_model(model_ref *owner) {
    if (owner && --owner->references == 0) {
        tinyasr_free(owner->model);
        free(owner);
    }
}
static double monotonic_seconds(void) {
    struct timespec t;
    return clock_gettime(CLOCK_MONOTONIC, &t) == 0
        ? (double)t.tv_sec + (double)t.tv_nsec / 1e9 : 0.0;
}

/* NewStringUTF takes modified UTF-8, not ordinary UTF-8. Use the standard
 * byte-array constructor to preserve e.g. non-BMP characters in recognition. */
static jstring utf8(JNIEnv *env, const char *s) {
    if (!s) return NULL;
    size_t size = strlen(s);
    if (size > INT32_MAX) { fail(env, "TinyASR text too large"); return NULL; }
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)size);
    if (!bytes) return NULL;
    if (size > 0) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)size, (const jbyte *)s);
    if ((*env)->ExceptionCheck(env)) return NULL;
    jclass cls = (*env)->FindClass(env, "java/lang/String");
    if (!cls) return NULL;
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>", "([BLjava/lang/String;)V");
    if (!ctor) return NULL;
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    return charset ? (jstring)(*env)->NewObject(env, cls, ctor, bytes, charset) : NULL;
}

/* Load bounded, verified local TinyLID / VAD files. The API copies their
 * buffers; release those promptly. TinyASR itself streams its larger model. */
static uint8_t *read_file(const char *path, size_t *size) {
    *size = 0;
    FILE *file = fopen(path, "rb");
    if (!file) return NULL;
    if (fseek(file, 0, SEEK_END) != 0) { fclose(file); return NULL; }
    long length = ftell(file);
    if (length <= 0 || length > 128L*1024L*1024L || fseek(file, 0, SEEK_SET) != 0) {
        fclose(file); return NULL;
    }
    uint8_t *data = malloc((size_t)length);
    if (!data) { fclose(file); return NULL; }
    size_t actual = fread(data, 1, (size_t)length, file);
    fclose(file);
    if (actual != (size_t)length) { free(data); return NULL; }
    *size = actual;
    return data;
}

JNIEXPORT jint JNICALL JNI_METHOD(nativeVersion)(JNIEnv *env, jobject self) {
    return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL JNI_METHOD(loadModel)(JNIEnv *env, jobject self, jstring asr, jstring vad, jstring para) {
    if (!asr || !vad) { fail(env, "Missing TinyASR model path"); return 0; }
    const char *asr_path = (*env)->GetStringUTFChars(env, asr, NULL);
    if (!asr_path) return 0;
    const char *vad_path = (*env)->GetStringUTFChars(env, vad, NULL);
    const char *para_path = vad_path && para ? (*env)->GetStringUTFChars(env, para, NULL) : NULL;
    char error[512] = {0};
    tinyasr_models *model = NULL;
    if (vad_path && (!para || para_path)) {
        model = tinyasr_load_file(asr_path, vad_path, error, sizeof error);
        if (model && para_path && !tinyasr_set_para_file(model, para_path, error, sizeof error)) {
            tinyasr_free(model);
            model = NULL;
        }
    }
    (*env)->ReleaseStringUTFChars(env, asr, asr_path);
    if (vad_path) (*env)->ReleaseStringUTFChars(env, vad, vad_path);
    if (para_path) (*env)->ReleaseStringUTFChars(env, para, para_path);
    if (!model) { fail(env, error); return 0; }
    /* Keep one inference thread to avoid pinning cores or oversubscribing the device. */
    tinyasr_set_threads(model, 1);
    model_ref *owner = malloc(sizeof(*owner));
    if (!owner) { tinyasr_free(model); fail(env, "TinyASR allocation failed"); return 0; }
    *owner = (model_ref){model, 1};
    return HANDLE(owner);
}
JNIEXPORT void JNICALL JNI_METHOD(freeModel)(JNIEnv *env, jobject self, jlong handle) {
    release_model(REF(model_ref, handle));
}

JNIEXPORT jlong JNICALL JNI_METHOD(startSession)(JNIEnv *env, jobject self, jlong model, jstring language) {
    model_ref *owner = REF(model_ref, model);
    if (!owner || !language) { fail(env, "Missing TinyASR model or language"); return 0; }
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    char error[512] = {0};
    tinyasr_session *session = tinyasr_session_new(owner->model, lang, monotonic_seconds, 0, 0, error, sizeof error);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!session) { fail(env, error); return 0; }
    live_ref *stream = malloc(sizeof(*stream));
    if (!stream) { tinyasr_session_free(session); fail(env, "TinyASR allocation failed"); return 0; }
    owner->references++;
    *stream = (live_ref){session, owner};
    return HANDLE(stream);
}

JNIEXPORT jstring JNICALL JNI_METHOD(push)(JNIEnv *env, jobject self, jlong handle, jfloatArray pcm) {
    live_ref *stream = REF(live_ref, handle);
    if (!stream || !pcm) { fail(env, "Missing TinyASR session or PCM"); return NULL; }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (!length) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) return NULL;
    const char *result = tinyasr_session_push(stream->session, samples, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return utf8(env, result);
}
JNIEXPORT jstring JNICALL JNI_METHOD(finish)(JNIEnv *env, jobject self, jlong handle) {
    live_ref *stream = REF(live_ref, handle);
    return stream ? utf8(env, tinyasr_session_finish(stream->session)) : NULL;
}
JNIEXPORT void JNICALL JNI_METHOD(freeSession)(JNIEnv *env, jobject self, jlong handle) {
    live_ref *stream = REF(live_ref, handle);
    if (!stream) return;
    tinyasr_session_free(stream->session);
    release_model(stream->owner);
    free(stream);
}

JNIEXPORT jlong JNICALL JNI_METHOD(startFile)(JNIEnv *env, jobject self, jlong model, jstring language) {
    model_ref *owner = REF(model_ref, model);
    if (!owner || !language) { fail(env, "Missing TinyASR model or language"); return 0; }
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    char error[512] = {0};
    tinyasr_file *file = tinyasr_file_new(owner->model, lang, 0, error, sizeof error);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!file) { fail(env, error); return 0; }
    file_ref *stream = malloc(sizeof(*stream));
    if (!stream) { tinyasr_file_free(file); fail(env, "TinyASR allocation failed"); return 0; }
    owner->references++;
    *stream = (file_ref){file, owner};
    return HANDLE(stream);
}
JNIEXPORT void JNICALL JNI_METHOD(pushFile)(JNIEnv *env, jobject self, jlong handle, jfloatArray pcm) {
    file_ref *stream = REF(file_ref, handle);
    if (!stream || !pcm) { fail(env, "Missing TinyASR file stream or PCM"); return; }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (!length) return;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) return;
    tinyasr_file_push(stream->file, samples, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
}
JNIEXPORT void JNICALL JNI_METHOD(finishFile)(JNIEnv *env, jobject self, jlong handle) {
    file_ref *stream = REF(file_ref, handle);
    if (stream) tinyasr_file_finish(stream->file);
}
JNIEXPORT jstring JNICALL JNI_METHOD(nextFile)(JNIEnv *env, jobject self, jlong handle) {
    file_ref *stream = REF(file_ref, handle);
    return stream ? utf8(env, tinyasr_file_next(stream->file)) : NULL;
}
JNIEXPORT void JNICALL JNI_METHOD(freeFile)(JNIEnv *env, jobject self, jlong handle) {
    file_ref *stream = REF(file_ref, handle);
    if (!stream) return;
    tinyasr_file_free(stream->file);
    release_model(stream->owner);
    free(stream);
}

JNIEXPORT jlong JNICALL JNI_METHOD(loadLid)(JNIEnv *env, jobject self, jstring path, jstring vad) {
    if (!path || !vad) { fail(env, "Missing TinyLID or VAD path"); return 0; }
    const char *lid_path = (*env)->GetStringUTFChars(env, path, NULL);
    if (!lid_path) return 0;
    size_t length = 0;
    uint8_t *data = read_file(lid_path, &length);
    (*env)->ReleaseStringUTFChars(env, path, lid_path);
    TinylidModel *model = data ? tinylid_load(data, length) : NULL;
    free(data);
    if (!model) { fail(env, "TinyLID model could not be loaded"); return 0; }
    const char *vad_path = (*env)->GetStringUTFChars(env, vad, NULL);
    int ok = 0;
    if (vad_path) {
        data = read_file(vad_path, &length);
        (*env)->ReleaseStringUTFChars(env, vad, vad_path);
        if (data) ok = tinylid_set_vad(model, data, length) == 0;
        free(data);
    }
    if (!ok) { tinylid_free(model); fail(env, "TinyLID VAD could not be loaded"); return 0; }
    tinylid_set_threads(model, 1);
    return HANDLE(model);
}
JNIEXPORT jstring JNICALL JNI_METHOD(identifyLid)(JNIEnv *env, jobject self, jlong handle, jfloatArray pcm, jstring candidates) {
    TinylidModel *model = REF(TinylidModel, handle);
    if (!model || !pcm || !candidates) { fail(env, "Missing TinyLID model, PCM or candidates"); return NULL; }
    jsize length = (*env)->GetArrayLength(env, pcm);
    if (!length) return NULL;
    const char *langs = (*env)->GetStringUTFChars(env, candidates, NULL);
    if (!langs) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    char lang[32] = {0};
    int status = 0;
    if (samples) {
        status = tinylid_detect(model, samples, (size_t)length, langs, lang, sizeof lang, NULL);
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    }
    (*env)->ReleaseStringUTFChars(env, candidates, langs);
    if (status < 0) { fail(env, "TinyLID detection failed"); return NULL; }
    return status == 1 ? utf8(env, lang) : NULL;
}
JNIEXPORT void JNICALL JNI_METHOD(freeLid)(JNIEnv *env, jobject self, jlong handle) {
    TinylidModel *model = REF(TinylidModel, handle);
    if (model) tinylid_free(model);
}
