/*
 * AndroViewer display driver: shows Windows programs inside the Android app
 *
 * Every window keeps its pixels in shared memory. The app puts the windows together, shows them and
 * sends touches and keys back. Reading the screen returns the picture the app provides.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */

#if 0
#pragma makedep unix
#endif

#include "config.h"

#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <time.h>
#include <linux/futex.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/un.h>

#include "ntstatus.h"
#define WIN32_NO_STATUS
#include "windef.h"
#include "winbase.h"
#include "wingdi.h"
#include "winuser.h"
#include "shellapi.h"
#include "ntgdi.h"
#include "ntuser.h"
#include "wine/gdi_driver.h"
#include "wine/server.h"
#include "wine/debug.h"
#include "unixlib.h"
#include "protocol.h"

WINE_DEFAULT_DEBUG_CHANNEL(androviewer);

static const struct user_driver_funcs av_funcs;
static int display = -1;                   /* connection to the app */
static struct av_screen *screen;
static DWORD desktop_thread;
static LONG surface_serial;
static UINT64 people_callback;
static __thread BOOL own_pointer_move;     /* set while the driver itself moves the pointer */

enum { WM_AV_INPUT = WM_WINE_FIRST_DRIVER_MSG, WM_AV_PEOPLE, WM_AV_ALIVE };     /* the first one is sent by win32u */


/* messages */

static void send_msg( enum av_type type, HWND hwnd, const int32_t *v, int count, const void *data, size_t size, int fd )
{
    struct av_msg msg = { type, HandleToUlong( hwnd ) };
    struct iovec iov[2] = { { &msg, sizeof(msg) }, { (void *)data, size } };
    union { struct cmsghdr hdr; char buffer[CMSG_SPACE(sizeof(int))]; } control;
    struct msghdr header = { .msg_iov = iov, .msg_iovlen = size ? 2 : 1 };

    if (display == -1) return;
    if (count) memcpy( msg.v, v, count * sizeof(*v) );
    if (fd != -1)
    {
        memset( &control, 0, sizeof(control) );
        header.msg_control = &control;
        header.msg_controllen = sizeof(control);
        control.hdr.cmsg_level = SOL_SOCKET;
        control.hdr.cmsg_type = SCM_RIGHTS;
        control.hdr.cmsg_len = CMSG_LEN(sizeof(int));
        memcpy( CMSG_DATA(&control.hdr), &fd, sizeof(fd) );
    }
    while (sendmsg( display, &header, MSG_NOSIGNAL ) == -1)
    {
        struct pollfd pfd = { display, POLLOUT };
        if (errno == EINTR) continue;
        if (errno != EAGAIN || poll( &pfd, 1, 2000 ) != 1) break;
    }
}

#define SEND( type, hwnd, ... ) do { const int32_t v[] = { __VA_ARGS__ }; \
        send_msg( type, hwnd, v, ARRAY_SIZE(v), NULL, 0, -1 ); } while (0)

static ssize_t receive_msg( struct av_msg *msg, int *fd, int flags )
{
    struct iovec iov = { msg, sizeof(*msg) };
    union { struct cmsghdr hdr; char buffer[CMSG_SPACE(sizeof(int))]; } control;
    struct msghdr header = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = &control, .msg_controllen = sizeof(control) };
    struct cmsghdr *cmsg;
    ssize_t ret;

    *fd = -1;
    while ((ret = recvmsg( display, &header, flags | MSG_CMSG_CLOEXEC )) == -1 && errno == EINTR);
    if (ret <= 0) return ret;
    if ((cmsg = CMSG_FIRSTHDR(&header)) && cmsg->cmsg_level == SOL_SOCKET && cmsg->cmsg_type == SCM_RIGHTS)
        memcpy( fd, CMSG_DATA(cmsg), sizeof(*fd) );
    return ret;
}

