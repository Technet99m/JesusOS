#include <assert.h>
#include <string.h>
#include <sys/socket.h>

static const char* context;
static socklen_t length;

static int read_label(int fd, int level, int name, void* buffer, socklen_t* size) {
    assert(fd == 7 && level == SOL_SOCKET && name == SO_PEERSEC);
    if (!context) return -1;
    assert(length <= *size);
    memcpy(buffer, context, length);
    *size = length;
    return 0;
}

#define getsockopt read_label
#include "../native/peer.c"

static int accepted(int debug) {
    return Java_org_jesusos_phoneagent_Access_runtimePeer(NULL, NULL, 7, debug);
}

int main(void) {
    assert(!accepted(1));
    context = "u:r:jesus_runtime:s0";
    length = strlen(context);
    assert(accepted(0));
    length++;
    assert(accepted(0));
    length -= 2;
    assert(!accepted(1));
    context = "u:r:jesus_runtime:s0:c10";
    length = strlen(context);
    assert(!accepted(1));
    context = "u:r:su:s0";
    length = strlen(context);
    assert(!accepted(0));
    assert(accepted(1));
    context = "u:r:shell:s0";
    length = strlen(context);
    assert(!accepted(1));
    return 0;
}
