// The app's half of the display connection: accepts the Windows programs, keeps their windows and puts the picture together.
#ifndef ANDROVIEWER_DISPLAY_H
#define ANDROVIEWER_DISPLAY_H

#include <stddef.h>
#include <stdint.h>
#include "protocol.h"

struct rect { int left, top, right, bottom; };

// Called on the connection thread. data holds size bytes and is only valid during the call.
typedef void (*display_event)(const struct av_msg *msg, const void *data, int size);

int  display_start(const char *path, int width, int height, display_event event);  // 0 on success
extern void (*display_sound)(int fd, int rate);                                     // takes over a connection that plays sound, see AV_SOUND
void display_send(uint32_t type, uint32_t window, const int32_t *v, int count);    // to the process that owns the desktop
void display_resize(int width, int height);
void display_size(int *width, int *height);
int  display_wait(struct rect *dirty, int timeout_ms);                             // 1 if dirty was filled in
void display_wake(void);                                                           // makes display_wait return early
void display_touch_all(void);
void display_compose(uint32_t *out, int stride, struct rect area);                 // stride in pixels, 0xAARRGGBB
int  display_pointer(uint32_t *out, int max, int *width, int *height, int *hot_x, int *hot_y);  // 1 if shown
int display_online(uint32_t window);
struct av_screen *display_screen(void);
void display_picture(const uint8_t *rgba, int width, int height, int stride, uint32_t around);

void sound_play(int fd, int rate);                                                 // sound.c: for display_sound

#endif
