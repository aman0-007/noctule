#!/usr/bin/env bash
# Uploads the folder that Gradle filled, and waits until Maven Central has accepted and published it.
# Usage: publish-to-maven-central.sh <folder> <name>. Needs MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD.
set -euo pipefail

api=${MAVEN_CENTRAL_API:-https://central.sonatype.com/api/v1/publisher}
token=$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_PASSWORD" | base64 -w0)
bundle=$(mktemp -d)/bundle.zip
(cd "$1" && zip -qr "$bundle" . -x '*/maven-metadata.xml*')

call() { curl -sS --fail-with-body -X POST -H "Authorization: Bearer $token" "$@"; }

id=$(call --form "bundle=@$bundle" "$api/upload?name=$2&publishingType=AUTOMATIC")
echo "Uploaded as $id"
for _ in $(seq 120); do
  answer=$(call --retry 5 "$api/status?id=$id")
  state=$(jq -r .deploymentState <<< "$answer")
  echo "$state"
  case $state in
    PUBLISHED) exit 0 ;;
    FAILED) jq .errors <<< "$answer"; exit 1 ;;
  esac
  sleep 15
done
echo "Still not published. See https://central.sonatype.com/publishing/deployments"
exit 1
