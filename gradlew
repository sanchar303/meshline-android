#!/usr/bin/env bash
# Lightweight pinned Gradle launcher for this repository.
set -euo pipefail

GRADLE_VERSION="8.13"
GRADLE_BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/meshline-bootstrap"
GRADLE_HOME="$GRADLE_BASE/gradle-$GRADLE_VERSION"

if [[ ! -x "$GRADLE_HOME/bin/gradle" ]]; then
  mkdir -p "$GRADLE_BASE"
  ZIP_FILE="$GRADLE_BASE/gradle-$GRADLE_VERSION-bin.zip"
  if command -v curl >/dev/null 2>&1; then
    curl --fail --location --retry 3 "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" --output "$ZIP_FILE"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$ZIP_FILE" "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
  else
    echo "Gradle bootstrap needs curl or wget." >&2
    exit 1
  fi
  unzip -q -o "$ZIP_FILE" -d "$GRADLE_BASE"
fi

exec "$GRADLE_HOME/bin/gradle" "$@"