static BOOL connect_display(void)
{
    const char *path = getenv( "ANDROVIEWER_DISPLAY" );
    struct sockaddr_un addr = { .sun_family = AF_UNIX };
    struct pollfd pfd;
    struct av_msg msg;
    int fd;

    if (!path || strlen( path ) >= sizeof(addr.sun_path)) return FALSE;
    strcpy( addr.sun_path, path );
    if ((display = socket( AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0 )) == -1) return FALSE;
    if (connect( display, (struct sockaddr *)&addr, sizeof(addr) ))
    {
        ERR( "cannot reach the app: %s\n", strerror( errno ) );
        close( display );
        display = -1;
        return FALSE;
    }
    SEND( AV_HELLO, 0, getpid() );
    pfd.fd = display;
    pfd.events = POLLIN;
    while (poll( &pfd, 1, 10000 ) == 1 && receive_msg( &msg, &fd, 0 ) > 0)
    {
        if (fd == -1) continue;
        if (msg.type == AV_SCREEN)
        {
            screen = mmap( NULL, AV_SIZE, PROT_READ, MAP_SHARED, fd, 0 );
            close( fd );
            if (screen != MAP_FAILED && screen->magic == AV_MAGIC) return TRUE;
            screen = NULL;
            break;
        }
        close( fd );
    }
    ERR( "the app did not answer\n" );
    close( display );
    display = -1;
    return FALSE;
}


/* reading the screen */

typedef struct
{
    struct gdi_physdev dev;
} av_physdev;

static BOOL av_CreateDC( PHYSDEV *dev, const WCHAR *device, const WCHAR *output, const DEVMODEW *mode )
{
    av_physdev *pdev = calloc( 1, sizeof(*pdev) );
    if (!pdev) return FALSE;
    push_dc_driver( dev, &pdev->dev, &av_funcs.dc_funcs );
    return TRUE;
}

static BOOL av_CreateCompatibleDC( PHYSDEV orig, PHYSDEV *dev )
{
    return av_CreateDC( dev, NULL, NULL, NULL );
}

static BOOL av_DeleteDC( PHYSDEV dev )
{
    free( dev );
    return TRUE;
}

static void free_picture( struct gdi_image_bits *bits )
{
    free( bits->ptr );
}

/* A program that shows the screen to somebody reads it again and again. When nothing has changed for a while
 * it gets the picture a little later, which saves half of the work. */
static void wait_for_picture( ULONG now )
{
    static const struct timespec limit = { .tv_nsec = 100 * 1000000 };
    static uint32_t seen;
    static ULONG changed;

    if (__atomic_load_n( &screen->serial, __ATOMIC_ACQUIRE ) != seen) changed = now;
    else if (now - changed > 1000) syscall( SYS_futex, &screen->serial, FUTEX_WAIT, seen, &limit, NULL, 0 );
    seen = __atomic_load_n( &screen->serial, __ATOMIC_ACQUIRE );
}

static DWORD av_GetImage( PHYSDEV dev, BITMAPINFO *info, struct gdi_image_bits *bits, struct bitblt_coords *src )
{
    static ULONG last_look;
    const BYTE *pixels = (const BYTE *)screen + AV_PIXELS;
    const RECT rect = src->visrect;
    ULONG now = NtGetTickCount();
    int y, width, height, left, right, bottom, stride;
    BYTE *copy;

    if (now - last_look > 200)
    {
        last_look = now;
        SEND( AV_LOOK, 0, rect.left, rect.top, rect.right, rect.bottom );
    }
    if (bits && rect.right - rect.left >= 320 && rect.bottom - rect.top >= 320) wait_for_picture( now );

    width = screen->width;
    height = screen->height;
    if (width > AV_MAX_SIDE || height > AV_MAX_SIDE || width * height > AV_MAX_PIXELS) width = height = 0;
    memset( &info->bmiHeader, 0, sizeof(info->bmiHeader) );
    info->bmiHeader.biSize        = sizeof(info->bmiHeader);
    info->bmiHeader.biPlanes      = 1;
    info->bmiHeader.biBitCount    = 24;
    info->bmiHeader.biCompression = BI_RGB;
    if (rect.left >= 0 && rect.top >= 0 && rect.right <= width && rect.bottom <= height)
    {
        info->bmiHeader.biWidth     = width;
        info->bmiHeader.biHeight    = -height;
        info->bmiHeader.biSizeImage = AV_STRIDE(width) * height;
        if (!bits) return ERROR_SUCCESS;  /* only the format was asked for */
        bits->ptr = (void *)pixels;
        bits->is_copy = FALSE;
        bits->free = NULL;
        return ERROR_SUCCESS;
    }

    /* the desktop has just got another size: black where the picture ends */
    stride = AV_STRIDE( rect.right - rect.left );
    info->bmiHeader.biWidth     = rect.right - rect.left;
    info->bmiHeader.biHeight    = rect.top - rect.bottom;
    info->bmiHeader.biSizeImage = stride * (rect.bottom - rect.top);
    if (!bits) return ERROR_SUCCESS;
    if (!(copy = calloc( rect.bottom - rect.top, stride ))) return ERROR_OUTOFMEMORY;
    left   = max( rect.left, 0 );
    right  = min( rect.right, width );
    bottom = min( rect.bottom, height );
    if (right > left)
        for (y = max( rect.top, 0 ); y < bottom; y++)
            memcpy( copy + (y - rect.top) * stride + (left - rect.left) * 3, pixels + y * AV_STRIDE(width) + left * 3, (right - left) * 3 );
    bits->ptr = copy;
    bits->is_copy = TRUE;
    bits->free = free_picture;
    src->x -= rect.left;
    src->y -= rect.top;
    OffsetRect( &src->visrect, -rect.left, -rect.top );
    return ERROR_SUCCESS;
}


