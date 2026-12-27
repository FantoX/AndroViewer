#!/bin/bash
# Builds the Windows runtime of the app from source, on Ubuntu 22.04 (WSL works too). It needs no root: compilers that are
# missing are unpacked into the work folder. Takes about half an hour and 8 GB.
#   runtime/build.sh             everything
#   runtime/build.sh wine pack   only these steps
#   runtime/build.sh offer       source.tar.zst: the source of the parts whose licences ask for it, as it was built
# Result: .local/runtime/{libbox64.so,libwineserver.so,runtime.tar.zst}, which app/build.sh puts into the app.
set -eo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; out="$here/../.local/runtime"
work="${WORK:-$HOME/androviewer}"; jobs="${JOBS:-$(nproc)}"
base=/data/data/org.androviewer.app/files; rt=$base/rt      # where the files end up on the phone: the C library has this built in
arm=$work/arm/usr; dev=$work/x64dev/usr; libc=$work/gi$rt
gecko=wine-gecko-2.47.4-x86     # Wine's web page engine, which UltraViewer's chat panel needs. It is a 32-bit program, so one half is enough.
mkdir -p "$work" "$out"; cd "$work"
export PATH="$work/mingw/usr/bin:$arm/bin:$PATH"

packages() {    # names, target folder: unpacks Ubuntu packages without installing them
    local to=$1; shift; mkdir -p "$to" "$to.deb"
    (cd "$to.deb" && apt-get download "$@" && for d in *.deb; do dpkg -x "$d" "$to"; done)
}
arm_gcc() { LD_LIBRARY_PATH=$arm/lib/x86_64-linux-gnu aarch64-linux-gnu-gcc "$@"; }
arm_strip() { LD_LIBRARY_PATH=$arm/lib/x86_64-linux-gnu aarch64-linux-gnu-strip "$@"; }

step_tools() {
    packages "$work/mingw" binutils-mingw-w64-{i686,x86-64} gcc-mingw-w64-base gcc-mingw-w64-{i686,x86-64}-win32{,-runtime} mingw-w64-common mingw-w64-{i686,x86-64}-dev
    for a in i686 x86_64; do for t in gcc gcc-ar; do ln -sf $a-w64-mingw32-$t-win32 mingw/usr/bin/$a-w64-mingw32-$t; done; done
    packages "$work/arm" binutils-aarch64-linux-gnu {cpp,gcc}{,-11}-aarch64-linux-gnu gcc-11-aarch64-linux-gnu-base lib{gcc-11-dev,gcc-s1,c6,gomp1,itm1,atomic1,asan6,lsan0,tsan0,ubsan1,hwasan0,stdc++6}-arm64-cross linux-libc-dev-arm64-cross
    packages "$work/x64dev" libgnutls28-dev nettle-dev libgnutls30 libnettle8 libhogweed6 libgmp10 libtasn1-6 libp11-kit0 libidn2-0 libunistring2 libffi8
    mkdir -p kh; for i in linux asm asm-generic; do ln -sfn $arm/aarch64-linux-gnu/include/$i kh/$i; done
}

source_of() {   # folder, address, tag, patch
    [ -d $1/.git ] || git clone -q --depth 1 --branch $3 $2 $1
    if git -C $1 diff --quiet; then git -C $1 apply "$here/patches/$4"; fi
}
step_sources() {
    source_of wine https://gitlab.winehq.org/wine/wine.git wine-10.10 wine-10.10.patch
    source_of box64 https://github.com/ptitSeb/box64.git v0.4.4 box64-0.4.4.patch
    source_of glibc https://sourceware.org/git/glibc.git release/2.39/master glibc-2.39.patch
    if [ ! -d $gecko ]; then
        curl -fsSLo gecko.tar.xz https://dl.winehq.org/wine/wine-gecko/2.47.4/$gecko.tar.xz
        echo "2cfc8d5c948602e21eff8a78613e1826f2d033df9672cace87fed56e8310afb6  gecko.tar.xz" | sha256sum -c --quiet
        tar xJf gecko.tar.xz; rm gecko.tar.xz
    fi
    [ -d zstd/.git ] || git clone -q --depth 1 --branch v1.5.6 https://github.com/facebook/zstd.git zstd
    (cd zstd/build/single_file_libs && ./create_single_file_decoder.sh >/dev/null)
    mkdir -p "$out/../third_party"; cp zstd/build/single_file_libs/zstddeclib.c zstd/lib/zstd{,_errors}.h zstd/LICENSE "$out/../third_party/"
}

