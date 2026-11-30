#!/bin/sh
set -eu

# Android SDK Command-line Tools 23.0 for Linux.
archive_url=${CMDLINE_TOOLS_URL:-https://dl.google.com/android/repository/commandlinetools-linux-16111833_latest.zip}
archive_sha256=${CMDLINE_TOOLS_SHA256:-0877a1d048fe4a24efe2eff536ca4223f7adeb58648bb81909d33c446918cfa8}
archive=$(mktemp)
trap 'rm -f "$archive"' EXIT

curl -fsSL "$archive_url" -o "$archive"
printf '%s  %s\n' "$archive_sha256" "$archive" | sha256sum --check
mkdir -p "$ANDROID_HOME/cmdline-tools"
unzip -q "$archive" -d "$ANDROID_HOME/cmdline-tools"
mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
