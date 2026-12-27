#include <jni.h>
#include <string.h>
#include <sys/socket.h>

// SO_PEERSEC may include the terminating NUL. A prefix, extra MLS categories
// or any other label must fail closed.
static int matches(const char* value, socklen_t size, const char* expected) {
    size_t n = strlen(expected);
    return (size == n || (size == n + 1 && value[n] == '\0')) && memcmp(value, expected, n) == 0;
}

// Inspect the connected socket itself, never a PID that could have been reused.
JNIEXPORT jboolean JNICALL Java_org_jesusos_phoneagent_Access_runtimePeer(JNIEnv* env, jclass type,
                                                                          jint fd,
                                                                          jboolean allowDebug) {
    (void)env;
    (void)type;
    char value[128];
    socklen_t size = sizeof(value);
    if (getsockopt(fd, SOL_SOCKET, SO_PEERSEC, value, &size) != 0) return JNI_FALSE;
    return matches(value, size, "u:r:jesus_runtime:s0") ||
           (allowDebug && matches(value, size, "u:r:su:s0"));
}
