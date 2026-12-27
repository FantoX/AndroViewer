#define _GNU_SOURCE
#include "display.h"

#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <linux/futex.h>
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>

#define MAX_CLIENTS 128
#define BACKGROUND  0xff000000u

struct window {
    struct window *next;
    uint32_t id;
    int client;
    int shown, order;
    struct rect place;
    uint32_t *bits;
    int width, height, serial;
    int translucent, alpha;
};

static struct { int fd, pid; } clients[MAX_CLIENTS];
static int listener = -1, screen_fd = -1, desktop = -1;
static struct av_screen *screen;
static struct window *windows;            // bottom to top
static struct rect dirty;
static int woken = 1;                     // the first display_wait returns at once
static uint32_t pointer[96 * 96];
static int pointer_width, pointer_height, pointer_hot_x, pointer_hot_y;
static display_event on_event;
void (*display_sound)(int fd, int rate);
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed;

static int rect_empty(struct rect r) { return r.left >= r.right || r.top >= r.bottom; }

static struct rect rect_and(struct rect a, struct rect b) {
    if (a.left < b.left) a.left = b.left;
    if (a.top < b.top) a.top = b.top;
    if (a.right > b.right) a.right = b.right;
    if (a.bottom > b.bottom) a.bottom = b.bottom;
    return a;
}

static void add_dirty(struct rect r) {
    struct rect all = { 0, 0, (int)screen->desk_width, (int)screen->desk_height };
    r = rect_and(r, all);
    if (rect_empty(r)) return;
    if (rect_empty(dirty)) dirty = r;
    else {
        if (r.left < dirty.left) dirty.left = r.left;
        if (r.top < dirty.top) dirty.top = r.top;
        if (r.right > dirty.right) dirty.right = r.right;
        if (r.bottom > dirty.bottom) dirty.bottom = r.bottom;
    }
    pthread_cond_signal(&changed);
}

static struct window *find_window(uint32_t id, int client, int create) {
    struct window *w, **last = &windows;
    for (w = windows; w; w = w->next) {
        if (w->id == id) return w;
        last = &w->next;
    }
    if (!create || !(w = calloc(1, sizeof(*w)))) return NULL;
    w->id = id;
    w->client = client;
    w->alpha = 255;
    *last = w;
    return w;
}

static void drop_bits(struct window *w) {
    if (w->bits) munmap(w->bits, (size_t)w->width * w->height * 4);
    w->bits = NULL;
    w->width = w->height = 0;
}

static void remove_window(struct window *w) {
    for (struct window **p = &windows; *p; p = &(*p)->next)
        if (*p == w) { *p = w->next; break; }
    if (w->shown) add_dirty(w->place);
    drop_bits(w);
    free(w);
}

static void set_order(const uint32_t *ids, int count) {   // ids run from top to bottom
    struct window *sorted = NULL, *rest, **last;
    for (int i = 0; i < count; i++)
        for (struct window **p = &windows; *p; p = &(*p)->next)
            if ((*p)->id == ids[i]) {
                struct window *w = *p;
                if (w->order != count - i && w->shown) add_dirty(w->place);
                w->order = count - i;
                *p = w->next;
                w->next = sorted;                          // each next one goes below: build bottom first
                sorted = w;
                break;
            }
    // windows the list does not know yet stay on top until the next list arrives
    rest = windows;
    windows = sorted;
    for (last = &windows; *last; last = &(*last)->next) ;
    *last = rest;
}

static void client_gone(int i) {
    close(clients[i].fd);
    clients[i].fd = -1;
    if (desktop == i) desktop = -1;
    pthread_mutex_lock(&lock);
    for (struct window *w = windows, *next; w; w = next) {
        next = w->next;
        if (w->client == i) remove_window(w);
    }
    pthread_mutex_unlock(&lock);
}

