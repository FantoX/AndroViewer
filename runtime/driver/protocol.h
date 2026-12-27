/* What the Windows side (the Wine display driver) and the Android side say to each other.
 * One SOCK_SEQPACKET unix socket per Windows process, one av_msg per packet, optional data after it. */
#ifndef ANDROVIEWER_PROTOCOL_H
#define ANDROVIEWER_PROTOCOL_H

#include <stdint.h>

enum av_type
{
    /* Windows to app */
    AV_HELLO = 1,    /* v0 process id */
    AV_DESKTOP,      /* this connection takes the input */
    AV_SURFACE,      /* v0 width, v1 height, v2 serial; descriptor: 32-bit pixels, top down, width * 4 bytes a row */
    AV_DAMAGE,       /* v0-v3 rectangle in the surface, v4 serial, v5 1 if the pixels carry alpha, v6 window alpha */
    AV_PLACE,        /* v0-v3 rectangle on the desktop, v4 shown, v5 style, v6 extended style, v7 owner */
    AV_ORDER,        /* data: window handles from top to bottom */
    AV_GONE,         /* the window was destroyed */
    AV_TITLE,        /* v0 0 title, 1 class; data: UTF-16 */
    AV_ACTIVE,       /* the window became the active one */
    AV_CURSOR,       /* v0 width, v1 height, v2 v3 hot spot; data: ARGB. Width 0 hides the pointer */
    AV_LOOK,         /* a program read the screen */
    AV_INPUT,        /* a program sent input: v0 AV_IN_*, then x y data flags, or key scan flags */
    AV_TRAY,         /* v0 NIM_*, v1 icon id, v2 callback message, v3 version */
    AV_CARET,        /* answer to AV_ASK_CARET: v0 1 if a text field is waiting for typing, v1 v2 where */
    AV_SOUND,        /* this connection only plays sound: v0 rate. After it come packets of 16-bit stereo samples, without av_msg */
    AV_PEOPLE,       /* answer to AV_ASK_PEOPLE. Data: a line of UTF-16 for each person connected to this phone: key, tab, ID, tab, name */
    AV_ALIVE,        /* answer to AV_ASK_ALIVE */
    AV_COPIED,       /* a program put text on the clipboard. Data: UTF-16 */

    /* app to Windows */
    AV_SCREEN = 100, /* descriptor: struct av_screen */
    AV_MOUSE,        /* v0 x, v1 y, v2 MOUSEEVENTF_*, v3 wheel or button data */
    AV_KEY,          /* v0 virtual key, v1 scan code, v2 KEYEVENTF_* */
    AV_RESIZE,       /* the desktop size in av_screen changed */
    AV_POST,         /* post a message: v0 message, v1 wparam, v2 lparam */
    AV_MOVE,         /* v0 v1 new position of a window */
    AV_ASK_CARET,    /* is there a text caret? */
    AV_ASK_PEOPLE,   /* read the list in UltraViewer's chat window. v0 is the key of the person whose connection to end, or 0 */
    AV_ASK_ALIVE,    /* does the program of this window still take messages? */
};

enum { AV_IN_MOUSE = 1, AV_IN_KEY, AV_IN_POINTER };

struct av_msg
{
    uint32_t type;
    uint32_t window;
    int32_t  v[8];
};

#define AV_MAX_PACKET 65536
#define AV_MAGIC      0x52495641
#define AV_PIXELS     4096                 /* offset of the picture */
#define AV_MAX_SIDE   2560
#define AV_MAX_PIXELS (2560 * 1600)
#define AV_STRIDE(width) (((width) * 3 + 3) & ~3)
#define AV_SIZE       (AV_PIXELS + (AV_MAX_PIXELS + AV_MAX_SIDE) * 3)

/* One shared region. The app writes it, every Windows process reads it.
 * The picture is what programs find when they read the screen: 24 bits a pixel, blue first, top down, AV_STRIDE bytes a row. */
struct av_screen
{
    uint32_t magic;
    uint32_t desk_width, desk_height;      /* size of the Windows desktop */
    uint32_t width, height;                /* size of the picture */
    uint32_t serial;                       /* goes up with every new picture; a futex */
};

#endif
