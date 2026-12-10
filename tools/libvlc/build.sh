#!/usr/bin/env bash
# Builds libVLC for Android from VideoLAN's sources plus the patches in tools/libvlc/patches, inside
# VideoLAN's own build images, and packs the result into app/libs for the Gradle build to pick up.
# docs/PLAYER.md explains why the app carries a patched libVLC.
#
#   tools/libvlc/build.sh                   build the default ABIs, then package
#   tools/libvlc/build.sh build <abi>       build one ABI (armeabi-v7a, arm64-v8a, x86, x86_64)
#   tools/libvlc/build.sh package [abi...]  pack every ABI built so far into the AAR; fails when a
#                                           named ABI is not among them
#
# Needs docker, git, curl, zip and unzip, and about 20 GB of disk: the two build images are 8 GB each
# and a build tree is 2 to 3 GB per ABI. Once its image is there, an ABI builds in three to four
# minutes on a 24-core desktop.
# LIBVLC_WORK moves the build trees; DOCKER replaces the docker command.
set -euo pipefail

# Keep these three in step with libvlc in gradle/libs.versions.toml: the libvlcjni commit that
# published that version, and the build images its buildsystem/gitlab/.gitlab-ci.yml names.
LIBVLC_VERSION=3.7.8
LIBVLCJNI_COMMIT=0c32e70aff29b01a67f5c734f9f7fd72070bbe7b
IMAGE_32=registry.videolan.org/vlc-debian-android-3.0:20260701183656
IMAGE_64=registry.videolan.org/vlc-debian-android:20260611225331
# The published AAR supplies the Java classes, resources and the ABIs that are not rebuilt.
STOCK_AAR_URL="https://repo1.maven.org/maven2/org/videolan/android/libvlc-all/${LIBVLC_VERSION}/libvlc-all-${LIBVLC_VERSION}.aar"
STOCK_AAR_SHA256=ee3392ee90b8dc36bee683191aed1c77a250e8329b8688630d05f8f9486ed726
DEFAULT_ABIS=(armeabi-v7a arm64-v8a)

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
WORK="${LIBVLC_WORK:-${XDG_CACHE_HOME:-$HOME/.cache}/constellarr-libvlc}"
DOCKER="${DOCKER:-docker}"
OUT_AAR="$REPO/app/libs/libvlc-all-${LIBVLC_VERSION}-constellarr.aar"

# Where a build leaves an ABI's libraries. The release workflow carries them between jobs from here.
libs_dir() { echo "$WORK/$1/libvlcjni/libvlc/jni/libs/$1"; }

build_abi() {
    local abi="$1" arch triplet image
    case "$abi" in
        armeabi-v7a) arch=arm; triplet=arm-linux-androideabi; image=$IMAGE_32 ;;
        arm64-v8a) arch=arm64; triplet=aarch64-linux-android; image=$IMAGE_64 ;;
        x86) arch=x86; triplet=i686-linux-android; image=$IMAGE_32 ;;
        x86_64) arch=x86_64; triplet=x86_64-linux-android; image=$IMAGE_64 ;;
        *) echo "Unknown ABI '$abi'." >&2; exit 1 ;;
    esac

    local tree="$WORK/$abi"
    mkdir -p "$tree"
    if [ ! -d "$tree/libvlcjni/.git" ]; then
        git clone --quiet https://code.videolan.org/videolan/libvlcjni.git "$tree/libvlcjni"
    fi
    git -C "$tree/libvlcjni" fetch --quiet origin "$LIBVLCJNI_COMMIT" 2>/dev/null || true
    git -C "$tree/libvlcjni" checkout --quiet "$LIBVLCJNI_COMMIT"
    rm -rf "$tree/patches"
    cp -r "$HERE/patches" "$tree/patches"

    cat > "$tree/build-in-container.sh" <<'INNER'
#!/bin/bash
set -euo pipefail
arch="$1"; triplet="$2"
export HOME=/work/home
mkdir -p "$HOME"
git config --global user.name "libvlc build"
git config --global user.email "build@localhost"
git config --global --add safe.directory '*'
cd /work/libvlcjni