/* window pictures */

struct av_surface
{
    struct window_surface header;
    DWORD *bits;
    int    width, height, serial;
};

static void av_surface_set_clip( struct window_surface *base, const RECT *rects, UINT count )
{
}

static BOOL av_surface_flush( struct window_surface *base, const RECT *rect, const RECT *dirty,
                              const BITMAPINFO *color_info, const void *color_bits, BOOL shape_changed,
                              const BITMAPINFO *shape_info, const void *shape_bits )
{
    struct av_surface *surface = (struct av_surface *)base;
    int x, y, stride = color_info->bmiHeader.biWidth, shape_stride = 0;
    RECT rc = shape_changed ? *rect : *dirty;
    BOOL has_alpha = base->alpha_mask != 0;

    rc.left   = max( rc.left, 0 );
    rc.top    = max( rc.top, 0 );
    rc.right  = min( rc.right, surface->width );
    rc.bottom = min( rc.bottom, surface->height );
    if (rc.left >= rc.right || rc.top >= rc.bottom) return TRUE;

    if (shape_bits) shape_stride = shape_info->bmiHeader.biSizeImage / abs( shape_info->bmiHeader.biHeight );

    for (y = rc.top; y < rc.bottom; y++)
    {
        const DWORD *src = (const DWORD *)color_bits + y * stride;
        DWORD *dst = surface->bits + y * surface->width;

        if (shape_bits && !has_alpha)
        {
            const BYTE *shape = (const BYTE *)shape_bits + y * shape_stride;
            for (x = rc.left; x < rc.right; x++)
                dst[x] = (shape[x / 8] & (0x80 >> (x & 7))) ? src[x] | 0xff000000 : 0;
        }
        else memcpy( dst + rc.left, src + rc.left, (rc.right - rc.left) * 4 );
    }
    SEND( AV_DAMAGE, base->hwnd, rc.left, rc.top, rc.right, rc.bottom, surface->serial,
          has_alpha || shape_bits, base->alpha_bits >> 24 );
    return TRUE;
}

static void av_surface_destroy( struct window_surface *base )
{
    struct av_surface *surface = (struct av_surface *)base;
    if (surface->bits) munmap( surface->bits, surface->width * surface->height * 4 );
}

static const struct window_surface_funcs av_surface_funcs =
{
    av_surface_set_clip,
    av_surface_flush,
    av_surface_destroy
};

