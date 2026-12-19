#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
node frontend-test.cjs
mvn "$@" package
cp target/WattLog.jar WattLog.jar
files=(Dockerfile .dockerignore compose.yaml WattLog.jar install.sh)
if command -v sha256sum >/dev/null; then
    sha256sum "${files[@]}" > SHA256SUMS
    sha256sum -c SHA256SUMS
else
    shasum -a 256 "${files[@]}" > SHA256SUMS
    shasum -a 256 -c SHA256SUMS
fi
