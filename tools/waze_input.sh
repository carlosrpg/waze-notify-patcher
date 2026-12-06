#!/usr/bin/env bash
# Keep the latest stable Waze in this repository's "waze-input" release, the copy CI builds from when APKMirror
# refuses its runners. Run from a developer's machine (the pre-push hook in .githooks/ does it before every push):
# asks APKMirror for the latest version and, when the release holds another one, downloads it, merges its splits
# and replaces the release's file. APKMirror also refuses scripts at times (HTTP 403): the hook then only warns,
# and the file downloaded in a browser (the arm64-v8a bundle or APK) can be given instead.
#
# Usage: bash tools/waze_input.sh [downloaded.apkm|.apk]   (needs python and a gh login that can write to the repository)
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
REPO=carlosrpg/waze-notify-patcher
TAG=waze-input
PY="${PYTHON:-python}"
# this project is pushed as carlosrpg; use that login when gh has it
export GH_TOKEN="${GH_TOKEN:-$(gh auth token --user carlosrpg 2>/dev/null || gh auth token)}"

FILE="${1:-}"
OUT="$HERE/work/waze-input"
HAVE=$(gh release view "$TAG" --repo "$REPO" --json assets --jq '.assets[].name' 2>/dev/null || true)
if [ -n "$FILE" ]; then
  rm -rf "$OUT"
  VERSION=$("$PY" -I "$HERE/tools/apkmirror.py" "$OUT" "$FILE" | tail -1)
else
  VERSION=$("$PY" -I "$HERE/tools/apkmirror.py" --version 2>/dev/null | tail -1) || true
  if ! [[ "$VERSION" =~ ^[0-9]+(\.[0-9]+)+$ ]]; then
    echo "waze-input: WARNING: APKMirror refused the version check; CI's copy (${HAVE:-none}) was not verified."
    echo "            If a newer stable Waze is out, download its arm64-v8a bundle in a browser and run:"
    echo "            bash tools/waze_input.sh <downloaded file>"
    exit 0
  fi
  if [ "$HAVE" = "waze-$VERSION.apk" ]; then echo "waze-input: Waze $VERSION is already there"; exit 0; fi
  echo "waze-input: Waze $VERSION is new (the release has: ${HAVE:-nothing}); downloading"
  rm -rf "$OUT"
  "$PY" -I "$HERE/tools/apkmirror.py" "$OUT" >/dev/null
fi
test -f "$OUT/waze-$VERSION.apk"
# a prerelease: the app's update check reads the repository's latest release, which this must never be
gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1 || gh release create "$TAG" --repo "$REPO" --prerelease --latest=false   --title "Waze input for CI" --notes "The unmodified Waze APK (latest stable on APKMirror, splits merged) that CI patches when APKMirror refuses its runners. Kept current by tools/waze_input.sh. Not an installable release of this project."
gh release upload "$TAG" "$OUT/waze-$VERSION.apk" --repo "$REPO" --clobber
for old in $HAVE; do [ "$old" = "waze-$VERSION.apk" ] || gh release delete-asset "$TAG" "$old" --repo "$REPO" --yes; done
rm -rf "$OUT"
echo "waze-input: now Waze $VERSION"
