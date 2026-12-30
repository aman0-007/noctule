#!/usr/bin/env bash
# Waits until a version of the SDK is on Maven Central. Usage: wait-for-sdk.sh <version, or folder of an app>
# A release reaches the servers some minutes after it is published.
set -euo pipefail

version=$1
if [ -d "$1" ]; then
  version=$(grep -oPm1 '(noctule-android:|sdkVersion = ")\K[0-9a-zA-Z.-]+' "$1/build.gradle.kts")
fi
pom="https://repo1.maven.org/maven2/io/github/aman0-007/noctule-android/$version/noctule-android-$version.pom"
for _ in $(seq 90); do
  if curl -sfL --max-time 60 -o /dev/null "$pom"; then exit 0; fi
  sleep 20
done
echo "Version $version is not on Maven Central: $pom"
exit 1