step_libc() {   # the GNU C library, for ARM programs in this app's own folder
    rm -rf gb gi; mkdir gb; cd gb
    export LD_LIBRARY_PATH=$arm/lib/x86_64-linux-gnu
    CC=aarch64-linux-gnu-gcc CFLAGS="-O2 -g0" ../glibc/configure -q --host=aarch64-linux-gnu --build=x86_64-linux-gnu --prefix=$rt --libdir=$rt/lib --with-headers=$work/kh \
        --disable-werror --disable-nscd --enable-kernel=4.14 --without-selinux --disable-profile --disable-build-nscd --disable-mathvec > conf.log
    make -j$jobs CXX= > make.log; make install CXX= DESTDIR=$work/gi > inst.log
    unset LD_LIBRARY_PATH; cd ..
    mkdir -p bin; cat > bin/avcc <<X
#!/bin/sh
# ARM compiler for programs that use the C library above
export LD_LIBRARY_PATH=$arm/lib/x86_64-linux-gnu
exec $arm/bin/aarch64-linux-gnu-gcc -nostdinc -isystem $arm/lib/gcc-cross/aarch64-linux-gnu/11/include -isystem $libc/include -isystem $work/kh \
    -B$libc/lib -L$libc/lib --sysroot=$work/gi -Wl,--dynamic-linker=$rt/lib/ld-linux-aarch64.so.1 -Wl,-rpath-link,$libc/lib "\$@"
X
    chmod +x bin/avcc
}

step_box64() {
    mkdir -p bb; cd bb
    printf 'set(CMAKE_SYSTEM_NAME Linux)\nset(CMAKE_SYSTEM_PROCESSOR aarch64)\nset(CMAKE_C_COMPILER %s)\nset(CMAKE_ASM_COMPILER %s)\nset(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)\n' $work/bin/avcc $work/bin/avcc > tc.cmake
    cmake ../box64 -G Ninja -DCMAKE_TOOLCHAIN_FILE=$PWD/tc.cmake -DCMAKE_BUILD_TYPE=Release -DARM64=ON -DARM_DYNAREC=ON -DNOLOADADDR=ON -DNO_LIB_INSTALL=ON -DNO_CONF_INSTALL=ON -DBAD_SIGNAL=ON > conf.log
    ninja -j$jobs > make.log; cd ..
    arm_strip -o "$out/libbox64.so" bb/box64
}

