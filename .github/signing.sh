#!/usr/bin/env bash
# Puts the signing key from the SIGNING_KEY secret where Gradle can find it.
if [ -z "${SIGNING_KEY:-}" ]; then
  echo "::warning::No SIGNING_KEY secret, so this APK gets a temporary key"
  echo "NOTES=Android APK with a temporary key. Uninstall the old app before installing." >> "$GITHUB_ENV"
  exit 0
fi
key="$RUNNER_TEMP/signing.p12"
if ! printf '%s' "$SIGNING_KEY" | tr -d '[:space:]' | base64 -d > "$key" 2>/dev/null ||
   ! keytool -list -keystore "$key" -storepass fileshare -alias fileshare >/dev/null 2>&1; then
  echo "::error::The SIGNING_KEY secret is not complete. Copy the whole line into it again."
  exit 1
fi
echo "SIGNING_KEYSTORE=$key" >> "$GITHUB_ENV"
echo "NOTES=Android APK signed with the permanent key." >> "$GITHUB_ENV"
