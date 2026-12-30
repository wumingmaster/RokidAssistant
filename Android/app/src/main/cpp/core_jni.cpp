#include <jni.h>
#include "leqi.h"

#define CORE(method) Java_party_xiaoyu_leqi_LeqiCore_##method
namespace {
void invalid(JNIEnv *env) {
  env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "Invalid Leqi buffer or size");
}
}
extern "C" JNIEXPORT jlong JNICALL CORE(fragment)(JNIEnv*, jclass, jlong total, jint parts, jint index) {
  return lq_fragment(total, parts, index);
}
extern "C" JNIEXPORT jint JNICALL CORE(snapshot)(JNIEnv*, jclass, jlong received, jlong offset, jlong total, jlong expected) {
  return lq_snapshot(received, offset, total, expected);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(viewfinder)(JNIEnv*, jclass, jlong length, jint minimum) {
  return lq_viewfinder(length, minimum);
}
extern "C" JNIEXPORT jlong JNICALL CORE(resume)(JNIEnv*, jclass, jlong size, jlong partial) {
  return lq_resume(size, partial);
}
extern "C" JNIEXPORT jint JNICALL CORE(mediaProgress)(JNIEnv*, jclass, jlong size, jlong done) {
  return lq_media_progress(size, done);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(hrv)(JNIEnv*, jclass, jlong now, jlong measured, jint hundredths) {
  return lq_hrv(now, measured, hundredths);
}
extern "C" JNIEXPORT jint JNICALL CORE(retrySeconds)(JNIEnv*, jclass, jint failures) {
  return lq_retry_seconds(failures);
}
extern "C" JNIEXPORT jint JNICALL CORE(frames)(JNIEnv*, jclass, jlong interval, jlong duration) {
  return lq_frames(interval, duration);
}
extern "C" JNIEXPORT jlong JNICALL CORE(nextSlot)(JNIEnv*, jclass, jlong slot, jlong elapsed, jlong interval) {
  return lq_next_slot(slot, elapsed, interval);
}
extern "C" JNIEXPORT jdouble JNICALL CORE(feedback)(JNIEnv*, jclass, jdouble previous, jfloat rms, jfloat peak, jdouble duration, jboolean speaker) {
  return lq_feedback(previous, rms, peak, duration, speaker);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(intercom)(JNIEnv*, jclass, jlong length, jint limit) {
  return lq_intercom(length, limit);
}
extern "C" JNIEXPORT jdouble JNICALL CORE(slowRatio)(JNIEnv*, jclass, jdouble fps) {
  return lq_slow_ratio(fps);
}
extern "C" JNIEXPORT jint JNICALL CORE(panoSamples)(JNIEnv*, jclass, jdouble seconds, jint limit) {
  return lq_pano_samples(seconds, limit);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(stackCount)(JNIEnv*, jclass, jlong count) {
  return lq_stack_count(count);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(panShift)(JNIEnv*, jclass, jdouble dx, jdouble dy, jint w, jint h) {
  return lq_pan_shift(dx, dy, w, h);
}

extern "C" JNIEXPORT jbyteArray JNICALL CORE(wave)(JNIEnv *env, jclass, jlong bytes) {
  uint8_t header[44];
  if (!lq_wave(header, bytes, 16000)) { invalid(env); return nullptr; }
  auto out = env->NewByteArray(44);
  if (out) env->SetByteArrayRegion(out, 0, 44, reinterpret_cast<jbyte*>(header));
  return out;
}

extern "C" JNIEXPORT jint JNICALL CORE(peak)(JNIEnv *env, jclass, jbyteArray pcm, jint off, jint n) {
  if (!pcm || off < 0 || n < 0 || off > env->GetArrayLength(pcm) - n) { invalid(env); return 0; }
  auto p = env->GetByteArrayElements(pcm, nullptr);
  if (!p) return 0;
  auto value = lq_peak(reinterpret_cast<uint8_t*>(p + off), n);
  env->ReleaseByteArrayElements(pcm, p, JNI_ABORT);
  return value;
}

extern "C" JNIEXPORT jfloat JNICALL CORE(normalize)(JNIEnv *env, jclass, jbyteArray pcm) {
  if (!pcm) { invalid(env); return 1; }
  auto p = env->GetByteArrayElements(pcm, nullptr);
  if (!p) return 1;
  auto gain = lq_normalize(reinterpret_cast<uint8_t*>(p), env->GetArrayLength(pcm));
  env->ReleaseByteArrayElements(pcm, p, 0);
  return gain;
}

extern "C" JNIEXPORT void JNICALL CORE(levels)(JNIEnv *env, jclass, jshortArray pcm, jint n, jfloatArray out) {
  if (!pcm || !out || n < 0 || n > env->GetArrayLength(pcm) || env->GetArrayLength(out) < 2)
    return invalid(env);
  auto p = env->GetShortArrayElements(pcm, nullptr);
  if (!p) return;
  auto levels = lq_levels_i16(p, n);
  env->ReleaseShortArrayElements(pcm, p, JNI_ABORT);
  jfloat values[] = {levels.rms, levels.peak};
  env->SetFloatArrayRegion(out, 0, 2, values);
}

extern "C" JNIEXPORT jint JNICALL CORE(monitor)(JNIEnv *env, jclass, jshortArray pcm, jint n,
    jshortArray delay, jint pos, jfloat gain, jboolean reverb) {
  if (!pcm || !delay || n < 0 || n > env->GetArrayLength(pcm) || env->IsSameObject(pcm, delay)) {
    invalid(env); return -1;
  }
  auto p = env->GetShortArrayElements(pcm, nullptr);
  if (!p) return -1;
  auto d = env->GetShortArrayElements(delay, nullptr);
  if (!d) { env->ReleaseShortArrayElements(pcm, p, JNI_ABORT); return -1; }
  auto next = lq_monitor(p, n, d, env->GetArrayLength(delay), pos, gain, reverb);
  env->ReleaseShortArrayElements(delay, d, 0);
  env->ReleaseShortArrayElements(pcm, p, 0);
  if (next < 0) invalid(env);
  return next;
}

extern "C" JNIEXPORT void JNICALL CORE(feather)(JNIEnv *env, jclass, jfloatArray out, jint w, jint h) {
  if (!out) return invalid(env);
  auto p = env->GetFloatArrayElements(out, nullptr);
  if (!p) return;
  bool valid = lq_feather(p, env->GetArrayLength(out), w, h);
  env->ReleaseFloatArrayElements(out, p, 0);
  if (!valid) invalid(env);
}

extern "C" JNIEXPORT void JNICALL CORE(yuv)(JNIEnv *env, jclass, jintArray colors, jint w, jint h,
    jobject y, jobject u, jobject v, jint yr, jint ur, jint vr, jint yp, jint up, jint vp) {
  if (!colors || !y || !u || !v) return invalid(env);
  auto plane = [env](jobject b, jint row, jint pixel) -> LqPlane {
    if (row <= 0 || pixel <= 0) return {};
    return {static_cast<uint8_t*>(env->GetDirectBufferAddress(b)),
            size_t(env->GetDirectBufferCapacity(b)), size_t(row), size_t(pixel)};
  };
  LqPlane planes[] = {plane(y,yr,yp), plane(u,ur,up), plane(v,vr,vp)};
  auto p = env->GetIntArrayElements(colors, nullptr);
  if (!p) return;
  bool ok = lq_yuv(reinterpret_cast<const uint32_t*>(p), env->GetArrayLength(colors), w, h, planes);
  env->ReleaseIntArrayElements(colors, p, JNI_ABORT);
  if (!ok) invalid(env);
}

extern "C" JNIEXPORT jint JNICALL CORE(linkAction)(JNIEnv*, jclass, jboolean auth, jboolean bt,
    jboolean started, jboolean ready) {
  return lq_link_action(auth, bt, started, ready);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(updateDue)(JNIEnv*, jclass, jlong age, jboolean checking,
    jlong now, jlong retry) {
  return lq_update_due(age, checking, now, retry);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(eventVisible)(JNIEnv*, jclass, jlong start, jlong end,
    jlong now, jlong until) {
  return lq_event_visible(start, end, now, until);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(block)(JNIEnv*, jclass, jlong total, jlong offset, jlong len) {
  return lq_block(total, offset, len);
}

// All recognized fields are ASCII. No Java string or local reference escapes this call.
template <class Result>
static Result parse(JNIEnv *env, jstring input, Result (*fn)(const uint8_t*,size_t)) {
  if (!input) return fn(nullptr, 0);
  auto p = env->GetStringUTFChars(input, nullptr);
  if (!p) return fn(nullptr, 0);
  auto value = fn(reinterpret_cast<const uint8_t*>(p), env->GetStringUTFLength(input));
  env->ReleaseStringUTFChars(input, p);
  return value;
}
extern "C" JNIEXPORT jlong JNICALL CORE(photoId)(JNIEnv* env, jclass, jstring input) {
  return parse(env,input,lq_photo_id);
}
extern "C" JNIEXPORT jint JNICALL CORE(audioStatus)(JNIEnv* env, jclass, jstring input) {
  return parse(env,input,lq_audio_status);
}
extern "C" JNIEXPORT jboolean JNICALL CORE(homeAvailable)(JNIEnv* env, jclass, jstring input) {
  return parse(env,input,lq_home_available);
}
