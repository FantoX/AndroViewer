package org.androviewer.app;

import android.view.KeyEvent;

/** Windows key numbers for characters and Android keys, on a US keyboard. */
final class Keys {
    private Keys() { }

    private static final String PLAIN = "`-=[]\\;',./", SHIFTED = "~_+{}|:\"<>?";
    private static final int[] OEM = {0xC0, 0xBD, 0xBB, 0xDB, 0xDD, 0xDC, 0xBA, 0xDE, 0xBC, 0xBE, 0xBF};

    /** The key that types c, plus 0x100 if it needs Shift, or 0 if a US keyboard cannot type it. */
    static int forChar(char c) {
        if (c >= 'a' && c <= 'z') return c - 32;
        if (c >= 'A' && c <= 'Z') return c | 0x100;
        if (c >= '0' && c <= '9') return c;
        if (c == ' ') return 0x20;
        if (c == '\t') return 0x09;
        int i = ")!@#$%^&*(".indexOf(c);
        if (i >= 0) return '0' + i | 0x100;
        i = PLAIN.indexOf(c);
        if (i >= 0) return OEM[i];
        i = SHIFTED.indexOf(c);
        return i >= 0 ? OEM[i] | 0x100 : 0;
    }

    static int forCode(int k) {
        if (k >= KeyEvent.KEYCODE_F1 && k <= KeyEvent.KEYCODE_F12) return 0x70 + k - KeyEvent.KEYCODE_F1;
        switch (k) {
            case KeyEvent.KEYCODE_DEL: return 0x08; case KeyEvent.KEYCODE_TAB: return 0x09;
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: return 0x0D;
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B; case KeyEvent.KEYCODE_PAGE_UP: return 0x21; case KeyEvent.KEYCODE_PAGE_DOWN: return 0x22;
            case KeyEvent.KEYCODE_MOVE_END: return 0x23; case KeyEvent.KEYCODE_MOVE_HOME: return 0x24;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25; case KeyEvent.KEYCODE_DPAD_UP: return 0x26; case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27; case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
            case KeyEvent.KEYCODE_INSERT: return 0x2D; case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xA0; case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xA1;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xA2; case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xA3; case KeyEvent.KEYCODE_ALT_LEFT: return 0xA4;
            case KeyEvent.KEYCODE_META_LEFT: return 0x5B;
            default: return 0;
        }
    }

    /** The reverse of forChar. */
    static char toChar(int vk, boolean shift) {
        if (vk == 0x20) return ' ';
        for (char c = '!'; c < 127; c++) if (forChar(c) == (shift ? vk | 0x100 : vk)) return c;
        if (vk >= 0x60 && vk <= 0x69) return (char) ('0' + vk - 0x60);
        int i = vk >= 0x6A && vk <= 0x6F ? vk - 0x6A : -1;
        return i < 0 ? 0 : "*+,-./".charAt(i);
    }

    static boolean extended(int vk) { return vk >= 0x21 && vk <= 0x28 || vk == 0x2D || vk == 0x2E || vk == 0x5B || vk == 0xA3; }

    // Scan codes of the US keyboard, in the order the keys sit on it.
    private static final int[] SCAN = new int[256];
    static {
        put(0x02, "1234567890"); put(0x10, "QWERTYUIOP"); put(0x1E, "ASDFGHJKL"); put(0x2C, "ZXCVBNM");
        int[][] rest = {{0xBD, 0x0C}, {0xBB, 0x0D}, {0x08, 0x0E}, {0x09, 0x0F}, {0xDB, 0x1A}, {0xDD, 0x1B}, {0x0D, 0x1C}, {0xA2, 0x1D}, {0xA3, 0x1D}, {0x11, 0x1D},
            {0xBA, 0x27}, {0xDE, 0x28}, {0xC0, 0x29}, {0xA0, 0x2A}, {0x10, 0x2A}, {0xDC, 0x2B}, {0xBC, 0x33}, {0xBE, 0x34}, {0xBF, 0x35}, {0xA1, 0x36},
            {0xA4, 0x38}, {0x12, 0x38}, {0x20, 0x39}, {0x1B, 0x01}, {0x7A, 0x57}, {0x7B, 0x58}, {0x24, 0x47}, {0x26, 0x48}, {0x21, 0x49}, {0x25, 0x4B},
            {0x27, 0x4D}, {0x23, 0x4F}, {0x28, 0x50}, {0x22, 0x51}, {0x2D, 0x52}, {0x2E, 0x53}, {0x5B, 0x5B}};
        for (int[] r : rest) SCAN[r[0]] = r[1];
        for (int i = 0; i < 10; i++) SCAN[0x70 + i] = 0x3B + i;
    }
    private static void put(int first, String keys) { for (int i = 0; i < keys.length(); i++) SCAN[keys.charAt(i)] = first + i; }
    static int scan(int vk) { return vk >= 0 && vk < 256 ? SCAN[vk] : 0; }
}
