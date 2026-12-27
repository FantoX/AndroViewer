// Plays the sound of Windows programs. Every stream has its own connection, see AV_SOUND in protocol.h, and its own thread.
#include "display.h"

#include <aaudio/AAudio.h>
#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <unistd.h>

struct job { int fd, rate; };

static AAudioStream *output(int rate) {
    static const int16_t silence[480 * 2];
    AAudioStreamBuilder *builder;
    AAudioStream *out = NULL;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return NULL;
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setSampleRate(builder, rate);
    AAudioStreamBuilder_setBufferCapacityInFrames(builder, rate / 5);
    if (AAudioStreamBuilder_openStream(builder, &out) != AAUDIO_OK) out = NULL;
    AAudioStreamBuilder_delete(builder);
    if (!out) return NULL;
    for (int left = rate * 60 / 1000; left > 0; left -= 480)     // a start of 60 ms, so that a late packet does not crackle
        if (AAudioStream_write(out, silence, left < 480 ? left : 480, 0) <= 0) break;
    if (AAudioStream_requestStart(out) == AAUDIO_OK) return out;
    AAudioStream_close(out);
    return NULL;
}

static void *play(void *arg) {
    struct job job = *(struct job *)arg;
    struct timeval quiet = { 2, 0 };
    AAudioStream *out = NULL;
    int16_t data[4096];
    free(arg);
    setpriority(PRIO_PROCESS, 0, -16);
    setsockopt(job.fd, SOL_SOCKET, SO_RCVTIMEO, &quiet, sizeof(quiet));
    for (;;) {
        ssize_t got = recv(job.fd, data, sizeof(data), 0);
        int waiting = 0;
        if (got == -1 && errno == EINTR) continue;
        if (got == 0 || (got == -1 && errno != EAGAIN)) break;
        if (got == -1) {                                         // nothing to play: let the sound hardware sleep
            if (out) AAudioStream_close(out);
            out = NULL;
            continue;
        }
        if (!out && !(out = output(job.rate))) continue;
        if (!ioctl(job.fd, FIONREAD, &waiting) && waiting > job.rate * 4 / 5) continue;     // 200 ms behind: catch up
        if (AAudioStream_write(out, data, (int32_t)(got / 4), 200000000) < 0) {             // for example a headset was plugged in
            AAudioStream_close(out);
            out = NULL;
        }
    }
    if (out) AAudioStream_close(out);
    close(job.fd);
    return NULL;
}

void sound_play(int fd, int rate) {
    struct job *job = malloc(sizeof(*job));
    pthread_attr_t attr;
    pthread_t thread;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    if (job && rate >= 4000 && rate <= 192000) {
        *job = (struct job){ fd, rate };
        if (!pthread_create(&thread, &attr, play, job)) return;
    }
    free(job);
    close(fd);
}
