#!/bin/sh
# release-sign-apk.sh <in.apk> <out.apk>
#
# Re-signs a release APK with the project's fixed signing keystore, so that
# every release installs over the previous one (same signing certificate) and
# users keep the app's data and their root grant.
#
# Required environment:
#   ANDROID_KEYSTORE_BASE64    base64 of the keystore (PKCS12 or JKS)
#   ANDROID_KEYSTORE_PASSWORD  keystore password
#   ANDROID_KEY_ALIAS          key alias inside the keystore
#   ANDROID_KEY_PASSWORD       key password
# Optional environment:
#   ANDROID_HOME / ANDROID_SDK_ROOT  SDK root; apksigner is taken from the
#                                    newest build-tools/<version>/ there
#
# The keystore is decoded into a private temp directory (mode 600) and removed
# on every exit path. Passwords are handed to apksigner as env:NAME references,
# so they never appear on the command line or in the log.

set -eu

die() {
    printf 'release-sign-apk: error: %s\n' "$*" >&2
    exit 1
}

[ "$#" -eq 2 ] || die "usage: $0 <in.apk> <out.apk>"
in_apk=$1
out_apk=$2

[ -f "$in_apk" ] || die "input APK not found: $in_apk"

missing=''
[ -n "${ANDROID_KEYSTORE_BASE64:-}" ] || missing="$missing ANDROID_KEYSTORE_BASE64"
[ -n "${ANDROID_KEYSTORE_PASSWORD:-}" ] || missing="$missing ANDROID_KEYSTORE_PASSWORD"
[ -n "${ANDROID_KEY_ALIAS:-}" ] || missing="$missing ANDROID_KEY_ALIAS"
[ -n "${ANDROID_KEY_PASSWORD:-}" ] || missing="$missing ANDROID_KEY_PASSWORD"
[ -z "$missing" ] || die "missing environment variable(s):$missing"

find_apksigner() {
    for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
        [ -n "$sdk" ] || continue
        [ -d "$sdk/build-tools" ] || continue
        candidates=$(
            for dir in "$sdk"/build-tools/*/; do
                ver=${dir%/}
                ver=${ver##*/}
                if [ -x "$dir/apksigner" ] && printf '%s' "$ver" | grep -Eq '^[0-9]+(\.[0-9]+)*$'; then
                    printf '%s\n' "$ver"
                fi
            done
        )
        newest=$(printf '%s\n' "$candidates" | sort -V | tail -n 1)
        if [ -n "$newest" ] && [ -x "$sdk/build-tools/$newest/apksigner" ]; then
            printf '%s\n' "$sdk/build-tools/$newest/apksigner"
            return 0
        fi
    done
    command -v apksigner 2>/dev/null
}

apksigner=$(find_apksigner) || true
[ -n "$apksigner" ] || die "apksigner not found: set ANDROID_HOME/ANDROID_SDK_ROOT or put apksigner on PATH"
echo "using apksigner: $apksigner"

umask 077
tmpdir=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/release-sign.XXXXXX") || die "cannot create a temp directory"
keystore=$tmpdir/release.keystore

cleanup() {
    # tmpdir was created by mktemp just above; remove the keystore and any partial APK on every exit path
    rm -rf -- "$tmpdir"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 -d >"$keystore" 2>/dev/null ||
    printf '%s' "$ANDROID_KEYSTORE_BASE64" | base64 -D >"$keystore"
chmod 600 "$keystore"
[ -s "$keystore" ] || die "the decoded keystore is empty"

echo "signing $in_apk (key alias: $ANDROID_KEY_ALIAS)"
"$apksigner" sign \
    --ks "$keystore" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
    --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --key-pass env:ANDROID_KEY_PASSWORD \
    --v4-signing-enabled false \
    --out "$tmpdir/signed.apk" \
    "$in_apk" || die "apksigner sign failed"

certs=$("$apksigner" verify --print-certs "$tmpdir/signed.apk") || die "apksigner verify failed on the signed APK"
digest=$(printf '%s\n' "$certs" | sed -n 's/.*certificate SHA-256 digest: *//p' | head -n 1)
[ -n "$digest" ] || die "could not read the signer certificate SHA-256 digest from apksigner verify"
printf '%s\n' "$digest" | grep -Eq '^[0-9a-f]{64}$' || die "unexpected signer certificate digest: $digest"
printf 'signed: certificate SHA-256 %s\n' "$digest"

mv "$tmpdir/signed.apk" "$out_apk"
chmod 644 "$out_apk"
echo "wrote $out_apk"
