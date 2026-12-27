/*
 * AndroViewer display driver: Windows side of the library
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */

#define COBJMACROS
#include <stdarg.h>
#include "ntstatus.h"
#define WIN32_NO_STATUS
#include "windef.h"
#include "winbase.h"
#include "winuser.h"
#include "ole2.h"
#include "mshtml.h"
#include "unixlib.h"

/* UltraViewer's chat window lists who is connected to this computer. The list is a web page with one line for each person,
 * and in that line a button to end the connection. This reads the list as a screen reader would, and can press the button. */

struct people
{
    UINT  leave;
    ULONG len;
    WCHAR text[2000];   /* a line for each person: key, tab, ID, tab, name */
};

static IHTMLElementCollection *elements( IHTMLElement *parent, const WCHAR *tag )
{
    IHTMLElementCollection *all = NULL;
    IHTMLElement2 *inside;
    BSTR name;

    if (FAILED( IHTMLElement_QueryInterface( parent, &IID_IHTMLElement2, (void **)&inside ) )) return NULL;
    name = SysAllocString( tag );
    IHTMLElement2_getElementsByTagName( inside, name, &all );
    SysFreeString( name );
    IHTMLElement2_Release( inside );
    return all;
}

static IHTMLElement *element_at( IHTMLElementCollection *all, LONG i )
{
    IHTMLElement *element = NULL;
    IDispatch *disp = NULL;
    VARIANT index;

    V_VT( &index ) = VT_I4;
    V_I4( &index ) = i;
    if (FAILED( IHTMLElementCollection_item( all, index, index, &disp ) ) || !disp) return NULL;
    IDispatch_QueryInterface( disp, &IID_IHTMLElement, (void **)&element );
    IDispatch_Release( disp );
    return element;
}

/* the first element of this kind, and with this class if one is given */
static IHTMLElement *find_element( IHTMLElement *parent, const WCHAR *tag, const WCHAR *class )
{
    IHTMLElementCollection *all = elements( parent, tag );
    IHTMLElement *found = NULL;
    BSTR has;
    LONG i;

    for (i = 0; all && !found && (found = element_at( all, i )); i++)
    {
        has = NULL;
        IHTMLElement_get_className( found, &has );
        if (class && (!has || lstrcmpW( has, class )))
        {
            IHTMLElement_Release( found );
            found = NULL;
        }
        SysFreeString( has );
        if (found) break;
    }
    if (all) IHTMLElementCollection_Release( all );
    return found;
}

/* the app names people by a number made from their ID */
static UINT get_key( const WCHAR *id )
{
    UINT key = 2166136261u;
    while (*id) key = (key ^ *id++) * 16777619u;
    return key ? key : 1;
}

static BOOL CALLBACK read_page( HWND hwnd, LPARAM lparam )
{
    struct people *people = (struct people *)lparam;
    IHTMLElement *body = NULL, *line, *name, *button, *press = NULL;
    IHTMLElementCollection *lines;
    IHTMLDocument2 *page;
    WCHAR class[32];
    LONG i;

    if (!GetClassNameW( hwnd, class, ARRAY_SIZE(class) ) || lstrcmpW( class, L"Internet Explorer_Server" )) return TRUE;
    if (!(page = (IHTMLDocument2 *)SendMessageW( hwnd, RegisterWindowMessageW( L"AndroViewer page" ), 0, 0 ))) return TRUE;
    IHTMLDocument2_get_body( page, &body );
    lines = body ? elements( body, L"li" ) : NULL;
    for (i = 0; lines && (line = element_at( lines, i )); i++)
    {
        BSTR id = NULL, text = NULL;

        IHTMLElement_get_id( line, &id );
        if (id && *id && (button = find_element( line, L"img", L"closebutton" )))
        {
            UINT key = get_key( id );
            if ((name = find_element( line, L"h3", NULL )))
            {
                IHTMLElement_get_innerText( name, &text );
                IHTMLElement_Release( name );
            }
            if (people->len < ARRAY_SIZE(people->text) - 200)
                people->len += wsprintfW( people->text + people->len, L"%u\t%.40s\t%.100s\n", key, id, text ? text : L"" );
            if (key == people->leave && !press) press = button;
            else IHTMLElement_Release( button );
        }
        SysFreeString( id );
        SysFreeString( text );
        IHTMLElement_Release( line );
    }
    if (lines) IHTMLElementCollection_Release( lines );
    if (body) IHTMLElement_Release( body );
    IHTMLDocument2_Release( page );
    if (press)      /* UltraViewer asks to confirm this, and returns after the answer */
    {
        IHTMLElement_click( press );
        IHTMLElement_Release( press );
    }
    return TRUE;
}

static NTSTATUS WINAPI read_people( void *args, ULONG size )
{
    const struct people_params *params = args;
    struct people people = { params->leave };

    EnumChildWindows( UlongToHandle( params->window ), read_page, (LPARAM)&people );
    return NtCallbackReturn( people.text, people.len * sizeof(WCHAR), STATUS_SUCCESS );
}

BOOL WINAPI DllMain( HINSTANCE instance, DWORD reason, void *reserved )
{
    struct init_params params = { (UINT_PTR)read_people };

    if (reason != DLL_PROCESS_ATTACH) return TRUE;
    DisableThreadLibraryCalls( instance );
    if (__wine_init_unix_call()) return FALSE;
    return !WINE_UNIX_CALL( unix_init, &params );
}