static void send_to(int fd, uint32_t type, uint32_t window, const int32_t *v, int count, int pass) {
    struct av_msg msg = { type, window, { 0 } };
    struct iovec iov = { &msg, sizeof(msg) };
    union { struct cmsghdr hdr; char buffer[CMSG_SPACE(sizeof(int))]; } control;
    struct msghdr header;

    memset(&header, 0, sizeof(header));
    header.msg_iov = &iov;
    header.msg_iovlen = 1;
    if (count) memcpy(msg.v, v, count * sizeof(*v));
    if (pass != -1) {
        memset(&control, 0, sizeof(control));
        header.msg_control = &control;
        header.msg_controllen = sizeof(control);
        control.hdr.cmsg_level = SOL_SOCKET;
        control.hdr.cmsg_type = SCM_RIGHTS;
        control.hdr.cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(&control.hdr), &pass, sizeof(pass));
    }
    while (sendmsg(fd, &header, MSG_NOSIGNAL | MSG_DONTWAIT) == -1 && errno == EINTR) ;
}

// Windows draws some pointers, such as the bar over text, by inverting what is below. They arrive black, and would be lost on a dark picture: a white edge helps.
static void edge_pointer(void) {
    int n = pointer_width * pointer_height;
    for (int i = 0; i < n; i++) if (pointer[i] >> 31 && (pointer[i] & 0x808080)) return;
    for (int i = 0; i < n; i++)
        for (int k = 0; k < 9 && !(pointer[i] >> 24); k++) {
            int x = i % pointer_width + k % 3 - 1, y = i / pointer_width + k / 3 - 1;
            uint32_t near = x < 0 || y < 0 || x >= pointer_width || y >= pointer_height ? 0 : pointer[y * pointer_width + x];
            if (near >> 31 && near != 0xffffffff) pointer[i] = 0xffffffff;
        }
}

static void handle(int i, const struct av_msg *m, const void *data, int size, int fd) {
    struct window *w;
    const int32_t *v = m->v;

    pthread_mutex_lock(&lock);
    switch (m->type) {
    case AV_HELLO:
        clients[i].pid = v[0];
        send_to(clients[i].fd, AV_SCREEN, 0, NULL, 0, screen_fd);
        break;
    case AV_DESKTOP:
        desktop = i;
        break;
    case AV_SURFACE:
        if (fd == -1 || v[0] <= 0 || v[1] <= 0 || v[0] > 16384 || v[1] > 16384 || !(w = find_window(m->window, i, 1))) break;
        {
            struct stat st;
            size_t need = (size_t)v[0] * v[1] * 4;
            void *bits = fstat(fd, &st) || (size_t)st.st_size < need ? MAP_FAILED : mmap(NULL, need, PROT_READ, MAP_SHARED, fd, 0);
            drop_bits(w);
            w->client = i;
            if (bits == MAP_FAILED) break;
            w->bits = bits;
            w->width = v[0];
            w->height = v[1];
            w->serial = v[2];
        }
        break;
    case AV_DAMAGE:
        if (!(w = find_window(m->window, i, 0)) || v[4] != w->serial) break;
        w->translucent = v[5];
        w->alpha = v[6] & 255;
        if (w->shown) {
            struct rect r = { w->place.left + v[0], w->place.top + v[1], w->place.left + v[2], w->place.top + v[3] };
            add_dirty(rect_and(r, w->place));
        }
        break;
    case AV_PLACE:
        if (!(w = find_window(m->window, i, 1))) break;
        if (w->shown) add_dirty(w->place);
        w->place = (struct rect){ v[0], v[1], v[2], v[3] };
        w->shown = v[4];
        if (w->shown) add_dirty(w->place);
        break;
    case AV_ORDER:
        set_order(data, size / 4);
        break;
    case AV_GONE:
        if ((w = find_window(m->window, i, 0))) remove_window(w);
        break;
    case AV_CURSOR:
        pointer_width = pointer_height = 0;
        if (v[0] > 0 && v[1] > 0 && v[0] <= 96 && v[1] <= 96 && size >= v[0] * v[1] * 4) {
            memcpy(pointer, data, v[0] * v[1] * 4);
            pointer_width = v[0];
            pointer_height = v[1];
            pointer_hot_x = v[2];
            pointer_hot_y = v[3];
            edge_pointer();
        }
        woken = 1;
        pthread_cond_signal(&changed);
        break;
    }
    pthread_mutex_unlock(&lock);
    if (on_event && m->type != AV_DAMAGE && m->type != AV_SURFACE && m->type != AV_HELLO) on_event(m, data, size);
}

