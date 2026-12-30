#!/bin/sh
# Compiles libtpd.so inside a build container.
#   compile.sh <source dir> <output dir> <libc: glibc|musl>
set -eu
src=$1
out=$2
libc=$3
java_home=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
mkdir -p "$out"
gcc -std=gnu11 -O2 -g0 -fPIC -shared -fvisibility=hidden -fno-strict-aliasing \
    -Wall -Wextra -Werror \
    -I"$java_home/include" -I"$java_home/include/linux" \
    -o "$out/libtpd.so" "$src/tpd.c" \
    -Wl,--no-undefined -Wl,-z,noexecstack -Wl,-z,relro -Wl,-z,now -static-libgcc
strip --strip-unneeded "$out/libtpd.so"

exported=$(nm -D --defined-only "$out/libtpd.so" | awk '{print $3}' | grep -v '^_' | tr '\n' ' ')
echo "exported: $exported"
[ "$exported" = "JNI_OnLoad " ] || { echo "unexpected exported symbols" >&2; exit 1; }

if [ "$libc" = glibc ]; then
  # Fail if any referenced glibc symbol version is newer than 2.17 (CentOS 7 / manylinux2014).
  newest=$(objdump -T "$out/libtpd.so" | grep -o 'GLIBC_[0-9.]*' | sed 's/GLIBC_//' | sort -t. -k1,1n -k2,2n | tail -1)
  echo "newest glibc symbol version: $newest"
  major=${newest%%.*}; minor=${newest#*.}; minor=${minor%%.*}
  if [ "$major" -gt 2 ] || { [ "$major" -eq 2 ] && [ "$minor" -gt 17 ]; }; then
    echo "libtpd.so requires glibc $newest (> 2.17)" >&2
    objdump -T "$out/libtpd.so" >&2
    exit 1
  fi
fi
