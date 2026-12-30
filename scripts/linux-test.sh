#!/bin/sh
# Runs the end-to-end smoke test with the agent inside Linux containers (the agent only starts with
# its native CPU clock, so a pass also proves the native library loaded).
#
#   scripts/linux-test.sh [-a "x86_64 aarch64"] [-l "glibc musl"] [-j "17 21 25"] [-c cpuset]
#
# -c pins the container to a cpuset (e.g. 0-1) so availableProcessors and real CPU contention agree.
# Needs build/libs/thread-pool-diagnostics-{agent,smoke}.jar (./gradlew shadowJar smokeJar).
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
arches="x86_64 aarch64"
libcs="glibc musl"
jdks="17 21 25"
cpuset=""
while getopts a:l:j:c: opt; do
  case $opt in
    a) arches=$OPTARG ;;
    l) libcs=$OPTARG ;;
    j) jdks=$OPTARG ;;
    c) cpuset=$OPTARG ;;
    *) exit 2 ;;
  esac
done
libs=$root/build/libs
for jar in thread-pool-diagnostics-agent.jar thread-pool-diagnostics-smoke.jar; do
  [ -f "$libs/$jar" ] || { echo "missing $libs/$jar: run ./gradlew shadowJar smokeJar" >&2; exit 1; }
done
logs=$root/build/linux-test
mkdir -p "$logs"
summary=""
failed=0
for arch in $arches; do
  case $arch in
    x86_64) platform=linux/amd64 ;;
    aarch64) platform=linux/arm64 ;;
    *) echo "unknown arch $arch" >&2; exit 2 ;;
  esac
  for libc in $libcs; do
    for jdk in $jdks; do
      name=$arch-$libc-jdk$jdk
      if [ "$libc" = glibc ]; then
        image=eclipse-temurin:$jdk-jdk
        docker pull -q --platform "$platform" "$image" >/dev/null
      else
        image=tpd-test:musl-jdk$jdk-$arch
        docker build -q --platform "$platform" --build-arg JDK="$jdk" -t "$image" \
          -f "$root/native/docker/Dockerfile.musl-jdk" "$root/native/docker" >/dev/null
      fi
      flags=""
      [ "$jdk" -ge 24 ] && flags="--enable-native-access=ALL-UNNAMED"
      echo "==> $name ($image)"
      # shellcheck disable=SC2086
      if docker run --rm --platform "$platform" ${cpuset:+--cpuset-cpus=$cpuset} -v "$libs:/w:ro" "$image" \
          java -javaagent:/w/thread-pool-diagnostics-agent.jar=minTasks=50 $flags \
          -jar /w/thread-pool-diagnostics-smoke.jar >"$logs/$name.log" 2>&1; then
        result=PASS
      else
        result=FAIL
        failed=1
        tail -60 "$logs/$name.log"
      fi
      grep -E '^(java|cpu clock)' "$logs/$name.log" | sed 's/^/    /' || true
      echo "    $result (log: build/linux-test/$name.log)"
      summary="$summary$result  $name\n"
    done
  done
done
printf "\n%b" "$summary"
exit $failed
