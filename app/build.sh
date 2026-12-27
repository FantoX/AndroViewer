#!/bin/bash
# Builds .local/AndroViewer.apk with the Android SDK tools, on Linux or in Git Bash on Windows. No Gradle, no downloads.
#   bash app/build.sh                  the app to install
#   VERSION=2.0.7 bash app/build.sh    with this version instead of the one in the manifest
# The runtime comes from runtime/build.sh and is expected in .local/runtime.
set -eo pipefail
cd "$(dirname "$0")/.."
if [ "$OS" = Windows_NT ]; then
    host=windows-x86_64; exe=.exe
    sdk="$(cygpath -m "${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}")"; jdk="$(cygpath -m "${JAVA_HOME:-/c/Program Files/Android/Android Studio/jbr}")"
else
    host=linux-x86_64; exe=
    sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"; jdk="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
fi
tools="$sdk/build-tools/36.0.0"; platform="$sdk/platforms/android-36/android.jar"
clang="$sdk/ndk/27.1.12297006/toolchains/llvm/prebuilt/$host/bin/clang$exe"
java() { "$jdk/bin/java$exe" -Xmx1g "$@"; }
jar() { "$jdk/bin/jar$exe" "$@"; }
signer() { java -jar "$tools/lib/apksigner.jar" "$@"; }

out=.local/app; lib=$out/lib/arm64-v8a; keys=.local/signing; parts=.local/runtime; zstd=.local/third_party
rm -rf $out; mkdir -p $out/gen $out/classes $lib

"$clang" --target=aarch64-linux-android26 -O2 -Wall -Wextra -Wno-unused-parameter -fvisibility=hidden -shared -fPIC -I$zstd -Iruntime/driver \
    app/native/*.c $zstd/zstddeclib.c -laaudio -landroid -lEGL -lGLESv3 -llog -Wl,-z,max-page-size=16384 -s -o $lib/libandroviewer.so
cp $parts/libbox64.so $parts/libwineserver.so $lib/

version=()
if [ -n "$VERSION" ]; then
    IFS=. read -r major minor patch <<< "$VERSION"
    version=(--replace-version --version-name "$VERSION" --version-code $((major * 1000000 + minor * 10000 + patch)))
fi
"$tools/aapt2$exe" compile --dir app/res -o $out/res.zip
"$tools/aapt2$exe" link -o $out/base.apk -I "$platform" "${version[@]}" --manifest app/AndroidManifest.xml --java $out/gen $out/res.zip
"$jdk/bin/javac$exe" -encoding UTF-8 --release 8 -Xlint:-options -nowarn -classpath "$platform" -d $out/classes $(find app/src $out/gen -name '*.java')
jar cf $out/classes.jar -C $out/classes .
java -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$platform" --output $out $out/classes.jar
jar uf $out/base.apk -C $out classes.dex -C $out lib
mkdir -p $out/assets; cp $parts/runtime.tar.zst $out/assets/
sha256sum < $parts/runtime.tar.zst | cut -c1-16 > $out/assets/runtime.id
jar u0f $out/base.apk -C $out assets              # stored as it is: the app reads it in place
"$tools/zipalign$exe" -f 4 $out/base.apk $out/aligned.apk

# An update only installs over an app that was signed with the same key, so keep this one. Git ignores it.
if [ ! -f $keys/app.jks ]; then
    mkdir -p $keys; head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n' > $keys/password.txt
    "$jdk/bin/keytool$exe" -genkeypair -keystore $keys/app.jks -storepass "$(cat $keys/password.txt)" -alias app -keyalg RSA -keysize 3072 -validity 12000 -dname CN=AndroViewer -noprompt
fi
apk=.local/AndroViewer.apk
signer sign --ks $keys/app.jks --ks-pass file:$keys/password.txt --v4-signing-enabled false --out $apk $out/aligned.apk
signer verify $apk
ls -l $apk
