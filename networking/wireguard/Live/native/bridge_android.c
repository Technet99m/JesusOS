#include "_cgo_export.h"
#include <jni.h>

#define API(method) Java_org_jesusos_wgmanager_NativeDevice_##method

JNIEXPORT jlong JNICALL API(open)(JNIEnv *env, jclass cls, jint fd, jint port) {
  return wgOpen(fd, port);
}
JNIEXPORT jint JNICALL API(socket)(JNIEnv *env, jclass cls, jlong id,
                                   jboolean ipv6) {
  return wgSocket(id, ipv6);
}
JNIEXPORT jboolean JNICALL API(configure)(JNIEnv *env, jclass cls, jlong id,
                                          jstring config) {
  const char *text = (*env)->GetStringUTFChars(env, config, NULL);
  if (!text)
    return JNI_FALSE;
  int ok = wgConfigure(id, (char *)text);
  (*env)->ReleaseStringUTFChars(env, config, text);
  return ok;
}
JNIEXPORT jlongArray JNICALL API(stats)(JNIEnv *env, jclass cls, jlong id) {
  int64_t data[3] = {0};
  wgStats(id, &data[0], &data[1], &data[2]);
  jlongArray result = (*env)->NewLongArray(env, 3);
  if (result)
    (*env)->SetLongArrayRegion(env, result, 0, 3, (const jlong *)data);
  return result;
}
JNIEXPORT void JNICALL API(close)(JNIEnv *env, jclass cls, jlong id) {
  wgClose(id);
}
