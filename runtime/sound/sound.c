/*
 * AndroViewer sound driver: one output, whose sound the Android app plays
 *
 * Every stream has its own connection to the app. It carries 16-bit stereo samples at the rate the program chose,
 * at the speed a sound card would take them. There is no microphone, no MIDI and no mixer. Recording what plays
 * ("loopback") can be opened, as programs expect, but it is always as quiet as on a PC that plays nothing.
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

#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/un.h>

#include "ntstatus.h"
#define WIN32_NO_STATUS
#include "windef.h"
#include "winbase.h"
#include "winternl.h"
#include "initguid.h"
#include "audioclient.h"
#include "mmddk.h"
#include "wine/unixlib.h"
#include "../mmdevapi/unixlib.h"
#include "protocol.h"

#define PACKET 480                         /* frames in one packet to the app */

struct stream
{
    pthread_mutex_t lock;
    int fd;                                /* connection to the app, or -1 */
    BOOL playing, quit, is_float, shared;
    DWORD flags;
    UINT rate, channels, bits, align;
    REFERENCE_TIME period;
    HANDLE event;
    BYTE *data;                            /* twice the size the program knows, so that there is always room in one piece */
    UINT32 size, first, held, lent;        /* in frames: that size, where the waiting ones begin, how many, lent to the program */
    UINT64 written, since;                 /* since: up to when frames were taken out, in ns */
    UINT64 quiet;                          /* how many silent frames in a row */
    float volume[2];
};

static ULONG_PTR zero_bits;

static struct stream *lock_stream( stream_handle handle )
{
    struct stream *stream = (struct stream *)(UINT_PTR)handle;
    pthread_mutex_lock( &stream->lock );
    return stream;
}

static NTSTATUS unlock( struct stream *stream, HRESULT *result, HRESULT value )
{
    *result = value;
    pthread_mutex_unlock( &stream->lock );
    return STATUS_SUCCESS;
}

static UINT64 nanoseconds(void)
{
    struct timespec t;
    clock_gettime( CLOCK_MONOTONIC, &t );
    return t.tv_sec * (UINT64)1000000000 + t.tv_nsec;
}


/* formats */

static BOOL usable( const WAVEFORMATEX *fmt, BOOL *is_float )
{
    const WAVEFORMATEXTENSIBLE *ext = (const WAVEFORMATEXTENSIBLE *)fmt;
    UINT bits = fmt->wBitsPerSample;

    *is_float = FALSE;
    if (fmt->wFormatTag == WAVE_FORMAT_IEEE_FLOAT) *is_float = TRUE;
    else if (fmt->wFormatTag == WAVE_FORMAT_EXTENSIBLE)
    {
        if (fmt->cbSize < sizeof(*ext) - sizeof(*fmt)) return FALSE;
        if (IsEqualGUID( &ext->SubFormat, &KSDATAFORMAT_SUBTYPE_IEEE_FLOAT )) *is_float = TRUE;
        else if (!IsEqualGUID( &ext->SubFormat, &KSDATAFORMAT_SUBTYPE_PCM )) return FALSE;
    }
    else if (fmt->wFormatTag != WAVE_FORMAT_PCM) return FALSE;
    if (*is_float ? bits != 32 : bits != 8 && bits != 16 && bits != 24 && bits != 32) return FALSE;
    return fmt->nChannels >= 1 && fmt->nChannels <= 8 && fmt->nSamplesPerSec >= 4000 && fmt->nSamplesPerSec <= 192000 &&
           fmt->nBlockAlign == fmt->nChannels * bits / 8;
}

static void default_format( WAVEFORMATEXTENSIBLE *fmt )
{
    memset( fmt, 0, sizeof(*fmt) );
    fmt->Format.wFormatTag = WAVE_FORMAT_EXTENSIBLE;
    fmt->Format.nChannels = 2;
    fmt->Format.nSamplesPerSec = 48000;
    fmt->Format.wBitsPerSample = fmt->Samples.wValidBitsPerSample = 32;
    fmt->Format.nBlockAlign = 8;
    fmt->Format.nAvgBytesPerSec = 48000 * 8;
    fmt->Format.cbSize = sizeof(*fmt) - sizeof(fmt->Format);
    fmt->dwChannelMask = SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT;
    fmt->SubFormat = KSDATAFORMAT_SUBTYPE_IEEE_FLOAT;
}

