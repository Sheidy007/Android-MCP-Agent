#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to Android SDK directory}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export PATH="$(go env GOPATH)/bin:$PATH"
mkdir -p app/libs
go get -tool golang.org/x/mobile/cmd/gobind@latest
go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
go mod tidy
gomobile init
gomobile bind -target=android/arm64,android/amd64 -androidapi 30 -trimpath -o app/libs/agentbridge.aar ./mobilebridge
gradle --no-daemon :app:assembleRelease
printf '\nAPK: %s\n' "$PWD/app/build/outputs/apk/release/app-release-unsigned.apk"
