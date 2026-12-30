#!/bin/sh
# Builds libtpd.so for Linux x {x86_64, aarch64} x {glibc, musl} using Docker.
#   native/build.sh [output dir] [target ...]
# Targets look like linux-x86_64-glibc; the default is all four.
# Output: <output dir>/<target>/libtpd.so (default output dir: build/native).
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
out=${1:-$root/build/native}
[ $# -gt 0 ] && shift
targets=${*:-linux-x86_64-glibc linux-aarch64-glibc linux-x86_64-musl linux-aarch64-musl}
mkdir -p "$out"
out=$(cd "$out" && pwd)

for target in $targets; do
  arch=$(echo "$target" | cut -d- -f2)
  libc=$(echo "$target" | cut -d- -f3)
  case $arch in
    x86_64) platform=linux/amd64 ;;
    aarch64) platform=linux/arm64 ;;
    *) echo "unknown arch in $target" >&2; exit 1 ;;
  esac
  image=tpd-native-build:$libc-$arch
  echo "==> $target ($platform, $image)"
  docker build --quiet --platform "$platform" -t "$image" -f "$here/docker/Dockerfile.$libc" "$here/docker" >/dev/null
  docker run --rm --platform "$platform" \
    -v "$here:/src:ro" -v "$out:/out" \
    --user "$(id -u):$(id -g)" \
    "$image" /bin/sh /src/compile.sh /src "/out/$target" "$libc"
done
ls -l "$out"/*/libtpd.so
