#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
unset MMTV_KEYSTORE_PATH MMTV_KEYSTORE_PASSWORD MMTV_KEY_ALIAS MMTV_KEY_PASSWORD
umask 077
device=${MMTV_DEVICE:-192.168.68.58:5555}
package=com.example.mmtv.dev
keys="$HOME/.local/share/mmtv-dev"
target=(adb -s "$device")

connect_tv() {
    if ! "${target[@]}" get-state >/dev/null 2>&1; then
        "${target[@]}" connect "$device"
    fi
    "${target[@]}" get-state | grep -qx device
}

case "${1:-install}" in
    logs)
        connect_tv
        uid=$("${target[@]}" shell pm list packages -U "$package" | tr -d '\r' |
            awk -v pkg="package:$package" '$1 == pkg {sub("uid:", "", $2); print $2}')
        [[ $uid =~ ^[0-9]+$ ]] || { echo "MMTV Dev saknas" >&2; exit 1; }
        exec "${target[@]}" logcat --uid="$uid" -v threadtime
        ;;
    build|install) ;;
    *) echo "Använd ./dev.sh [install|build|logs]" >&2; exit 2 ;;
esac

if [[ ! -e $keys ]]; then
    mkdir -p "$(dirname "$keys")"
    temp=$(mktemp -d "$keys.XXXXXXXX")
    trap 'rm -f "$temp/password" "$temp/dev.p12"; rmdir "$temp"' EXIT
    openssl rand -hex 32 > "$temp/password"
    keytool -genkeypair -alias mmtv-dev -keyalg RSA -keysize 3072 -validity 10000 \
        -dname "CN=MMTV Dev" -storetype PKCS12 -keystore "$temp/dev.p12" \
        -storepass:file "$temp/password" -noprompt
    mv -T "$temp" "$keys"
    trap - EXIT
fi
[[ -s $keys/password && -s $keys/dev.p12 ]] || {
    echo "Ofullständig Dev-nyckel i $keys. Återställ den före uppdatering." >&2
    exit 1
}
bash gradlew --offline :app:assembleDev
output=app/build/outputs/apk/dev
apk="$output/$(python3 - "$output/output-metadata.json" <<'PYTHON'
import json, sys
with open(sys.argv[1]) as metadata:
    variant = json.load(metadata)
if variant["applicationId"] != "com.example.mmtv.dev":
    sys.exit("Fel paket i Dev-metadata")
artifact, = variant["elements"]
print(artifact["outputFile"])
PYTHON
)"
tools="${ANDROID_HOME:?}/build-tools/36.0.0"
"$tools/apksigner" verify "$apk"
metadata=$("$tools/aapt" dump badging "$apk")
[[ $metadata == "package: name='$package' "* ]] || { echo "Fel paket" >&2; exit 1; }
sha256sum "$apk"
if [[ ${1:-install} == install ]]; then
    connect_tv
    "${target[@]}" install --no-incremental -r "$apk"
fi
