#!/usr/bin/env bash
# Dual-flavor plain-JVM unit test runner (cloud + offline with LlamaJNI stub).
# Usage: tests/run_tests.sh [/path/to/android.jar]
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WABOT_ROOT="$(cd "$HERE/.." && pwd)"

resolve_android_jar() {
  if [ "${1:-}" != "" ] && [ -f "$1" ]; then
    echo "$1"
    return 0
  fi

  local candidates=()
  [ "${ANDROID_HOME:-}" != "" ] && candidates+=("$ANDROID_HOME")
  [ "${ANDROID_SDK_ROOT:-}" != "" ] && candidates+=("$ANDROID_SDK_ROOT")
  if [ -f "$WABOT_ROOT/local.properties" ]; then
    local sdk_dir
    sdk_dir="$(grep -E '^[[:space:]]*sdk\.dir=' "$WABOT_ROOT/local.properties" | head -n1 | cut -d= -f2- | tr -d '\r' | sed 's/\\\\/\//g; s/\\:/:/g')"
    [ "$sdk_dir" != "" ] && candidates+=("$sdk_dir")
  fi
  [ "${HOME:-}" != "" ] && candidates+=("$HOME/Android/Sdk" "$HOME/Library/Android/sdk")

  for sdk in "${candidates[@]}"; do
    if [ -f "$sdk/platforms/android-34/android.jar" ]; then
      echo "$sdk/platforms/android-34/android.jar"
      return 0
    fi
    if [ -d "$sdk/platforms" ]; then
      local found
      found="$(find "$sdk/platforms" -maxdepth 2 -name android.jar | sort -r | head -n1 || true)"
      if [ -n "$found" ] && [ -f "$found" ]; then
        echo "$found"
        return 0
      fi
    fi
  done
  return 1
}

ANDROID_JAR="$(resolve_android_jar "${1:-}" || true)"
if [ -z "$ANDROID_JAR" ] || [ ! -f "$ANDROID_JAR" ]; then
  echo "WABOT_TEST_NO_ANDROID_JAR: Could not find android.jar. Pass path as arg or set ANDROID_HOME." >&2
  exit 2
fi

TEMP_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEMP_ROOT"' EXIT
OUT_CLOUD="$TEMP_ROOT/cloud"
OUT_OFFLINE="$TEMP_ROOT/offline"
mkdir -p "$OUT_CLOUD" "$OUT_OFFLINE"

SRC="$WABOT_ROOT/app/src/main/java/com/sobhit/wabot"
CLOUD="$WABOT_ROOT/app/src/cloud/java/com/sobhit/wabot"
OFFLINE="$WABOT_ROOT/app/src/offline/java/com/sobhit/wabot"
STUB="$HERE/stubs/dev/ffmpegkit/llama/LlamaJNI.java"

echo "Using android.jar: $ANDROID_JAR"
echo ""
echo "=== [1/2] Compiling & testing CLOUD flavor ==="
javac -encoding UTF-8 -cp "$ANDROID_JAR" -d "$OUT_CLOUD" "$SRC"/*.java "$CLOUD"/*.java "$HERE/LogicTest.java"
java -cp "$OUT_CLOUD:$ANDROID_JAR" com.sobhit.wabot.LogicTest

echo ""
echo "=== [2/2] Compiling & testing OFFLINE flavor (with LlamaJNI stub) ==="
javac -encoding UTF-8 -cp "$ANDROID_JAR" -d "$OUT_OFFLINE" "$SRC"/*.java "$OFFLINE"/*.java "$STUB" "$HERE/LogicTest.java"
java -cp "$OUT_OFFLINE:$ANDROID_JAR" com.sobhit.wabot.LogicTest

echo ""
echo "ALL CLOUD + OFFLINE UNIT TESTS PASSED"
