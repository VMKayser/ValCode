#!/usr/bin/env bash
# Firma en este equipo el borrador que dejó la CI para una etiqueta y lo publica.
#
#   scripts/sign-release.sh v0.4.0
#
# La clave no sale de aquí. VALCODE_KEYSTORE y VALCODE_KEYSTORE_PASS_FILE dicen dónde está.
# Con --solo-firmar deja los archivos listos y no publica.
set -euo pipefail

TAG=${1:?"uso: $0 <etiqueta> [--solo-firmar]"}
KEYSTORE=${VALCODE_KEYSTORE:-$HOME/.local/share/valcode-firma/valcode-release.jks}
PASS_FILE=${VALCODE_KEYSTORE_PASS_FILE:-$HOME/.local/share/valcode-firma/clave.txt}
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
APKSIGNER=$(find "$SDK/build-tools" -name apksigner | sort -V | tail -n 1)

# Al salir de esta carpeta, `gh` ya no sabría de qué repositorio se habla.
GH_REPO=$(gh repo view --json nameWithOwner --jq .nameWithOwner)
export GH_REPO

DIST=$(mktemp -d)
trap 'rm -rf "$DIST"' EXIT
gh release download "$TAG" --dir "$DIST"
cd "$DIST"
sha256sum --quiet --check SHA256SUMS.txt

for APK in *-unsigned.apk; do
    OUT=${APK%-unsigned.apk}.apk
    "$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "file:$PASS_FILE" --v4-signing-enabled false --out "$OUT" "$APK"
    "$APKSIGNER" verify --min-sdk-version 28 "$OUT"
    rm "$APK"
done
rm SHA256SUMS.txt
sha256sum * > SHA256SUMS.txt
cat SHA256SUMS.txt

if [ "${2:-}" = "--solo-firmar" ]; then
    trap - EXIT
    echo "Firmados en $DIST"
    exit
fi
gh release upload "$TAG" --clobber ./*
gh release view "$TAG" --json assets --jq '.assets[].name | select(endswith("-unsigned.apk"))' |
    while read -r NAME; do gh release delete-asset "$TAG" "$NAME" --yes; done
gh release edit "$TAG" --draft=false --latest
