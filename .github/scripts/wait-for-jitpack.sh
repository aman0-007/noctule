#!/usr/bin/env bash
# Waits until JitPack has the SDK version that an app uses. Usage: wait-for-jitpack.sh <app folder>
# JitPack builds a commit the first time someone asks for it, which outlasts Gradle's timeout.
set -euo pipefail

# Either in the coordinates of the whole SDK, or as sdkVersion for an app that picks single modules.
version=$(grep -oPm1 '(noctule-android:|sdkVersion = ")\K[0-9a-zA-Z.-]+' "$1/build.gradle.kts")
sdk="https://jitpack.io/com/github/aman0-007/noctule"
for _ in $(seq 40); do
  if curl -sfL --max-time 60 -o /dev/null "$sdk/noctule-android/$version/noctule-android-$version.pom"; then exit 0; fi
  sleep 20
done
curl -sL "$sdk/$version/build.log" | tail -40
exit 1
