#!/usr/bin/env bash
# Creates Send's release key on this computer and gives it to GitHub Actions, once. Every release after that is
# signed with it, so Android and Obtainium can update one release to the next.
#
#   dev/release/setup-signing.sh [folder for the key, default ~/send-signing]
#
# Needs a JDK (keytool), openssl and the GitHub CLI signed in as someone who may set the repository's secrets.
set -euo pipefail
folder="${1:-$HOME/send-signing}"
repo="${SEND_REPO:-hanthor/send-android}"
key="$folder/send-release.jks"

for tool in keytool openssl gh; do
  command -v "$tool" > /dev/null || { echo "$tool is needed." >&2; exit 1; }
done
if [ -e "$key" ]; then
  echo "$key already exists. A new key could not update what the old one signed, so nothing was changed." >&2
  exit 1
fi
existing="$(gh secret list --repo "$repo")" || { echo "GitHub refused to list the secrets of $repo: run gh auth login first." >&2; exit 1; }
if grep -q '^SEND_KEYSTORE_BASE64' <<< "$existing"; then
  echo "$repo already has a release key. Replacing it would break updates, so nothing was changed." >&2
  exit 1
fi

umask 077
mkdir -p "$folder"
chmod 700 "$folder"
password="$(openssl rand -hex 24)"
export password
keytool -genkeypair -noprompt -keystore "$key" -storetype PKCS12 -alias send -keyalg RSA -keysize 4096 \
  -validity 10000 -storepass:env password -keypass:env password -dname "CN=Send" 2> /dev/null
printf '%s\n' "$password" > "$folder/password.txt"

openssl base64 -A -in "$key" | gh secret set SEND_KEYSTORE_BASE64 --repo "$repo"
printf '%s' "$password" | gh secret set SEND_KEYSTORE_PASSWORD --repo "$repo"
printf '%s' send | gh secret set SEND_KEY_ALIAS --repo "$repo"
printf '%s' "$password" | gh secret set SEND_KEY_PASSWORD --repo "$repo"

keytool -list -v -keystore "$key" -storepass:env password -alias send 2> /dev/null | grep 'SHA256:' || true
cat <<TEXT

The key and its password are in $folder.
Back that folder up now, somewhere safe and offline. If it is lost, nobody can update an installed Send again.
Never commit it or send it to anyone.

Every release from now on is signed with it.
TEXT
# The first of them, so that Obtainium has something to install.
if gh workflow run autorelease.yml --repo "$repo"; then
  echo "The first one is being made now and is out in about 20 minutes: https://github.com/$repo/releases"
else
  echo "Start the first one with: gh workflow run autorelease.yml --repo $repo"
fi
