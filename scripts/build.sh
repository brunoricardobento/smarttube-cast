#!/usr/bin/env bash
# Builds SmartTube + casting from the original SmartTube sources.
#
#   scripts/build.sh [ref]
#
#   ref     a SmartTube tag or branch; "latest" (default) = newest numbered release tag, "master" = newest code
#
# Environment (all optional):
#   FLAVOR=ststable|stbeta      (default ststable)
#   BUILD_TYPE=release|debug    (default release)
#   KEYSTORE_FILE, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD   sign with your own key (same key = updates install over)
#   WORK=dir                    where to clone and build (default ./build)
#   SKIP_GRADLE=1               stop after preparing the sources (to check or fix the patch)
#
# Exit codes: 0 ok, 2 the patch no longer fits (SmartTube changed those lines), 3 an overlay file now exists upstream.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
UPSTREAM="${UPSTREAM:-https://github.com/yuliskov/SmartTube.git}"
REF="${1:-latest}"
FLAVOR="${FLAVOR:-ststable}"
BUILD_TYPE="${BUILD_TYPE:-release}"
WORK="${WORK:-$HERE/build}"
SRC="$WORK/SmartTube"
OUT="$WORK/out"

log() { printf '\n==> %s\n' "$*"; }

if [ "$REF" = "latest" ]; then
    REF="$(git ls-remote --tags --refs "$UPSTREAM" | awk -F/ '{print $3}' | grep -E '^[0-9]+(\.[0-9]+)+$' | sort -V | tail -n 1)"
    [ -n "$REF" ] || { echo "No release tag found upstream" >&2; exit 1; }
fi
log "SmartTube $REF ($FLAVOR $BUILD_TYPE)"

# 1. Fresh clone, no line-ending conversion (the patch matches the files as stored)
rm -rf "$SRC"
mkdir -p "$WORK"
git -c core.autocrlf=false -c core.longpaths=true clone --depth 1 --branch "$REF" \
    --recurse-submodules -j 4 "$UPSTREAM" "$SRC"
UPSTREAM_COMMIT="$(git -C "$SRC" rev-parse --short HEAD)"

# 2. New files: the castbridge module and the overlay (never overwrite an upstream file)
log "Adding castbridge and overlay files"
cp -R "$HERE/castbridge" "$SRC/castbridge"
rm -rf "$SRC/castbridge/build"
conflicts=0
while IFS= read -r -d '' f; do
    rel="${f#"$HERE/overlay/"}"
    if [ -e "$SRC/$rel" ]; then
        echo "CONFLICT: SmartTube now has its own $rel" >&2
        conflicts=1
        continue
    fi
    mkdir -p "$(dirname "$SRC/$rel")"
    cp "$f" "$SRC/$rel"
done < <(find "$HERE/overlay" -type f -print0)
[ "$conflicts" = 0 ] || exit 3

# 3. The patch: a handful of lines that plug the button and the controller in
log "Applying patch"
if ! git -C "$SRC" apply --whitespace=nowarn "$HERE/patches/smarttube-cast.patch"; then
    if ! git -C "$SRC" apply --3way --whitespace=nowarn "$HERE/patches/smarttube-cast.patch"; then
        echo "PATCH FAILED: SmartTube $REF changed the lines the patch hooks into. Adjust patches/smarttube-cast.patch." >&2
        exit 2
    fi
fi

# 4. Own app id and name, so it installs next to the official SmartTube (appended, nothing to conflict with)
cat >> "$SRC/smarttubetv/build.gradle" <<'EOF'

// smarttube-cast: own app id, installs next to the official SmartTube
android.productFlavors.ststable.applicationIdSuffix = '.cast'
android.productFlavors.stbeta.applicationIdSuffix = '.cast'
EOF
# Version name (and APK file name) carry the build number when there is one: 32.93-cast.8
echo "android.defaultConfig.versionNameSuffix = '-cast${BUILD_NUMBER:+.$BUILD_NUMBER}'" >> "$SRC/smarttubetv/build.gradle"
for strings in "$SRC/smarttubetv/src/ststable/res/values/strings.xml" "$SRC/smarttubetv/src/stbeta/res/values/strings.xml"; do
    [ -f "$strings" ] && sed -i.bak -E 's#(name="app_name"><!\[CDATA\[)([^]]*)(\]\]>)#\1\2 Cast\3#' "$strings" && rm -f "$strings.bak" || true
done
# Firebase (google-services.json) only knows the official app ids: add ours as copies of theirs
GSJ="$SRC/smarttubetv/google-services.json"
if [ -f "$GSJ" ]; then
    PY="$(command -v python3 || command -v python)"
    "$PY" - "$GSJ" <<'EOF'
import copy, json, sys
path = sys.argv[1]
with open(path, encoding="utf-8") as f:
    data = json.load(f)
known = {c["client_info"]["android_client_info"]["package_name"] for c in data["client"]}
for c in list(data["client"]):
    pkg = c["client_info"]["android_client_info"]["package_name"]
    if pkg.startswith("org.smarttube.") and pkg + ".cast" not in known:
        extra = copy.deepcopy(c)
        extra["client_info"]["android_client_info"]["package_name"] = pkg + ".cast"
        data["client"].append(extra)
with open(path, "w", encoding="utf-8") as f:
    json.dump(data, f, indent=2)
EOF
fi

# 5. Signing
if [ -n "${KEYSTORE_FILE:-}" ]; then
    log "Signing with $KEYSTORE_FILE"
    {
        echo "storeFile=$KEYSTORE_FILE"
        echo "storePassword=${KEYSTORE_PASSWORD:?KEYSTORE_PASSWORD missing}"
        echo "keyAlias=${KEY_ALIAS:?KEY_ALIAS missing}"
        echo "keyPassword=${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"
    } > "$SRC/keystore.properties"
elif [ "$BUILD_TYPE" = "release" ]; then
    echo "WARNING: no KEYSTORE_FILE: the release APK will be unsigned and cannot be installed." >&2
fi

if [ -n "${SKIP_GRADLE:-}" ]; then
    log "Sources ready in $SRC (SKIP_GRADLE set, not building)"
    exit 0
fi

# 6. Build
TASK="assemble${FLAVOR^}${BUILD_TYPE^}"
log "gradlew :castbridge:testDebugUnitTest :smarttubetv:$TASK"
SIGN_ARGS=()
if [ -z "${KEYSTORE_FILE:-}" ] && [ "$BUILD_TYPE" = "debug" ]; then
    # Test builds: always the same (public, debug-only) key, so each new APK installs over the previous one
    SIGN_ARGS=(-Pandroid.injected.signing.store.file="$HERE/scripts/debug.keystore"
               -Pandroid.injected.signing.store.password=android
               -Pandroid.injected.signing.key.alias=androiddebugkey
               -Pandroid.injected.signing.key.password=android)
fi
(cd "$SRC" && chmod +x gradlew && ./gradlew --no-daemon --stacktrace "${SIGN_ARGS[@]}" :castbridge:testDebugUnitTest ":smarttubetv:$TASK")

# 7. Collect the APKs
rm -rf "$OUT"
mkdir -p "$OUT"
find "$SRC/smarttubetv/build/outputs/apk/$FLAVOR/$BUILD_TYPE" -name '*.apk' -exec cp {} "$OUT/" \;
echo "$REF" > "$OUT/UPSTREAM_REF"
echo "$UPSTREAM_COMMIT" > "$OUT/UPSTREAM_COMMIT"
log "Done: $OUT"
ls -l "$OUT"