static short sample( const struct stream *stream, const BYTE *p, float volume )
{
    float v;
    switch (stream->bits)
    {
    case 8:  v = (p[0] - 128) * 256.0f; break;
    case 16: v = (short)(p[0] | p[1] << 8); break;
    case 24: v = (int)((UINT)p[0] << 8 | (UINT)p[1] << 16 | (UINT)p[2] << 24) / 65536.0f; break;
    default: if (stream->is_float) v = *(const float *)p * 32768.0f; else v = *(const int *)p / 65536.0f;
    }
    v *= volume;
    return v >= 32767.0f ? 32767 : v > -32768.0f ? (short)v : -32768;
}

static void silence( const struct stream *stream, BYTE *p, UINT32 frames )
{
    memset( p, stream->bits == 8 ? 128 : 0, frames * stream->align );
}


/* playing */

static int connect_app( UINT rate )
{
    const char *path = getenv( "ANDROVIEWER_DISPLAY" );
    struct sockaddr_un addr = { .sun_family = AF_UNIX };
    struct av_msg msg = { AV_SOUND, 0, { rate } };
    int fd;

    if (!path || strlen( path ) >= sizeof(addr.sun_path)) return -1;
    strcpy( addr.sun_path, path );
    if ((fd = socket( AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0 )) == -1) return -1;
    if (!connect( fd, (struct sockaddr *)&addr, sizeof(addr) ) && send( fd, &msg, sizeof(msg), MSG_NOSIGNAL ) == sizeof(msg)) return fd;
    close( fd );
    return -1;
}

/* UltraViewer plays silence all the time. After a second of it nothing is sent, and everything goes slower to save the battery. */
static BOOL resting( const struct stream *stream ) { return stream->quiet >= stream->rate; }

/* Takes out what a sound card would have played by now. If the app cannot keep up, the sound is lost, not late. */
static void play( struct stream *stream )
{
    UINT64 now = nanoseconds(), due = (now - stream->since) * stream->rate / 1000000000;
    UINT second = min( 1, stream->channels - 1 ) * stream->bits / 8;
    short out[PACKET * 2];

    if (due >= stream->rate) stream->since = now;                       /* the phone was asleep */
    else stream->since += due * 1000000000 / stream->rate;
    due = min( due, stream->held );
    while (due)
    {
        UINT i, count = min( due, PACKET );
        const BYTE *p = stream->data + stream->first * stream->align;
        short loud = 0;

        for (i = 0; i < count; i++, p += stream->align)
        {
            out[2 * i] = sample( stream, p, stream->volume[0] );
            out[2 * i + 1] = sample( stream, p + second, stream->volume[1] );
            loud |= out[2 * i] | out[2 * i + 1];
        }
        stream->quiet = loud ? 0 : stream->quiet + count;
        if (stream->fd != -1 && !resting( stream )) send( stream->fd, out, count * 4, MSG_NOSIGNAL | MSG_DONTWAIT );
        stream->first += count;
        stream->held -= count;
        due -= count;
    }
}

static NTSTATUS sound_timer_loop( void *args )
{
    struct timer_loop_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    LARGE_INTEGER delay;

    while (!stream->quit)
    {
        if (stream->playing) play( stream );
        if (stream->event) NtSetEvent( stream->event, NULL );
        pthread_mutex_unlock( &stream->lock );
        delay.QuadPart = resting( stream ) ? -600000 : -stream->period;
        NtDelayExecution( FALSE, &delay );
        pthread_mutex_lock( &stream->lock );
    }
    pthread_mutex_unlock( &stream->lock );
    return STATUS_SUCCESS;
}


/* the device */

static NTSTATUS sound_process_attach( void *args )
{
    if (NtCurrentTeb()->WowTebOffset)      /* a 32-bit program must be able to reach the buffer */
    {
        SYSTEM_BASIC_INFORMATION info;
        NtQuerySystemInformation( SystemEmulationBasicInformation, &info, sizeof(info), NULL );
        zero_bits = (ULONG_PTR)info.HighestUserAddress | 0x7fffffff;
    }
    return STATUS_SUCCESS;
}