static void receive(int i) {
    static union { struct av_msg msg; char bytes[AV_MAX_PACKET + sizeof(struct av_msg)]; } packet;
    for (int n = 0; n < 64; n++) {
        struct iovec iov = { &packet, sizeof(packet) };
        union { struct cmsghdr hdr; char buffer[CMSG_SPACE(sizeof(int))]; } control;
        struct msghdr header;
        struct cmsghdr *cmsg;
        int fd = -1;
        ssize_t got;

        memset(&header, 0, sizeof(header));
        header.msg_iov = &iov;
        header.msg_iovlen = 1;
        header.msg_control = &control;
        header.msg_controllen = sizeof(control);
        got = recvmsg(clients[i].fd, &header, MSG_DONTWAIT | MSG_CMSG_CLOEXEC);
        if (got == -1 && (errno == EAGAIN || errno == EINTR)) return;
        if (got <= 0) { client_gone(i); return; }
        if ((cmsg = CMSG_FIRSTHDR(&header)) && cmsg->cmsg_level == SOL_SOCKET && cmsg->cmsg_type == SCM_RIGHTS)
            memcpy(&fd, CMSG_DATA(cmsg), sizeof(fd));
        if (got >= (ssize_t)sizeof(struct av_msg) && packet.msg.type == AV_SOUND) {
            int sound = clients[i].fd;
            clients[i].fd = -1;
            if (display_sound) display_sound(sound, packet.msg.v[0]); else close(sound);
            return;
        }
        if (got >= (ssize_t)sizeof(struct av_msg)) handle(i, &packet.msg, &packet.msg + 1, (int)(got - sizeof(struct av_msg)), fd);
        if (fd != -1) close(fd);
    }
}

static void *serve(void *arg) {
    (void)arg;
    for (;;) {
        struct pollfd fds[MAX_CLIENTS + 1];
        int who[MAX_CLIENTS + 1], n = 1;
        fds[0] = (struct pollfd){ listener, POLLIN, 0 };
        for (int i = 0; i < MAX_CLIENTS; i++)
            if (clients[i].fd != -1) { who[n] = i; fds[n++] = (struct pollfd){ clients[i].fd, POLLIN, 0 }; }
        if (poll(fds, n, -1) == -1) continue;
        for (int k = 1; k < n; k++) if (fds[k].revents) receive(who[k]);
        if (fds[0].revents) {
            int fd = accept4(listener, NULL, NULL, SOCK_CLOEXEC), i;
            struct ucred cred;
            socklen_t len = sizeof(cred);
            if (fd == -1) continue;
            for (i = 0; i < MAX_CLIENTS && clients[i].fd != -1; i++) ;
            // only programs of this very app may connect
            if (i == MAX_CLIENTS || getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &len) || cred.uid != getuid()) close(fd);
            else clients[i].fd = fd;
        }
    }
    return NULL;
}

