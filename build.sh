#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to Android SDK directory}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
# The AAR contains only the Go bridge. Java/UI changes can reuse it.
aar=app/libs/agentbridge.aar
stamp=app/libs/agentbridge.sha256
mkdir -p app/libs
fingerprint() {
    go env GOVERSION GOHOSTOS GOHOSTARCH GOFLAGS
    sha256sum build.sh go.mod go.sum "$ANDROID_NDK_HOME/source.properties"
    find mobilebridge -type f ! -name '*_test.go' -print0 | LC_ALL=C sort -z | xargs -0 sha256sum
}
key="$(fingerprint | sha256sum | cut -d' ' -f1)"
if [[ -f "$aar" && -f "$stamp" && "$(cat "$stamp")" == "$key $(sha256sum "$aar")" ]]; then
    echo "Reusing verified agentbridge.aar"
else
    # Keep tools private to the project. gomobile init would install gobind@latest
    # and clear the shared GOPATH/pkg/gomobile workspace on every invocation.
    export GOBIN="$PWD/build/go-tools"
    export PATH="$GOBIN:$PATH"
    mkdir -p "$GOBIN" "$(go env GOPATH)/pkg/gomobile"
    go install -mod=readonly golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
    gomobile bind -target=android/arm64,android/amd64 -androidapi 30 -trimpath -o "$aar" ./mobilebridge
    printf '%s %s\n' "$key" "$(sha256sum "$aar")" > "$stamp"
fi
gradle --no-daemon :app:assembleRelease
printf '\nAPK: %s\n' "$PWD/app/build/outputs/apk/release/app-release-unsigned.apk"