step_wine() {
    ours() { local to=wine/dlls/$1 f; shift; mkdir -p $to; for f; do tr -d '\r' < "$f" | cmp -s - "$to/${f##*/}" || tr -d '\r' < "$f" > "$to/${f##*/}"; done; }
    ours wineandroviewer.drv "$here"/driver/*
    ours wineandrosound.drv "$here"/sound/* "$here/driver/protocol.h"
    mkdir -p wb; cd wb
    [ Makefile -nt ../wine/configure ] || GNUTLS_CFLAGS="-I$dev/include -I$dev/include/x86_64-linux-gnu" GNUTLS_LIBS="-L$dev/lib/x86_64-linux-gnu -lgnutls" CFLAGS=-O2 CROSSCFLAGS=-O2 \
        LDFLAGS="-L$dev/lib/x86_64-linux-gnu -Wl,-rpath-link,$dev/lib/x86_64-linux-gnu" ../wine/configure -q --prefix=/opt/wine --enable-archs=i386,x86_64 --disable-tests \
        --without-{x,wayland,alsa,pulse,oss,opengl,osmesa,vulkan,gstreamer,ffmpeg,dbus,sdl,usb,udev,unwind,fontconfig,cups,sane,gphoto,capi,krb5,gssapi,netapi,opencl,pcap,pcsclite,v4l2,gettext} > conf.log
    make -j$jobs > make.log; make -j$jobs install-lib DESTDIR=$work/wi > inst.log; cd ..
}

step_server() { # Wine's server runs natively. It is the program that holds everything together, and the busiest one.
    rm -rf ws; mkdir ws; cd ws
    printf '#include <stdarg.h>\n#include "config.h"\n#undef HAVE_EPOLL_PWAIT2   /* Android does not let apps use this system call */\n' > android.h
    for f in ../wine/server/*.c; do echo $f; done | xargs -P $jobs -I{} sh -c "$work/bin/avcc -O2 -include ./android.h -D__WINESRC__ -DANDROVIEWER_X86_CLIENTS \
        -DBINDIR='\"$base/wine/bin\"' -DDATADIR='\"$base/wine/share\"' -I../wine/server -I../wb/include -I../wine/include -c {} -o \$(basename {} .c).o"
    $work/bin/avcc -static -O2 *.o -o wineserver -s 2>&1 | grep -v "Using 'get\|in function" || true
    cp wineserver "$out/libwineserver.so"; cd ..
}

step_stage() {  # what goes to the phone, without symbols and without what UltraViewer never uses
    rm -rf stage; mkdir -p stage/rt/lib stage/rt/etc stage/x64
    for l in ld-linux-aarch64.so.1 libc.so.6 lib{m.so.6,dl.so.2,pthread.so.0,rt.so.1,resolv.so.2,util.so.1,anl.so.1}; do cp -L $libc/lib/$l stage/rt/lib/; done
    cp -L $arm/aarch64-linux-gnu/lib/libgcc_s.so.1 stage/rt/lib/
    for f in stage/rt/lib/*; do arm_strip --strip-unneeded $f; done
    for l in lib{gnutls.so.30,nettle.so.8,hogweed.so.6,gmp.so.10,tasn1.so.6,p11-kit.so.0,idn2.so.0,unistring.so.2,ffi.so.8}; do cp -L $dev/lib/x86_64-linux-gnu/$l stage/x64/; done
    for l in lib{freetype.so.6,png16.so.16,z.so.1,brotlidec.so.1,brotlicommon.so.1,gcc_s.so.1}; do cp -L "$(ldconfig -p | grep -m1 "$l (libc6,x86-64)" | sed 's/.*=> //')" stage/x64/; done
    chmod 755 stage/rt/lib/* stage/x64/*
    cp -a wi/opt/wine stage/wine; cd stage/wine
    mkdir -p share/wine/gecko; cp -a $work/$gecko share/wine/gecko/
    (cd share/wine/gecko/$gecko; rm -rf browser dictionaries gmp-clearkey {libEGL,libGLESv2,mozavcodec,mozavutil,AccessibleMarshal}.dll)   # Firefox's own parts, 3D and video
    rm -rf bin/wineserver share/man share/applications       # the native server takes the place of this one
    find bin lib/wine/x86_64-unix -type f -print0 | xargs -0 file | grep ELF | cut -d: -f1 | xargs strip --strip-unneeded
    for a in i386:i686 x86_64:x86_64; do
        cd lib/wine/${a%:*}-windows; find . -name '*.a' -delete
        grep -v '^#' "$here/unused.txt" | tr -s ' \n' '\n' | while read -r p; do [ -z "$p" ] || find . -maxdepth 1 -iname "$p" -delete; done
        local list; list=$(find . -type f | sort)               # first the whole list: strip puts temporary files here
        xargs -P $jobs -n 1 ${a#*:}-w64-mingw32-strip <<< "$list"
        xargs -P $jobs -n 1 $work/wb/tools/winebuild/winebuild --builtin <<< "$list"    # strip removes the mark that says "part of Wine"
        cd ../../..
    done
    cd ../..; du -sm stage/*
}

step_pack() { tar --format=gnu --sort=name --mtime=@0 --owner=0 --group=0 -C stage -cf - wine rt x64 | zstd -q -T0 -19 -f -o "$out/runtime.tar.zst"; ls -l "$out"; }

step_offer() {  # needs "deb-src" lines in apt's list. Run it after the build.
    rm -rf offer; mkdir -p offer/ubuntu; ln -s ../wine ../glibc ../box64 ../zstd offer/
    (cd offer/ubuntu && apt-get source -q --download-only gnutls28 nettle gmp libtasn1-6 libidn2 libunistring p11-kit libffi freetype libpng1.6 zlib brotli > ../../offer.log)
    tar --exclude=.git -chf - -C offer . | zstd -q -T0 -12 -f -o "$out/source.tar.zst"; ls -l "$out/source.tar.zst"
}

for s in ${*:-tools sources libc box64 wine server stage pack}; do echo "== $s"; step_$s; cd "$work"; done
