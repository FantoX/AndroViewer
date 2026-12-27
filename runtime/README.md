# Windows runtime

UltraViewer is a Windows program. This folder builds what it needs to run on Android, from source. It holds no UltraViewer, Microsoft, Wine or Box64 binaries.

| Part | Version | Job |
|---|---|---|
| Wine | 10.10 | Provides the Windows functions the client calls |
| Box64 | 0.4.4 | Translates the client's x86 code to ARM |
| GNU C Library | 2.39 | Wine and Box64 need it, Android has a different one |
| Wine Gecko | 2.47.4 | Shows the web page inside the client's chat panel |
| [driver](driver) | ours | Hands the client's windows, pointer and keyboard to the app, and the list of connected people |
| [sound](sound) | ours | Plays the client's sound through the app |

## Build

```sh
bash runtime/build.sh              # everything, about half an hour and 8 GB
bash runtime/build.sh wine pack    # single steps: tools sources libc box64 wine server stage pack
```

Ubuntu 22.04 without root is enough. [container.sh](container.sh) does the same in Docker and also packs the source of the LGPL parts, which belongs to every release. Missing compilers are unpacked into the work folder, `~/androviewer` unless `WORK` says otherwise. The result in `.local/runtime` is packed into the app by `app/build.sh`. [unused.txt](unused.txt) lists the parts of Wine that are left out.

The paths of the app's data folder are compiled into the C library, so the package name `org.androviewer.app` cannot be changed without a new build.

## Changes to Wine

Everything is in [wine-10.10.patch](patches/wine-10.10.patch). "Without it" says what went wrong with the genuine client.

| Files | Change | Without it |
|---|---|---|
| `combase` | Calls into another COM context run on the thread that owns it | The client crashes while starting |
| `oleaut32/typelib.c` | Type libraries are written the way Windows reads them: member layout, function counts, default values | Parts of the client that talk through COM can go wrong. The setup creates these files on the phone |
| `kernel32/virtual.c` | `IsBadCodePtr` leaves the zero flag as Windows does | The client's mouse hook is never installed, so remote clicks do nothing |
| `server/hook.c` | A hook library is only used in programs of its own word size, 32 or 64 bit | A hook that cannot load hides the ones after it |
| `kernel32/process.c` | Switching data execution prevention off takes effect | Generated code in the client fails |
| `win32u/sysparams.c` | Monitor handles and return values look like those of Windows | Monitor lists are misread |
| `win32u/menu.c` | No key opens a window's system menu | The app hides title bars, so nobody could see the menu that F10 or Alt alone opens. It swallowed the keys after it, and a session with a PC broke off while it was open |
| `wow64win/user.c` | Fixes the 32-bit version of a window message call | Wrong message names |
| `win32u/input.c` | Input the client creates goes to the display driver first | Remote taps and keys would stay inside the runtime and never reach the phone |
| `server/fd.c`, `ntdll/unix/sync.c` | Short waits end when a clock ticks 64 times a second, as on Windows | Loops that sleep for "1 ms" run 1,000 times a second. The resting client kept more than one processor core busy |
| `server/fd.c`, `server/file.h`, `server/sock.c` | While the app writes a `1` into the file that `ANDROVIEWER_REST` names, the clock ticks 4 times a second. Two seconds after the last network traffic at the earliest | The client polls its own parts all day. In the background it now takes a third of the processor time it took before |
| `server/sock.c` | An attempt to connect ends when the program gives up on it | UltraViewer allows its server two seconds. If the connection opens later, as it often does on mobile networks, it is never used, and the phone gets its ID two minutes late |
| `wineboot` | The computer name comes from the app | Everyone sees the phone as LOCALHOST |
| `nsiproxy.sys` | Network interfaces come from the app, see below | Programs see no network, because Android hides it |
| `mshtml`, `appwiz.cpl` | No offer to download Gecko. It is included | A dialog blocks the start |
| `mshtml/view.c` | A web page inside a window hands its document to our display driver when asked, within the same program | The app could not say who is connected, nor disconnect them: UltraViewer shows that list as a web page |
| `mmdevapi`, `explorer` | Use our sound and display drivers | No window, no sound |
| `ntdll/unix`, `server` | No `/tmp`, refused system calls fail instead of ending the process, server runs as an ARM program for x86 clients | Does not start on Android |
| `configure` | Knows our two drivers | They are not built |

## Changes to Box64 and the C library

[box64-0.4.4.patch](patches/box64-0.4.4.patch):

- A failed 8-byte compare-and-exchange on an unaligned address no longer zeroes a byte. That damaged .NET's data.
- A signal from another thread reaches the guest between two of its instructions, with all registers as they are at that point. Before, it could arrive in the middle of a translated instruction or inside Box64 itself, with registers that did not belong together. .NET stops its threads with such signals whenever it cleans up memory, and the client then ended with an internal error, at about one start in ten.
- A thread that a signal handler moved to another place while it was outside translated code got back the signals that were blocked when it started. Wine starts its threads with signals blocked, so nobody could stop that thread again. The next memory clean-up of .NET waited for it for ever and the client hung.
- Threads see each other's writes in the order an x86 processor guarantees. ARM processors reorder more, and what Box64 offered against it left gaps: on the phone, 72 million of 269 million checks came out in a wrong order, now none do. `BOX64_DYNAREC_STRONGMEM=5` switches this on. It uses ARM's ordered loads and stores, leaves out the stack, and repairs itself where an address is not aligned. The client starts in 23 seconds with it, compared to 31 before.
- A program can no longer block the fault signals that Box64 needs for itself. Before, the next fault ended the program.
- The processor flags survive a system call.
- The floating point state that a signal handler gets no longer covers half of register xmm15, and it includes values held during a system call.
- A memory fault says correctly whether it was a read or a write, taken from the processor instead of guessed.
- Wrong results that random programs brought to light when compared with a PC processor. It is not known whether the client was affected:
  - Floating point registers that were loaded ahead of a loop could hold old values.
  - `pcmpistri` and similar instructions read an old register value inside loops.
  - After some jumps, shifts by zero and string instructions repeated zero times, the flags came from an older operation.
  - Locked instructions on unaligned addresses ended the program. A few of them still do on processors without ARM's atomic instructions, such as Cortex-A53 and A73.
- Guest code is never mapped executable, which Android forbids and the translator does not need.
- File mappings are recorded safely when several threads load files at once.
- No call of `lscpu`, which Android does not have.

[glibc-2.39.patch](patches/glibc-2.39.patch) avoids the system calls for which Android ends an app (`clone3`, `rseq`, `set_robust_list`, `faccessat2`, `accept`) and reads the name server list and shared memory from the app's folder.

## Network list

Android does not let programs list network interfaces the usual way. The app asks Android for them and writes the file `ifaddrs` to its temporary folder, where `nsiproxy.sys` reads it. It has one line for each address. Flags are the usual interface flags, family is 2 or 10:

```text
name,flags,family,scope,address,netmask[,hardware address]
```

Other tables that Android hides, such as `net/route`, can be supplied beside it in the kernel's own format. The app supplies none so far, and a missing table reads as empty.