static NTSTATUS sound_nothing( void *args ) { return STATUS_SUCCESS; }

static NTSTATUS sound_test_connect( void *args )
{
    ((struct test_connect_params *)args)->priority = Priority_Preferred;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_main_loop( void *args )
{
    NtSetEvent( ((struct main_loop_params *)args)->event, NULL );
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_endpoint_ids( void *args )
{
    static const WCHAR name[] = {'P','h','o','n','e',0};
    static const char device[] = "phone";
    struct get_endpoint_ids_params *params = args;
    unsigned int needed = sizeof(struct endpoint) + sizeof(name) + sizeof(device);

    params->default_idx = 0;
    params->num = params->flow == eRender ? 1 : 0;
    params->result = S_OK;
    if (!params->num) return STATUS_SUCCESS;
    if (params->size < needed)
    {
        params->size = needed;
        params->result = HRESULT_FROM_WIN32( ERROR_INSUFFICIENT_BUFFER );
        return STATUS_SUCCESS;
    }
    params->endpoints->name = sizeof(struct endpoint);
    params->endpoints->device = sizeof(struct endpoint) + sizeof(name);
    memcpy( (char *)params->endpoints + params->endpoints->name, name, sizeof(name) );
    memcpy( (char *)params->endpoints + params->endpoints->device, device, sizeof(device) );
    return STATUS_SUCCESS;
}

static NTSTATUS sound_is_format_supported( void *args )
{
    struct is_format_supported_params *params = args;
    BOOL is_float;

    if (!params->fmt_in || (params->share == AUDCLNT_SHAREMODE_SHARED && !params->fmt_out)) params->result = E_POINTER;
    else if (usable( params->fmt_in, &is_float )) params->result = S_OK;
    else if (params->share != AUDCLNT_SHAREMODE_SHARED) params->result = AUDCLNT_E_UNSUPPORTED_FORMAT;
    else
    {
        default_format( params->fmt_out );
        params->result = S_FALSE;
    }
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_mix_format( void *args )
{
    struct get_mix_format_params *params = args;
    default_format( params->fmt );
    params->result = S_OK;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_device_period( void *args )
{
    struct get_device_period_params *params = args;
    if (params->def_period) *params->def_period = 100000;
    if (params->min_period) *params->min_period = 50000;
    params->result = S_OK;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_prop_value( void *args )
{
    ((struct get_prop_value_params *)args)->result = E_NOTIMPL;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_loopback_capture_device( void *args )
{
    static const char device[] = "phone";
    struct get_loopback_capture_device_params *params = args;

    params->result = params->ret_device_len < sizeof(device) ? STATUS_BUFFER_TOO_SMALL : S_OK;
    if (!params->result) memcpy( params->ret_device, device, sizeof(device) );
    params->ret_device_len = sizeof(device);
    return STATUS_SUCCESS;
}


/* streams */

static NTSTATUS sound_create_stream( void *args )
{
    struct create_stream_params *params = args;
    struct stream *stream;
    BOOL is_float, loopback = (params->flags & AUDCLNT_STREAMFLAGS_LOOPBACK) != 0;
    SIZE_T size;

    if (params->flow != eRender && !loopback) { params->result = AUDCLNT_E_DEVICE_INVALIDATED; return STATUS_SUCCESS; }
    if (!usable( params->fmt, &is_float )) { params->result = AUDCLNT_E_UNSUPPORTED_FORMAT; return STATUS_SUCCESS; }
    params->result = E_OUTOFMEMORY;
    if (!(stream = calloc( 1, sizeof(*stream) ))) return STATUS_SUCCESS;

    stream->shared = params->share == AUDCLNT_SHAREMODE_SHARED;
    stream->flags = params->flags;
    stream->is_float = is_float;
    stream->rate = params->fmt->nSamplesPerSec;
    stream->channels = params->fmt->nChannels;
    stream->bits = params->fmt->wBitsPerSample;
    stream->align = params->fmt->nBlockAlign;
    stream->period = params->period;
    stream->size = params->duration * stream->rate / 10000000;
    stream->volume[0] = stream->volume[1] = 1.0f;
    size = (SIZE_T)stream->size * 2 * stream->align;
    if (NtAllocateVirtualMemory( GetCurrentProcess(), (void **)&stream->data, zero_bits, &size, MEM_COMMIT, PAGE_READWRITE ))
    {
        free( stream );
        return STATUS_SUCCESS;
    }
    pthread_mutex_init( &stream->lock, NULL );
    stream->fd = loopback ? -1 : connect_app( stream->rate );
    if (loopback) stream->quiet = stream->rate;                         /* there is never anything to record */
    *params->channel_count = stream->channels;
    *params->stream = (stream_handle)(UINT_PTR)stream;
    params->result = S_OK;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_release_stream( void *args )
{
    struct release_stream_params *params = args;
    struct stream *stream = (struct stream *)(UINT_PTR)params->stream;
    SIZE_T size = 0;

    if (params->timer_thread)
    {
        stream->quit = TRUE;
        NtWaitForSingleObject( params->timer_thread, FALSE, NULL );
        NtClose( params->timer_thread );
    }
    if (stream->fd != -1) close( stream->fd );
    NtFreeVirtualMemory( GetCurrentProcess(), (void **)&stream->data, &size, MEM_RELEASE );
    pthread_mutex_destroy( &stream->lock );
    free( stream );
    params->result = S_OK;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_start( void *args )
{
    struct start_params *params = args;
    struct stream *stream = lock_stream( params->stream );

    if ((stream->flags & AUDCLNT_STREAMFLAGS_EVENTCALLBACK) && !stream->event) return unlock( stream, &params->result, AUDCLNT_E_EVENTHANDLE_NOT_SET );
    if (stream->playing) return unlock( stream, &params->result, AUDCLNT_E_NOT_STOPPED );
    stream->playing = TRUE;
    stream->since = nanoseconds();
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_stop( void *args )
{
    struct stop_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    BOOL was = stream->playing;

    stream->playing = FALSE;
    return unlock( stream, &params->result, was ? S_OK : S_FALSE );
}

static NTSTATUS sound_reset( void *args )
{
    struct reset_params *params = args;
    struct stream *stream = lock_stream( params->stream );

    if (stream->playing) return unlock( stream, &params->result, AUDCLNT_E_NOT_STOPPED );
    if (stream->lent) return unlock( stream, &params->result, AUDCLNT_E_BUFFER_OPERATION_PENDING );
    stream->first = stream->held = 0;
    stream->written = 0;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_render_buffer( void *args )
{
    struct get_render_buffer_params *params = args;
    struct stream *stream = lock_stream( params->stream );

    if (stream->lent) return unlock( stream, &params->result, AUDCLNT_E_OUT_OF_ORDER );
    if (!params->frames) return unlock( stream, &params->result, S_OK );
    if (params->frames > stream->size - stream->held) return unlock( stream, &params->result, AUDCLNT_E_BUFFER_TOO_LARGE );
    if (stream->first + stream->held + params->frames > stream->size * 2)
    {
        memmove( stream->data, stream->data + stream->first * stream->align, stream->held * stream->align );
        stream->first = 0;
    }
    *params->data = stream->data + (stream->first + stream->held) * stream->align;
    silence( stream, *params->data, params->frames );
    stream->lent = params->frames;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_release_render_buffer( void *args )
{
    struct release_render_buffer_params *params = args;
    struct stream *stream = lock_stream( params->stream );

    if (params->written_frames)
    {
        if (!stream->lent) return unlock( stream, &params->result, AUDCLNT_E_OUT_OF_ORDER );
        if (params->written_frames > stream->lent) return unlock( stream, &params->result, AUDCLNT_E_INVALID_SIZE );
        if (params->flags & AUDCLNT_BUFFERFLAGS_SILENT) silence( stream, stream->data + (stream->first + stream->held) * stream->align, params->written_frames );
        stream->held += params->written_frames;
        stream->written += params->written_frames;
    }
    stream->lent = 0;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_capture_buffer( void *args )
{
    struct get_capture_buffer_params *params = args;

    *params->data = NULL;
    *params->frames = 0;
    *params->flags = 0;
    params->result = AUDCLNT_S_BUFFER_EMPTY;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_release_capture_buffer( void *args )
{
    struct release_capture_buffer_params *params = args;
    params->result = params->done ? AUDCLNT_E_OUT_OF_ORDER : S_OK;      /* there never was one */
    return STATUS_SUCCESS;
}

static NTSTATUS sound_get_buffer_size( void *args )
{
    struct get_buffer_size_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    *params->frames = stream->size;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_latency( void *args )
{
    struct get_latency_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    *params->latency = stream->period + 600000;                         /* the app holds back about 60 ms */
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_current_padding( void *args )
{
    struct get_current_padding_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    *params->padding = stream->held;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_next_packet_size( void *args )
{
    struct get_next_packet_size_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    *params->frames = 0;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_frequency( void *args )
{
    struct get_frequency_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    *params->freq = stream->shared ? (UINT64)stream->rate * stream->align : stream->rate;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_get_position( void *args )
{
    struct get_position_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    LARGE_INTEGER stamp, freq;

    if (params->device) return unlock( stream, &params->result, E_NOTIMPL );
    *params->pos = stream->written - stream->held;
    if (stream->shared) *params->pos *= stream->align;
    if (params->qpctime)
    {
        NtQueryPerformanceCounter( &stamp, &freq );
        *params->qpctime = stamp.QuadPart * (INT64)10000000 / freq.QuadPart;
    }
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_set_volumes( void *args )
{
    struct set_volumes_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    UINT i;

    for (i = 0; i < 2; i++)
    {
        UINT c = min( i, stream->channels - 1 );
        stream->volume[i] = params->master_volume * params->volumes[c] * params->session_volumes[c];
    }
    pthread_mutex_unlock( &stream->lock );
    return STATUS_SUCCESS;
}

static NTSTATUS sound_set_event_handle( void *args )
{
    struct set_event_handle_params *params = args;
    struct stream *stream = lock_stream( params->stream );

    if (!(stream->flags & AUDCLNT_STREAMFLAGS_EVENTCALLBACK)) return unlock( stream, &params->result, AUDCLNT_E_EVENTHANDLE_NOT_EXPECTED );
    if (stream->event) return unlock( stream, &params->result, HRESULT_FROM_WIN32( ERROR_INVALID_NAME ) );
    stream->event = params->event;
    return unlock( stream, &params->result, S_OK );
}

static NTSTATUS sound_set_sample_rate( void *args )
{
    ((struct set_sample_rate_params *)args)->result = E_NOTIMPL;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_is_started( void *args )
{
    struct is_started_params *params = args;
    struct stream *stream = lock_stream( params->stream );
    return unlock( stream, &params->result, stream->playing ? S_OK : S_FALSE );
}


/* MIDI and mixer: zero devices */

static NTSTATUS sound_midi_init( void *args ) { *((struct midi_init_params *)args)->err = DRV_SUCCESS; return STATUS_SUCCESS; }

static NTSTATUS sound_midi_out_message( void *args )
{
    struct midi_out_message_params *params = args;
    params->notify->send_notify = FALSE;
    *params->err = MMSYSERR_NOERROR;
    return STATUS_SUCCESS;
}

static NTSTATUS sound_midi_notify_wait( void *args ) { *((struct midi_notify_wait_params *)args)->quit = TRUE; return STATUS_SUCCESS; }
static NTSTATUS sound_aux_message( void *args ) { *((struct aux_message_params *)args)->err = MMSYSERR_NOERROR; return STATUS_SUCCESS; }

const unixlib_entry_t __wine_unix_call_funcs[] =
{
    sound_process_attach, sound_nothing, sound_main_loop, sound_get_endpoint_ids, sound_create_stream, sound_release_stream,
    sound_start, sound_stop, sound_reset, sound_timer_loop, sound_get_render_buffer, sound_release_render_buffer,
    sound_get_capture_buffer, sound_release_capture_buffer, sound_is_format_supported, sound_get_loopback_capture_device,
    sound_get_mix_format, sound_get_device_period, sound_get_buffer_size, sound_get_latency, sound_get_current_padding,
    sound_get_next_packet_size, sound_get_frequency, sound_get_position, sound_set_volumes, sound_set_event_handle,
    sound_set_sample_rate, sound_test_connect, sound_is_started, sound_get_prop_value, sound_nothing, sound_midi_init,
    sound_nothing, sound_midi_out_message, sound_midi_out_message, sound_midi_notify_wait, sound_aux_message,
};
C_ASSERT( ARRAYSIZE(__wine_unix_call_funcs) == funcs_count );


/* the same for 32-bit programs, whose pointers are shorter */

typedef UINT PTR32;

static NTSTATUS sound32_test_connect( void *args )
{
    struct { PTR32 name; enum driver_priority priority; } *p = args;
    p->priority = Priority_Preferred;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_main_loop( void *args )
{
    struct { PTR32 event; } *p = args;
    NtSetEvent( ULongToHandle( p->event ), NULL );
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_endpoint_ids( void *args )
{
    struct { EDataFlow flow; PTR32 endpoints; unsigned int size; HRESULT result; unsigned int num, default_idx; } *p = args;
    struct get_endpoint_ids_params params = { .flow = p->flow, .endpoints = ULongToPtr( p->endpoints ), .size = p->size };
    sound_get_endpoint_ids( &params );
    p->size = params.size;
    p->result = params.result;
    p->num = params.num;
    p->default_idx = params.default_idx;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_create_stream( void *args )
{
    struct { PTR32 name, device; EDataFlow flow; AUDCLNT_SHAREMODE share; UINT flags; REFERENCE_TIME duration, period; PTR32 fmt; HRESULT result;
             PTR32 channel_count, stream; } *p = args;
    struct create_stream_params params = { .flow = p->flow, .share = p->share, .flags = p->flags, .duration = p->duration, .period = p->period,
             .fmt = ULongToPtr( p->fmt ), .channel_count = ULongToPtr( p->channel_count ), .stream = ULongToPtr( p->stream ) };
    sound_create_stream( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_release_stream( void *args )
{
    struct { stream_handle stream; PTR32 timer_thread; HRESULT result; } *p = args;
    struct release_stream_params params = { .stream = p->stream, .timer_thread = ULongToHandle( p->timer_thread ) };
    sound_release_stream( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_render_buffer( void *args )
{
    struct { stream_handle stream; UINT32 frames; HRESULT result; PTR32 data; } *p = args;
    BYTE *data = NULL;
    struct get_render_buffer_params params = { .stream = p->stream, .frames = p->frames, .data = &data };
    sound_get_render_buffer( &params );
    p->result = params.result;
    *(PTR32 *)ULongToPtr( p->data ) = PtrToUlong( data );
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_capture_buffer( void *args )
{
    struct { stream_handle stream; HRESULT result; PTR32 data, frames, flags, devpos, qpcpos; } *p = args;
    *(PTR32 *)ULongToPtr( p->data ) = 0;
    *(UINT *)ULongToPtr( p->frames ) = 0;
    *(UINT *)ULongToPtr( p->flags ) = 0;
    p->result = AUDCLNT_S_BUFFER_EMPTY;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_is_format_supported( void *args )
{
    struct { PTR32 device; EDataFlow flow; AUDCLNT_SHAREMODE share; PTR32 fmt_in, fmt_out; HRESULT result; } *p = args;
    struct is_format_supported_params params = { .flow = p->flow, .share = p->share, .fmt_in = ULongToPtr( p->fmt_in ), .fmt_out = ULongToPtr( p->fmt_out ) };
    sound_is_format_supported( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_loopback_capture_device( void *args )
{
    struct { PTR32 name, device, ret_device; UINT32 ret_device_len; HRESULT result; } *p = args;
    struct get_loopback_capture_device_params params = { .ret_device = ULongToPtr( p->ret_device ), .ret_device_len = p->ret_device_len };
    sound_get_loopback_capture_device( &params );
    p->ret_device_len = params.ret_device_len;
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_mix_format( void *args )
{
    struct { PTR32 device; EDataFlow flow; PTR32 fmt; HRESULT result; } *p = args;
    default_format( ULongToPtr( p->fmt ) );
    p->result = S_OK;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_device_period( void *args )
{
    struct { PTR32 device; EDataFlow flow; HRESULT result; PTR32 def_period, min_period; } *p = args;
    struct get_device_period_params params = { .def_period = ULongToPtr( p->def_period ), .min_period = ULongToPtr( p->min_period ) };
    sound_get_device_period( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

#define ONE_ANSWER( name, member ) \
static NTSTATUS sound32_##name( void *args ) \
{ \
    struct { stream_handle stream; HRESULT result; PTR32 answer; } *p = args; \
    struct name##_params params = { .stream = p->stream, .member = ULongToPtr( p->answer ) }; \
    sound_##name( &params ); \
    p->result = params.result; \
    return STATUS_SUCCESS; \
}
ONE_ANSWER( get_buffer_size, frames )
ONE_ANSWER( get_latency, latency )
ONE_ANSWER( get_current_padding, padding )
ONE_ANSWER( get_next_packet_size, frames )
ONE_ANSWER( get_frequency, freq )

static NTSTATUS sound32_get_position( void *args )
{
    struct { stream_handle stream; BOOL device; HRESULT result; PTR32 pos, qpctime; } *p = args;
    struct get_position_params params = { .stream = p->stream, .device = p->device, .pos = ULongToPtr( p->pos ), .qpctime = ULongToPtr( p->qpctime ) };
    sound_get_position( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_set_volumes( void *args )
{
    struct { stream_handle stream; float master_volume; PTR32 volumes, session_volumes; } *p = args;
    struct set_volumes_params params = { .stream = p->stream, .master_volume = p->master_volume, .volumes = ULongToPtr( p->volumes ),
             .session_volumes = ULongToPtr( p->session_volumes ) };
    return sound_set_volumes( &params );
}

static NTSTATUS sound32_set_event_handle( void *args )
{
    struct { stream_handle stream; PTR32 event; HRESULT result; } *p = args;
    struct set_event_handle_params params = { .stream = p->stream, .event = ULongToHandle( p->event ) };
    sound_set_event_handle( &params );
    p->result = params.result;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_get_prop_value( void *args )
{
    struct { PTR32 device; EDataFlow flow; PTR32 guid, prop; HRESULT result; } *p = args;
    p->result = E_NOTIMPL;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_midi_init( void *args )
{
    struct { PTR32 err; } *p = args;
    *(UINT *)ULongToPtr( p->err ) = DRV_SUCCESS;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_midi_out_message( void *args )
{
    struct { UINT dev_id, msg, user, param_1, param_2; PTR32 err, notify; } *p = args;
    *(BOOL *)ULongToPtr( p->notify ) = FALSE;                           /* send_notify comes first in it */
    *(UINT *)ULongToPtr( p->err ) = MMSYSERR_NOERROR;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_midi_notify_wait( void *args )
{
    struct { PTR32 quit, notify; } *p = args;
    *(BOOL *)ULongToPtr( p->quit ) = TRUE;
    return STATUS_SUCCESS;
}

static NTSTATUS sound32_aux_message( void *args )
{
    struct { UINT dev_id, msg, user, param_1, param_2; PTR32 err; } *p = args;
    *(UINT *)ULongToPtr( p->err ) = MMSYSERR_NOERROR;
    return STATUS_SUCCESS;
}

const unixlib_entry_t __wine_unix_call_wow64_funcs[] =
{
    sound_process_attach, sound_nothing, sound32_main_loop, sound32_get_endpoint_ids, sound32_create_stream, sound32_release_stream,
    sound_start, sound_stop, sound_reset, sound_timer_loop, sound32_get_render_buffer, sound_release_render_buffer,
    sound32_get_capture_buffer, sound_release_capture_buffer, sound32_is_format_supported, sound32_get_loopback_capture_device,
    sound32_get_mix_format, sound32_get_device_period, sound32_get_buffer_size, sound32_get_latency, sound32_get_current_padding,
    sound32_get_next_packet_size, sound32_get_frequency, sound32_get_position, sound32_set_volumes, sound32_set_event_handle,
    sound_set_sample_rate, sound32_test_connect, sound_is_started, sound32_get_prop_value, sound_nothing, sound32_midi_init,
    sound_nothing, sound32_midi_out_message, sound32_midi_out_message, sound32_midi_notify_wait, sound32_aux_message,
};
C_ASSERT( ARRAYSIZE(__wine_unix_call_wow64_funcs) == funcs_count );