static BOOL av_CreateWindowSurface( HWND hwnd, BOOL layered, const RECT *rect, struct window_surface **ret )
{
    struct window_surface *previous = *ret;
    struct av_surface *surface;
    BITMAPINFO info = {{ sizeof(info.bmiHeader) }};
    int width = rect->right - rect->left, height = rect->bottom - rect->top, fd;
    size_t size = width * height * 4;

    if (previous && previous->funcs == &av_surface_funcs) return TRUE;
    if (NtUserGetAncestor( hwnd, GA_PARENT ) != NtUserGetDesktopWindow()) return TRUE;
    if (previous) window_surface_release( previous );

    info.bmiHeader.biWidth       = width;
    info.bmiHeader.biHeight      = -height;
    info.bmiHeader.biPlanes      = 1;
    info.bmiHeader.biBitCount    = 32;
    info.bmiHeader.biSizeImage   = size;
    info.bmiHeader.biCompression = BI_RGB;

    if (!(*ret = window_surface_create( sizeof(*surface), &av_surface_funcs, hwnd, rect, &info, 0 ))) return TRUE;
    surface = (struct av_surface *)*ret;
    surface->width = width;
    surface->height = height;
    surface->serial = InterlockedIncrement( &surface_serial );

    if ((fd = memfd_create( "window", MFD_CLOEXEC )) != -1 && !ftruncate( fd, size ))
        surface->bits = mmap( NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0 );
    if (!surface->bits || surface->bits == MAP_FAILED)
    {
        ERR( "no memory for a %dx%d window\n", width, height );
        surface->bits = NULL;
        surface->width = surface->height = 0;
    }
    else
    {
        const int32_t v[] = { width, height, surface->serial };
        send_msg( AV_SURFACE, hwnd, v, ARRAY_SIZE(v), NULL, 0, fd );
    }
    if (fd != -1) close( fd );
    return TRUE;
}


/* windows */

static BOOL is_top_level( HWND hwnd )
{
    return NtUserGetAncestor( hwnd, GA_PARENT ) == NtUserGetDesktopWindow();
}

static void send_name( HWND hwnd, int is_class )
{
    WCHAR buffer[256];
    UNICODE_STRING str = { 0, sizeof(buffer), buffer };
    const int32_t v[] = { is_class };
    int len;

    if (is_class) len = NtUserGetClassName( hwnd, FALSE, &str );
    else len = NtUserInternalGetWindowText( hwnd, buffer, ARRAY_SIZE(buffer) );
    if (len >= 0) send_msg( AV_TITLE, hwnd, v, 1, buffer, len * sizeof(WCHAR), -1 );
}

static void send_order(void)
{
    ULONG count = 256, i;
    HWND *list = NULL;
    NTSTATUS status;

    do
    {
        free( list );
        if (!(list = malloc( count * sizeof(*list) ))) return;
        status = NtUserBuildHwndList( 0, 0, FALSE, FALSE, 0, count, list, &count );
    } while (status == STATUS_BUFFER_TOO_SMALL);

    if (!status)
    {
        uint32_t *order = (uint32_t *)list;
        if (count && list[count - 1] == HWND_BOTTOM) count--;  /* the list ends with this marker */
        count = min( count, 4096 );
        for (i = 0; i < count; i++) order[i] = HandleToUlong( list[i] );
        send_msg( AV_ORDER, 0, NULL, 0, order, count * sizeof(*order), -1 );
    }
    free( list );
}

static BOOL av_WindowPosChanging( HWND hwnd, UINT swp_flags, BOOL shaped, const struct window_rects *rects )
{
    return TRUE;
}

static void av_WindowPosChanged( HWND hwnd, HWND insert_after, HWND owner_hint, UINT swp_flags, BOOL fullscreen,
                                 const struct window_rects *rects, struct window_surface *surface )
{
    UINT style = NtUserGetWindowLongW( hwnd, GWL_STYLE );
    const RECT *rc = &rects->visible;

    if (hwnd == NtUserGetDesktopWindow() || !is_top_level( hwnd )) return;
    if (swp_flags & SWP_SHOWWINDOW)
    {
        send_name( hwnd, 1 );
        send_name( hwnd, 0 );
    }
    SEND( AV_PLACE, hwnd, rc->left, rc->top, rc->right, rc->bottom, !!(style & WS_VISIBLE), style,
          NtUserGetWindowLongW( hwnd, GWL_EXSTYLE ), HandleToUlong( NtUserGetWindowRelative( hwnd, GW_OWNER ) ) );
    if (!(swp_flags & SWP_NOZORDER) || (swp_flags & (SWP_SHOWWINDOW | SWP_HIDEWINDOW))) send_order();
}