int display_start(const char *path, int width, int height, display_event event) {
    struct sockaddr_un addr = { .sun_family = AF_UNIX };
    pthread_condattr_t attr;
    pthread_t thread;
    size_t size = AV_SIZE;

    if (screen || strlen(path) >= sizeof(addr.sun_path)) return -1;
    screen_fd = (int)syscall(SYS_memfd_create, "screen", 1u /* MFD_CLOEXEC */);
    if (screen_fd == -1 || ftruncate(screen_fd, (off_t)size)) return -1;
    screen = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, screen_fd, 0);
    if (screen == MAP_FAILED) { screen = NULL; return -1; }
    screen->desk_width = screen->width = width;
    screen->desk_height = screen->height = height;
    screen->magic = AV_MAGIC;

    for (int i = 0; i < MAX_CLIENTS; i++) clients[i].fd = -1;
    pthread_condattr_init(&attr);
    pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
    pthread_cond_init(&changed, &attr);
    on_event = event;

    strcpy(addr.sun_path, path);
    unlink(path);
    listener = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (listener == -1 || bind(listener, (struct sockaddr *)&addr, sizeof(addr)) || listen(listener, 32)) return -1;
    chmod(path, 0600);
    return pthread_create(&thread, NULL, serve, NULL) ? -1 : 0;
}

void display_send(uint32_t type, uint32_t window, const int32_t *v, int count) {
    int i = desktop;
    if (i != -1 && clients[i].fd != -1) send_to(clients[i].fd, type, window, v, count, -1);
}

void display_resize(int width, int height) {
    if (!screen || width < 320 || height < 320 || width > AV_MAX_SIDE || height > AV_MAX_SIDE || width * height > AV_MAX_PIXELS) return;
    pthread_mutex_lock(&lock);
    screen->desk_width = width;
    screen->desk_height = height;
    dirty = (struct rect){ 0, 0, width, height };
    pthread_cond_signal(&changed);
    pthread_mutex_unlock(&lock);
    display_send(AV_RESIZE, 0, NULL, 0);
}

// What programs find when they read the screen: a picture in the middle of the desktop, with one colour (0xRRGGBB) around it.
void display_picture(const uint8_t *rgba, int width, int height, int stride, uint32_t around) {
    static int last[4];
    int now[4] = { (int)screen->desk_width, (int)screen->desk_height, width, height }, row = AV_STRIDE(now[0]);
    uint8_t *place = (uint8_t *)screen + AV_PIXELS;
    if (width < 1 || height < 1 || width > now[0] || height > now[1]) return;
    if (memcmp(last, now, sizeof(now)))
        for (int y = 0; y < now[1]; y++) {
            uint8_t *out = place + (size_t)y * row;
            for (int x = 0; x < now[0]; x++) { out[x * 3] = around; out[x * 3 + 1] = around >> 8; out[x * 3 + 2] = around >> 16; }
        }
    memcpy(last, now, sizeof(now));
    place += (size_t)((now[1] - height) / 2) * row + (now[0] - width) / 2 * 3;
    for (int y = 0; y < height; y++) {
        const uint8_t *restrict in = rgba + (size_t)y * stride;
        uint8_t *restrict out = place + (size_t)y * row;
        for (int x = 0; x < width; x++) { out[x * 3] = in[x * 4 + 2]; out[x * 3 + 1] = in[x * 4 + 1]; out[x * 3 + 2] = in[x * 4]; }
    }
    screen->width = now[0];
    screen->height = now[1];
    __atomic_add_fetch(&screen->serial, 1, __ATOMIC_RELEASE);
    syscall(SYS_futex, &screen->serial, FUTEX_WAKE, INT_MAX, NULL, NULL, 0);
}

void display_size(int *width, int *height) {
    *width = (int)screen->desk_width;
    *height = (int)screen->desk_height;
}

int display_wait(struct rect *area, int timeout_ms) {
    struct timespec until;
    int filled;
    clock_gettime(CLOCK_MONOTONIC, &until);
    until.tv_sec += timeout_ms / 1000;
    until.tv_nsec += (timeout_ms % 1000) * 1000000L;
    if (until.tv_nsec >= 1000000000L) { until.tv_sec++; until.tv_nsec -= 1000000000L; }
    pthread_mutex_lock(&lock);
    while (rect_empty(dirty) && !woken)
        if (timeout_ms < 0) pthread_cond_wait(&changed, &lock);
        else if (pthread_cond_timedwait(&changed, &lock, &until) == ETIMEDOUT) break;
    *area = dirty;
    filled = !rect_empty(dirty);
    memset(&dirty, 0, sizeof(dirty));
    woken = 0;
    pthread_mutex_unlock(&lock);
    return filled;
}

