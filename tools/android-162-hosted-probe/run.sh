#!/usr/bin/env bash
set -euo pipefail
source_dir="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:?}"
work="$(mktemp -d "${RUNNER_TEMP:?}/android-162-clean.XXXXXX")"
export ANDROID_AVD_HOME="$work/avds"
export ANDROID_USER_HOME="$work/android-home"
export ADB_VENDOR_KEYS="$work/test-adb-key"
mkdir -p "$ANDROID_AVD_HOME" "$ANDROID_USER_HOME" "$work/classes" "$work/dex" "$work/outputs"
sdkmanager="$(find "$sdk/cmdline-tools" -type f -name sdkmanager | sort -Vr | head -n 1)"
avdmanager="$(dirname "$sdkmanager")/avdmanager"
packages=('emulator' 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0' 'system-images;android-35;google_apis;x86_64')
"$sdkmanager" --install "${packages[@]}"
adb="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
bt="$sdk/build-tools/35.0.0"
android="$sdk/platforms/android-35/android.jar"
"$emulator" -accel-check
test -c /dev/kvm && test -r /dev/kvm && test -w /dev/kvm
# New ADB identity managed only in scratch, not a borrowed user key.
"$adb" keygen "$ADB_VENDOR_KEYS"
printf 'no\n' | "$avdmanager" create avd --name Dot162Clean --package 'system-images;android-35;google_apis;x86_64' --device pixel_2
serial=emulator-5590
adb_port=5063
export ANDROID_ADB_SERVER_PORT="$adb_port"
"$adb" -P "$adb_port" start-server
"$emulator" -avd Dot162Clean -port 5590 -no-window -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect -accel on >"$work/emulator.log" 2>&1 &
emu_pid=$!
finish() {
  "$adb" -P "$adb_port" -s "$serial" emu kill >/dev/null 2>&1 || true
  kill "$emu_pid" >/dev/null 2>&1 || true
  "$adb" -P "$adb_port" kill-server >/dev/null 2>&1 || true
}
trap finish EXIT
# No release/production keys; unique disposable signing material only.
javac -source 17 -target 17 -classpath "$android" -d "$work/classes" "$source_dir"/ProbeActivity.java "$source_dir"/ProbeService.java
mapfile -d '' -t classes < <(find "$work/classes" -name '*.class' -print0)
"$bt/d8" --lib "$android" --min-api 35 --output "$work/dex" "${classes[@]}"
"$bt/aapt" package -f -M "$source_dir/AndroidManifest.xml" -I "$android" -F "$work/unsigned.apk"
(cd "$work/dex"; zip -q -j ../unsigned.apk classes.dex)
token="$(openssl rand -hex 18)"
keytool -genkeypair -keystore "$work/fixture.keystore" -storepass "$token" -keypass "$token" -alias synthetic   -dname CN=DisposableAndroidFixture -keyalg RSA -validity 1 >/dev/null
"$bt/apksigner" sign --ks "$work/fixture.keystore" --ks-pass "pass:$token" --key-pass "pass:$token"   --out "$work/fixture.apk" "$work/unsigned.apk"
unset token
"$bt/apksigner" verify "$work/fixture.apk"
guest() { "$adb" -P "$adb_port" -s "$serial" "$@"; }
for ((i=0;i<45;i++)); do
  boot="$(timeout 5 "$adb" -P "$adb_port" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [[ "$boot" == 1 ]]; then break; fi
  if ! kill -0 "$emu_pid" 2>/dev/null; then tail -25 "$work/emulator.log"; exit 1; fi
  sleep 4
done
test "$(guest shell getprop sys.boot_completed | tr -d '\r')" = 1
test "$(guest shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test "$(guest emu avd name | head -n1 | tr -d '\r')" = Dot162Clean
echo 'Disposable API35 emulator booted'
guest shell input keyevent KEYCODE_WAKEUP
guest shell wm dismiss-keyguard
guest shell wm size 360x800
guest shell wm density 160
guest install "$work/fixture.apk"
# No recording or screenshot ever leaves this runner. The fixture is self-generated.
python3 "$source_dir/run_probe.py" "$adb" "$adb_port" "$serial" "$(command -v ffmpeg)" "$work/outputs"