static void av_DestroyWindow( HWND hwnd )
{
    SEND( AV_GONE, hwnd, 0 );
}

static void av_SetWindowText( HWND hwnd, const WCHAR *text )
{
    const int32_t v[] = { 0 };
    if ((NtUserGetWindowLongW( hwnd, GWL_STYLE ) & WS_VISIBLE) && is_top_level( hwnd ))
        send_msg( AV_TITLE, hwnd, v, 1, text, min( lstrlenW( text ), 255 ) * sizeof(WCHAR), -1 );
}

static void av_ActivateWindow( HWND hwnd, HWND previous )
{
    SEND( AV_ACTIVE, hwnd, 0 );
}

static UINT av_ShowWindow( HWND hwnd, INT cmd, RECT *rect, UINT swp )
{
    if (!(NtUserGetWindowLongW( hwnd, GWL_STYLE ) & WS_MINIMIZE)) return swp;
    if (rect->left != -32000 || rect->top != -32000)  /* keep minimized windows out of sight */
    {
        OffsetRect( rect, -32000 - rect->left, -32000 - rect->top );
        swp &= ~(SWP_NOMOVE | SWP_NOCLIENTMOVE);
    }
    return swp;
}

static LRESULT av_NotifyIcon( HWND hwnd, UINT msg, NOTIFYICONDATAW *data )
{
    SEND( AV_TRAY, hwnd, msg, data->uID, (data->uFlags & NIF_MESSAGE) ? data->uCallbackMessage : 0, data->uVersion );
    return TRUE;
}

static void av_CleanupIcons( HWND hwnd )
{
}


/* desktop */

static UINT av_UpdateDisplayDevices( const struct gdi_device_manager *manager, void *param )
{
    static const DWORD flags = DISPLAY_DEVICE_ATTACHED_TO_DESKTOP | DISPLAY_DEVICE_PRIMARY_DEVICE | DISPLAY_DEVICE_VGA_COMPATIBLE;
    static const struct pci_id pci_id;
    int width = screen->desk_width, height = screen->desk_height;
    struct gdi_monitor monitor = { .rc_monitor = { 0, 0, width, height }, .rc_work = { 0, 0, width, height } };
    DEVMODEW current, modes[2] = {{
        .dmSize = sizeof(DEVMODEW),
        .dmFields = DM_DISPLAYORIENTATION | DM_PELSWIDTH | DM_PELSHEIGHT | DM_BITSPERPEL | DM_DISPLAYFLAGS | DM_DISPLAYFREQUENCY,
        .dmBitsPerPel = 32, .dmPelsWidth = width, .dmPelsHeight = height, .dmDisplayFrequency = 60,
    }};

    /* with a single mode Wine would make up others and scale the picture to them */
    modes[1] = modes[0];
    modes[1].dmPelsWidth = height;
    modes[1].dmPelsHeight = width;
    current = modes[0];
    current.dmFields |= DM_POSITION;
    manager->add_gpu( "AndroViewer", &pci_id, NULL, param );
    manager->add_source( "Phone", flags, NtUserGetSystemDpiForProcess( NULL ), param );
    manager->add_monitor( &monitor, param );
    manager->add_modes( &current, ARRAY_SIZE(modes), modes, param );
    return STATUS_SUCCESS;
}

static LONG av_ChangeDisplaySettings( DEVMODEW *displays, const WCHAR *primary, HWND hwnd, DWORD flags, void *param )
{
    return DISP_CHANGE_SUCCESSFUL;
}

static BOOL av_CreateDesktop( const WCHAR *name, UINT width, UINT height )
{
    return TRUE;
}

