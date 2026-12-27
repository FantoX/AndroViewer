// Unpacks a .tar.zst file from the app into a folder.
#include "zstd.h"

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static volatile int percent;     // of the archive, read by another thread

struct source {
    ZSTD_DStream *stream;
    ZSTD_inBuffer in;
    int fd;
    off_t at, start, end;
    size_t in_size;
    unsigned char *out;
    size_t out_at, out_have, out_size;
};

static int fill(struct source *s) {
    ZSTD_outBuffer out = { s->out, s->out_size, 0 };
    while (!out.pos) {
        size_t r;
        if (s->in.pos == s->in.size) {
            size_t want = s->end - s->at < (off_t)s->in_size ? (size_t)(s->end - s->at) : s->in_size;
            ssize_t got = want ? pread(s->fd, (void *)s->in.src, want, s->at) : 0;
            if (got < 0) return -1;
            s->at += got;
            percent = (int)((s->at - s->start) * 100 / (s->end - s->start));
            s->in.size = got;
            s->in.pos = 0;
        }
        size_t before = s->in.pos;
        r = ZSTD_decompressStream(s->stream, &out, &s->in);
        if (ZSTD_isError(r)) return -1;
        if (!out.pos && s->in.pos == before && s->at >= s->end) return -1;
    }
    s->out_at = 0;
    s->out_have = out.pos;
    return 0;
}

static int take(struct source *s, int fd, void *to, uint64_t count) {   // to a file, to memory, or nowhere
    while (count) {
        if (s->out_at == s->out_have && fill(s)) return -1;
        size_t n = s->out_have - s->out_at < count ? s->out_have - s->out_at : (size_t)count;
        if (to) { memcpy(to, s->out + s->out_at, n); to = (char *)to + n; }
        if (fd != -1)
            for (size_t done = 0; done < n;) {
                ssize_t w = write(fd, s->out + s->out_at + done, n - done);
                if (w <= 0) return -1;
                done += w;
            }
        s->out_at += n;
        count -= n;
    }
    return 0;
}

static uint64_t octal(const char *p, int n) {
    uint64_t v = 0;
    while (n-- && (*p == ' ' || (*p >= '0' && *p <= '7'))) { if (*p != ' ') v = v * 8 + (*p - '0'); p++; }
    return v;
}

static int unpack(int fd, off_t offset, off_t length, const char *folder) {
    struct source s = { .fd = fd, .at = offset, .start = offset, .end = offset + length };
    char head[512], long_name[4096] = "", long_link[4096] = "", path[8192], name[4096], link[4096];
    int ret = -1;

    s.stream = ZSTD_createDStream();
    ZSTD_DCtx_setParameter(s.stream, ZSTD_d_windowLogMax, 27);
    s.in_size = 1 << 20;
    s.out_size = 1 << 20;
    s.in.src = malloc(s.in_size);
    s.out = malloc(s.out_size);
    if (!s.stream || !s.in.src || !s.out) goto done;
    for (;;) {
        uint64_t size;
        int mode;
        char type;
        if (take(&s, -1, head, 512)) goto done;
        if (!head[0]) { ret = 0; break; }                                 // an empty block ends the archive
        size = octal(head + 124, 12);
        mode = (int)octal(head + 100, 8) & 0777;
        type = head[156];
        if (type == 'L' || type == 'K') {                                 // GNU long name or link
            char *to = type == 'L' ? long_name : long_link;
            if (size >= 4096 || take(&s, -1, to, size) || take(&s, -1, NULL, (512 - size % 512) % 512)) goto done;
            to[size] = 0;
            continue;
        }
        if (long_name[0]) strcpy(name, long_name);
        else if (!memcmp(head + 257, "ustar\0", 6) && head[345]) snprintf(name, sizeof(name), "%.155s/%.100s", head + 345, head);
        else snprintf(name, sizeof(name), "%.100s", head);
        if (long_link[0]) strcpy(link, long_link); else snprintf(link, sizeof(link), "%.100s", head + 157);
        long_name[0] = long_link[0] = 0;
        if (name[0] == '/' || strstr(name, "../")) goto done;
        snprintf(path, sizeof(path), "%s/%s", folder, name);
        if (type == '5') { if (mkdir(path, 0700) && errno != EEXIST) goto done; }
        else if (type == '2') { unlink(path); if (symlink(link, path)) goto done; }
        else if (type == '0' || !type) {
            int to;
            unlink(path);
            if ((to = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, mode | 0600)) == -1) goto done;
            if (take(&s, to, NULL, size)) { close(to); goto done; }
            if (close(to)) goto done;
            if (take(&s, -1, NULL, (512 - size % 512) % 512)) goto done;
        } else goto done;
    }
done:
    if (ret && !errno) errno = EIO;
    ZSTD_freeDStream(s.stream);
    free((void *)s.in.src);
    free(s.out);
    return ret;
}

jint unpack_percent(void) { return percent; }

jint unpack_archive(JNIEnv *env, jclass c, jint fd, jlong offset, jlong length, jstring folder) {
    const char *f = (*env)->GetStringUTFChars(env, folder, NULL);
    errno = percent = 0;
    jint ret = unpack(fd, offset, length, f) ? errno : 0;
    (*env)->ReleaseStringUTFChars(env, folder, f);
    return ret;
}
