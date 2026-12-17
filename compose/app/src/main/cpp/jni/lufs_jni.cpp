#include <android/log.h>
#include <jni.h>
#include <ebur128.h>

#include <cmath>
#include <vector>

#define LOG_TAG "ftpmusic-lufs"
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_lucasdss_ftpmusic_app_playback_loudness_LibEbur128_analyzeFloatPcm(
    JNIEnv *env,
    jclass /* clazz */,
    jfloatArray samples,
    jint channels,
    jint sampleRate) {
  if (samples == nullptr || channels <= 0 || sampleRate <= 0) {
    return nullptr;
  }
  const jsize len = env->GetArrayLength(samples);
  if (len < channels) {
    return nullptr;
  }
  jfloat *body = env->GetFloatArrayElements(samples, nullptr);
  if (body == nullptr) {
    return nullptr;
  }

  ebur128_state *st = ebur128_init(
      static_cast<unsigned>(channels),
      static_cast<unsigned long>(sampleRate),
      EBUR128_MODE_I | EBUR128_MODE_TRUE_PEAK);
  if (st == nullptr) {
    env->ReleaseFloatArrayElements(samples, body, JNI_ABORT);
    return nullptr;
  }

  const size_t frames = static_cast<size_t>(len / channels);
  int rc = ebur128_add_frames_float(st, body, frames);
  env->ReleaseFloatArrayElements(samples, body, JNI_ABORT);
  if (rc != EBUR128_SUCCESS) {
    ebur128_destroy(&st);
    return nullptr;
  }

  double loudness = 0.0;
  rc = ebur128_loudness_global(st, &loudness);
  if (rc != EBUR128_SUCCESS || !std::isfinite(loudness)) {
    ebur128_destroy(&st);
    return nullptr;
  }

  double peak = 0.0;
  for (int ch = 0; ch < channels; ++ch) {
    double tp = 0.0;
    if (ebur128_true_peak(st, static_cast<unsigned>(ch), &tp) == EBUR128_SUCCESS) {
      if (tp > peak) peak = tp;
    }
  }
  ebur128_destroy(&st);

  jfloatArray out = env->NewFloatArray(2);
  if (out == nullptr) return nullptr;
  jfloat vals[2] = {static_cast<jfloat>(loudness), static_cast<jfloat>(peak)};
  env->SetFloatArrayRegion(out, 0, 2, vals);
  return out;
}