static BOOL av_CreateWindow( HWND hwnd )
{
    HANDLE handle;
    NTSTATUS status;

    if (hwnd != NtUserGetDesktopWindow() || desktop_thread) return TRUE;

    /* this process owns the desktop: wake its message loop when the app sends something */
    if ((status = wine_server_fd_to_handle( display, GENERIC_READ | SYNCHRONIZE, 0, &handle )))
    {
        ERR( "no handle for the display connection: %x\n", (int)status );
        return TRUE;
    }
    SERVER_START_REQ( set_queue_fd )
    {
        req->handle = wine_server_obj_handle( handle );
        status = wine_server_call( req );
    }
    SERVER_END_REQ;
    NtClose( handle );
    if (status) ERR( "cannot watch the display connection: %x\n", (int)status );
    desktop_thread = GetCurrentThreadId();
    SEND( AV_DESKTOP, hwnd, 0 );
    return TRUE;
}


/* input */

static void send_caret(void)
{
    GUITHREADINFO info = { .cbSize = sizeof(info) };
    POINT pos = {0};
    BOOL found = NtUserGetGUIThreadInfo( 0, &info ) && info.hwndCaret;

    if (found)
    {
        pos.x = info.rcCaret.left;
        pos.y = info.rcCaret.bottom;
        NtUserMapWindowPoints( info.hwndCaret, 0, &pos, 1, NtUserGetSystemDpiForProcess( NULL ) );
    }
    SEND( AV_CARET, info.hwndCaret, found, pos.x, pos.y );
}

static BOOL av_ProcessEvents( DWORD mask )
{
    struct av_msg msg;
    BOOL done = FALSE;
    int fd;

    if (GetCurrentThreadId() != desktop_thread) return FALSE;

    while (receive_msg( &msg, &fd, MSG_DONTWAIT ) >= (ssize_t)sizeof(msg))
    {
        HWND hwnd = UlongToHandle( msg.window );
        INPUT input = {0};

        if (fd != -1) close( fd );
        done = TRUE;
        switch (msg.type)
        {
        case AV_MOUSE:
            input.type = INPUT_MOUSE;
            input.mi.dx = msg.v[0];
            input.mi.dy = msg.v[1];
            input.mi.dwFlags = msg.v[2];
            input.mi.mouseData = msg.v[3];
            NtUserSendHardwareInput( 0, 0, &input, 0 );
            break;
        case AV_KEY:
            input.type = INPUT_KEYBOARD;
            input.ki.wVk = msg.v[0];
            input.ki.wScan = msg.v[1];
            input.ki.dwFlags = msg.v[2];
            NtUserSendHardwareInput( 0, 0, &input, 0 );
            break;
        case AV_RESIZE:
            NtUserCallNoParam( NtUserCallNoParam_DisplayModeChanged );
            NtUserPostMessage( HWND_BROADCAST, WM_DISPLAYCHANGE, 32, MAKELPARAM( screen->desk_width, screen->desk_height ) );
            break;
        case AV_POST:
            NtUserPostMessage( hwnd, msg.v[0], (UINT)msg.v[1], msg.v[2] );
            break;
        case AV_MOVE:
            NtUserSetWindowPos( hwnd, 0, msg.v[0], msg.v[1], 0, 0, SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS );
            break;
        case AV_ASK_CARET:
            send_caret();
            break;
        case AV_ASK_PEOPLE:
            NtUserPostMessage( hwnd, WM_AV_PEOPLE, (UINT)msg.v[0], 0 );
            break;
        case AV_ASK_ALIVE:
            NtUserPostMessage( hwnd, WM_AV_ALIVE, 0, 0 );
            break;
        }
    }
    return done;
}

/* Programs that send input mean the shared screen, never this desktop: the app decides what to do with it. */
static void forward_input( const INPUT *inputs, UINT count )
{
    UINT i;

    for (i = 0; i < count; i++)
    {
        if (inputs[i].type == INPUT_MOUSE)
        {
            const MOUSEINPUT *mi = &inputs[i].mi;
            int x = mi->dx, y = mi->dy;
            POINT pos;

            if (mi->dwFlags & MOUSEEVENTF_ABSOLUTE)
            {
                x = (LONGLONG)x * screen->desk_width / 65535;
                y = (LONGLONG)y * screen->desk_height / 65535;
            }
            else
            {
                NtUserGetCursorPos( &pos );
                if (mi->dwFlags & MOUSEEVENTF_MOVE) { x += pos.x; y += pos.y; }
                else { x = pos.x; y = pos.y; }
            }
            if (mi->dwFlags & MOUSEEVENTF_MOVE)
            {
                own_pointer_move = TRUE;
                NtUserSetCursorPos( x, y );
                own_pointer_move = FALSE;
            }
            SEND( AV_INPUT, 0, AV_IN_MOUSE, x, y, mi->mouseData, mi->dwFlags );
        }
        else if (inputs[i].type == INPUT_KEYBOARD)
        {
            const KEYBDINPUT *ki = &inputs[i].ki;
            SEND( AV_INPUT, 0, AV_IN_KEY, ki->wVk, ki->wScan, ki->dwFlags );
        }
    }
}