void display_wake(void) {
    pthread_mutex_lock(&lock);
    woken = 1;
    pthread_cond_signal(&changed);
    pthread_mutex_unlock(&lock);
}

void display_touch_all(void) {
    struct rect all = { 0, 0, AV_MAX_SIDE, AV_MAX_SIDE };
    if (!screen) return;
    pthread_mutex_lock(&lock);
    add_dirty(all);
    pthread_mutex_unlock(&lock);
}

static uint32_t blend(uint32_t under, uint32_t over, int alpha) {
    uint32_t a = (over >> 24) * alpha / 255, inv = 255 - a;
    uint32_t rb = ((over & 0xff00ff) * alpha / 255) & 0xff00ff, g = ((over >> 8 & 0xff) * alpha / 255) << 8;
    rb += ((under & 0xff00ff) * inv / 255) & 0xff00ff;
    g += ((under >> 8 & 0xff) * inv / 255) << 8;
    return 0xff000000 | (rb & 0xff00ff) | (g & 0xff00);
}

void display_compose(uint32_t *out, int stride, struct rect area) {
    pthread_mutex_lock(&lock);
    for (int y = area.top; y < area.bottom; y++)
        for (int x = area.left; x < area.right; x++) out[y * stride + x] = BACKGROUND;
    for (struct window *w = windows; w; w = w->next) {
        struct rect r = rect_and(area, w->place), held = { w->place.left, w->place.top, w->place.left + w->width, w->place.top + w->height };
        if (!w->shown || !w->bits) continue;
        r = rect_and(r, held);
        for (int y = r.top; y < r.bottom && r.left < r.right; y++) {
            const uint32_t *src = w->bits + (size_t)(y - w->place.top) * w->width - w->place.left;
            uint32_t *dst = out + y * stride;
            if (w->alpha == 255 && !w->translucent) memcpy(dst + r.left, src + r.left, (r.right - r.left) * 4);
            else if (w->translucent) for (int x = r.left; x < r.right; x++) dst[x] = blend(dst[x], src[x], w->alpha);
            else for (int x = r.left; x < r.right; x++) dst[x] = blend(dst[x], src[x] | 0xff000000, w->alpha);
        }
    }
    pthread_mutex_unlock(&lock);
}

int display_pointer(uint32_t *out, int max, int *width, int *height, int *hot_x, int *hot_y) {
    int shown;
    pthread_mutex_lock(&lock);
    shown = pointer_width > 0 && pointer_width * pointer_height <= max;
    if (shown) memcpy(out, pointer, pointer_width * pointer_height * 4);
    *width = pointer_width;
    *height = pointer_height;
    *hot_x = pointer_hot_x;
    *hot_y = pointer_hot_y;
    pthread_mutex_unlock(&lock);
    return shown;
}

// UltraViewer has reached its server once its light is green and this phone's ID stands in its field. Until then either can be missing.
int display_online(uint32_t id) {
    int green = 0, ink = 0;
    struct window *w;
    pthread_mutex_lock(&lock);
    if ((w = find_window(id, 0, 0)) && w->bits && w->width >= 640 && w->height >= 512) {
        uint32_t light = w->bits[497 * w->width + 73];
        int r = light >> 16 & 255, g = light >> 8 & 255, b = light & 255;
        green = g > r + 40 && g > b + 40;
        for (int y = 232; y < 250; y++) for (int x = 160; x < 300; x++) ink += (w->bits[y * w->width + x] >> 8 & 255) < 100;
    }
    pthread_mutex_unlock(&lock);
    return green && ink;
}

struct av_screen *display_screen(void) { return screen; }