# Clones VLC at the commit libvlcjni pins and applies libvlcjni's own patch set.
[ -d vlc ] || ./buildsystem/get-vlc.sh
for patch in /work/patches/*.patch; do
    if git -C vlc apply --reverse --check "$patch" 2>/dev/null; then
        echo "Already applied: $(basename "$patch")"
    else
        git -C vlc apply "$patch"
        echo "Applied: $(basename "$patch")"
    fi
done

# VideoLAN publishes the third-party libraries prebuilt for each commit that changed them.
contrib_flags=""
contrib_sha="$(cd vlc && extras/ci/get-contrib-sha.sh "android-$arch")"
for ext in tar.zst tar.bz2; do
    url="https://artifacts.videolan.org/vlc-3.0/android-$arch/vlc-contrib-$triplet-$contrib_sha.$ext"
    if vlc/extras/ci/check-url.sh "$url"; then
        export VLC_PREBUILT_CONTRIBS_URL="$url"
        contrib_flags="--with-prebuilt-contribs"
        break
    fi
done
[ -n "$contrib_flags" ] || echo "No prebuilt third-party libraries for $contrib_sha; building them from source."

./buildsystem/compile-libvlc.sh -a "$arch" $contrib_flags --release
INNER
    chmod +x "$tree/build-in-container.sh"

    echo "Building libVLC $LIBVLC_VERSION for $abi in $tree (log: $tree/build.log)"
    if ! $DOCKER run --rm --user "$(id -u):$(id -g)" -v "$tree:/work" -w /work "$image" \
        /work/build-in-container.sh "$arch" "$triplet" > "$tree/build.log" 2>&1; then
        tail -n 40 "$tree/build.log" >&2
        echo "libVLC build for $abi failed; full log in $tree/build.log" >&2
        exit 1
    fi
    for lib in libvlc.so libvlcjni.so libc++_shared.so; do
        [ -s "$(libs_dir "$abi")/$lib" ] || { echo "$abi build produced no $lib." >&2; exit 1; }
    done
    echo "Built $abi."
}

package_aar() {
    local stock="$WORK/libvlc-all-${LIBVLC_VERSION}.aar" stage="$WORK/stage" abis=""
    mkdir -p "$WORK"
    if [ ! -f "$stock" ] || ! echo "$STOCK_AAR_SHA256  $stock" | sha256sum --check --status; then
        curl --fail --location --silent --show-error --output "$stock" "$STOCK_AAR_URL"
        echo "$STOCK_AAR_SHA256  $stock" | sha256sum --check --status ||
            { echo "The downloaded libvlc-all AAR does not match its pinned checksum." >&2; exit 1; }
    fi

    rm -rf "$stage"
    mkdir -p "$stage" "$(dirname "$OUT_AAR")"
    for tree in "$WORK"/*/; do
        local abi libs
        abi="$(basename "$tree")"
        libs="$(libs_dir "$abi")"
        [ -s "$libs/libvlc.so" ] || continue
        mkdir -p "$stage/jni/$abi"
        cp "$libs/libvlc.so" "$libs/libvlcjni.so" "$libs/libc++_shared.so" "$stage/jni/$abi/"
        abis="$abis $abi"
    done
    [ -n "$abis" ] || { echo "Nothing built yet; run '$0 build <abi>' first." >&2; exit 1; }
    # An ABI that was not built would keep the published library in the AAR without anyone noticing.
    local required
    for required in "$@"; do
        case "$abis " in
            *" $required "*) ;;
            *) echo "No $required build in $WORK; run '$0 build $required' first." >&2; exit 1 ;;
        esac
    done

    cp "$stock" "$OUT_AAR.tmp"
    (cd "$stage" && zip --quiet -9 -r "$OUT_AAR.tmp" jni)
    mv "$OUT_AAR.tmp" "$OUT_AAR"
    echo "Packed patched libraries for:$abis"
    echo "Wrote $OUT_AAR"
}

case "${1:-all}" in
    all)
        for abi in "${DEFAULT_ABIS[@]}"; do build_abi "$abi"; done
        package_aar "${DEFAULT_ABIS[@]}"
        ;;
    build)
        [ $# -ge 2 ] || { echo "Usage: $0 build <abi>" >&2; exit 1; }
        build_abi "$2"
        ;;
    package)
        shift
        package_aar "$@"
        ;;
    *)
        echo "Usage: $0 [all | build <abi> | package [abi...]]" >&2
        exit 1
        ;;
esac