/* who is connected to this phone. This runs in the thread of the window that shows the list */
static void send_people( HWND hwnd, UINT leave )
{
    struct people_params params = { { people_callback }, HandleToUlong( hwnd ), leave };
    void *list = NULL;
    ULONG size = 0;

    if (!KeUserDispatchCallback( &params.dispatch, sizeof(params), &list, &size ))
        send_msg( AV_PEOPLE, hwnd, NULL, 0, list, size, -1 );
}

static LRESULT av_WindowMessage( HWND hwnd, UINT msg, WPARAM wp, LPARAM lp )
{
    if (msg == WM_AV_PEOPLE) send_people( hwnd, wp );
    if (msg == WM_AV_ALIVE) SEND( AV_ALIVE, hwnd, 0 );
    if (msg != WM_AV_INPUT || hwnd) return 0;
    forward_input( (const INPUT *)lp, wp );
    return TRUE;
}

static BOOL av_SetCursorPos( INT x, INT y )
{
    if (!own_pointer_move) SEND( AV_INPUT, 0, AV_IN_POINTER, x, y );
    return TRUE;
}


/* clipboard */

/* The desktop process has a window that hears of every copy. Text goes on to the phone. */
static LRESULT av_ClipboardWindowProc( HWND hwnd, UINT msg, WPARAM wp, LPARAM lp )
{
    struct get_clipboard_params params = { .size = AV_MAX_PACKET - 1024, .data_only = TRUE };

    if (msg == WM_NCCREATE) return NtUserAddClipboardFormatListener( hwnd );
    if (msg != WM_CLIPBOARDUPDATE || !(params.data = malloc( params.size ))) return 0;
    if (NtUserOpenClipboard( hwnd, 0 ))
    {
        if (NtUserGetClipboardData( CF_UNICODETEXT, &params )) send_msg( AV_COPIED, 0, NULL, 0, params.data, params.size, -1 );
        NtUserCloseClipboard();
    }
    free( params.data );
    return 0;
}


/* pointer shape */

static DWORD *get_cursor_pixels( const ICONINFO *info, int *width, int *height )
{
    char buffer[FIELD_OFFSET( BITMAPINFO, bmiColors[256] )] = {0};
    BITMAPINFO *bmi = (BITMAPINFO *)buffer;
    DWORD *pixels = NULL, *mask = NULL, all = 0;
    HDC hdc = NtGdiCreateCompatibleDC( 0 );
    BITMAP bm;
    int i, count;

    if (!NtGdiExtGetObjectW( info->hbmMask, sizeof(bm), &bm )) goto done;
    *width = bm.bmWidth;
    *height = info->hbmColor ? bm.bmHeight : bm.bmHeight / 2;
    count = *width * *height;
    if (count <= 0 || count * 4 > AV_MAX_PACKET - 1024) goto done;

    bmi->bmiHeader.biSize = sizeof(bmi->bmiHeader);
    bmi->bmiHeader.biWidth = bm.bmWidth;
    bmi->bmiHeader.biHeight = -bm.bmHeight;
    bmi->bmiHeader.biPlanes = 1;
    bmi->bmiHeader.biBitCount = 32;
    bmi->bmiHeader.biSizeImage = bm.bmWidth * bm.bmHeight * 4;
    if (!(mask = malloc( bmi->bmiHeader.biSizeImage )) || !(pixels = calloc( count, 4 ))) goto done;
    NtGdiGetDIBitsInternal( hdc, info->hbmMask, 0, bm.bmHeight, mask, bmi, DIB_RGB_COLORS, 0, 0 );
    if (info->hbmColor)
    {
        bmi->bmiHeader.biHeight = -*height;
        bmi->bmiHeader.biSizeImage = count * 4;
        NtGdiGetDIBitsInternal( hdc, info->hbmColor, 0, *height, pixels, bmi, DIB_RGB_COLORS, 0, 0 );
        for (i = 0; i < count; i++) all |= pixels[i];
        if (!(all & 0xff000000))
            for (i = 0; i < count; i++) pixels[i] = (mask[i] & 0xffffff) ? 0 : pixels[i] | 0xff000000;
    }
    else for (i = 0; i < count; i++)
    {
        BOOL and = mask[i] & 0xffffff, xor = mask[i + count] & 0xffffff;
        pixels[i] = !and ? (xor ? 0xffffffff : 0xff000000) : xor ? 0xff000000 : 0;
    }
done:
    free( mask );
    NtGdiDeleteObjectApp( hdc );
    return pixels;
}

static void av_SetCursor( HWND hwnd, HCURSOR handle )
{
    int32_t v[4] = {0};
    DWORD *pixels = NULL;
    ICONINFO info;

    if (handle && NtUserGetIconInfo( handle, &info, NULL, NULL, NULL, 0 ))
    {
        if ((pixels = get_cursor_pixels( &info, &v[0], &v[1] )))
        {
            v[2] = info.xHotspot;
            v[3] = info.yHotspot;
        }
        else v[0] = v[1] = 0;
        NtGdiDeleteObjectApp( info.hbmColor );
        NtGdiDeleteObjectApp( info.hbmMask );
    }
    send_msg( AV_CURSOR, hwnd, v, 4, pixels, v[0] * v[1] * 4, -1 );
    free( pixels );
}


static const struct user_driver_funcs av_funcs =
{
    .dc_funcs.pCreateCompatibleDC = av_CreateCompatibleDC,
    .dc_funcs.pCreateDC = av_CreateDC,
    .dc_funcs.pDeleteDC = av_DeleteDC,
    .dc_funcs.pGetImage = av_GetImage,
    .dc_funcs.priority = GDI_PRIORITY_GRAPHICS_DRV,

    .pSetCursor = av_SetCursor,
    .pSetCursorPos = av_SetCursorPos,
    .pClipboardWindowProc = av_ClipboardWindowProc,
    .pNotifyIcon = av_NotifyIcon,
    .pCleanupIcons = av_CleanupIcons,
    .pChangeDisplaySettings = av_ChangeDisplaySettings,
    .pUpdateDisplayDevices = av_UpdateDisplayDevices,
    .pCreateDesktop = av_CreateDesktop,
    .pCreateWindow = av_CreateWindow,
    .pDestroyWindow = av_DestroyWindow,
    .pProcessEvents = av_ProcessEvents,
    .pActivateWindow = av_ActivateWindow,
    .pSetWindowText = av_SetWindowText,
    .pShowWindow = av_ShowWindow,
    .pWindowMessage = av_WindowMessage,
    .pWindowPosChanging = av_WindowPosChanging,
    .pCreateWindowSurface = av_CreateWindowSurface,
    .pWindowPosChanged = av_WindowPosChanged,
};

static NTSTATUS av_init( void *arg )
{
    people_callback = ((const struct init_params *)arg)->people;
    if (!connect_display()) return STATUS_UNSUCCESSFUL;
    __wine_set_user_driver( &av_funcs, WINE_GDI_DRIVER_VERSION );
    return STATUS_SUCCESS;
}

const unixlib_entry_t __wine_unix_call_funcs[] =
{
    av_init,
};

C_ASSERT( ARRAYSIZE(__wine_unix_call_funcs) == unix_funcs_count );

#ifdef _WIN64
const unixlib_entry_t __wine_unix_call_wow64_funcs[] =  /* for 32-bit programs */
{
    av_init,
};

C_ASSERT( ARRAYSIZE(__wine_unix_call_wow64_funcs) == unix_funcs_count );
#endif
