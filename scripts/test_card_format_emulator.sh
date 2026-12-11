#!/usr/bin/env bash
# Card formatted while LibraryActivity stays alive (Sony resumes it without
# onCreate): open the library, leave it with HOME, remove SONYLUT, bring the
# same task back with the LAUNCHER intent (onResume only), then press OK.
# Before v0.12.1-beta.2 the OK failed with CHOICE.TMP (No such file or directory).
set -euo pipefail
cd "$(dirname "$0")/.."
serial="${1:?Usage: test_card_format_emulator.sh API10_EMULATOR_SERIAL}"
sdk="${ANDROID_SDK:-/opt/homebrew/share/android-commandlinetools}"
adb="${ADB:-$sdk/platform-tools/adb}"
pkg=io.github.englandlobster.lutcamera
# The legacy adbd can stall a shell call; none may hang the run.
run(){ timeout 60 "$adb" -s "$serial" shell "$@" < /dev/null | tr -d '\r'; }
if [[ "$(run getprop ro.kernel.qemu)" != 1 || "$(run getprop ro.build.version.sdk)" != 10 ]]; then
    echo 'This runner requires a local API10 emulator.' >&2; exit 1
fi
run pm path "$pkg" | grep -q "^package:" || { echo 'Install the app first.' >&2; exit 1; }
out=out/card-format; mkdir -p "$out"; : > "$out/result.txt"
say(){ echo "$*" | tee -a "$out/result.txt"; }
fail(){ say "FAIL $*"; "$adb" -s "$serial" logcat -d -v time > "$out/logcat.txt" || true; exit 1; }
launch(){
    for _ in 1 2 3; do
        run am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pkg/.LibraryActivity" | grep -q 'Starting: Intent' && return 0
        sleep 2
    done
    return 1
}
pid(){ run ps | awk -v p="$pkg" '$NF==p{print $2}'; }
lib=/mnt/sdcard/SONYLUT/LIBRARY
builtins="$(python3 -c "import json;print(len(json.load(open('android-assets/CATALOG.JSN'))))")"
entries(){ run ls "$lib" 2>/dev/null | grep -c '^L[0-9A-F]\{7\}$' || true; }
# Wait until the library has its note and every built-in entry.
wait_library(){
    for _ in $(seq 1 120); do
        if run ls "$lib/FORMAT.INI" 2>/dev/null | grep -q FORMAT.INI && [[ "$(entries)" -ge "$builtins" ]]; then return 0; fi
        sleep 1
    done
    return 1
}
# The screen must already be unlocked (MENU here would open 应用设置), and the
# emulator must be landscape (-skin 640x480) so HOME does not rotate the activity.
launch || fail "am start"
wait_library || fail "library did not open"
sleep 3
before_pid="$(pid)"; [[ -n "$before_pid" ]] || fail "no app process"
builtins_before="$(entries)"
say "opened pid=$before_pid builtins=$builtins_before"
timeout 60 "$adb" -s "$serial" logcat -c
# Move HOME to the foreground and verify the activity actually left it.
# The API10 key injector can return before HOME is delivered.
run am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null
backgrounded=false
for _ in $(seq 1 15); do
    resumed="$(run dumpsys activity activities | awk '/mResumedActivity:/ {print}')"
    if [[ -n "$resumed" && "$resumed" != *"$pkg/.LibraryActivity"* ]]; then backgrounded=true; break; fi
    sleep 1
done
[[ "$backgrounded" == true ]] || fail "LibraryActivity did not leave the foreground before the format"
run rm -r /mnt/sdcard/SONYLUT
run ls /mnt/sdcard/SONYLUT 2>&1 | grep -q 'No such file' || fail "SONYLUT still present"
say "formatted: SONYLUT removed"
launch || fail "am start after the format" # same task to the front: onResume, no onCreate
wait_library || fail "library not rebuilt after resume"
sleep 3
after_pid="$(pid)"
[[ "$after_pid" == "$before_pid" ]] || fail "process changed ($before_pid -> $after_pid): not the resume path"
log="$(timeout 60 "$adb" -s "$serial" logcat -d -v brief)"
echo "$log" > "$out/logcat-resume.txt"
if ! grep -q 'library_reopen reason=card_changed origin=resume' <<<"$log"; then
    # A portrait launcher (no -skin 640x480) rotates the landscape activity:
    # it is recreated (onCreate), not resumed, and the path is not exercised.
    grep -q 'Config changed:.*orien=2' <<<"$log" && fail "activity recreated by a rotation: start the emulator with -skin 640x480 (landscape, as on the camera)"
    # A task first started without the LAUNCHER intent (am start -n) gets a
    # new LibraryActivity on top for every LAUNCHER start: onCreate again.
    instances="$(run dumpsys activity activities | grep -c 'Hist #.*lutcamera/.LibraryActivity' || true)"
    [[ "$instances" -le 1 ]] || fail "$instances LibraryActivity instances: the app was first opened without the LAUNCHER intent; start it with -a MAIN -c LAUNCHER or reboot the emulator"
    fail "no library_reopen on resume"
fi
builtins_after="$(entries)"
[[ "$builtins_after" -eq "$builtins" ]] || fail "built-in LUTs $builtins_after, expected $builtins"
run cat "$lib/FORMAT.INI" | grep -q '^id=[0-9a-f]\{32\}$' || fail "FORMAT.INI not rebuilt with an id"
run ls /mnt/sdcard/SONYLUT/PHOTOS/FORMAT.INI | grep -q FORMAT.INI || fail "photo receipts folder not rebuilt"
say "resumed pid=$after_pid library_reopen builtins=$builtins_after FORMAT.INI rebuilt"
run input keyevent 23 >/dev/null # OK: select the LUT and start capture
for _ in $(seq 1 20); do run ls "$lib/LASTA.CFG" 2>/dev/null | grep -q LASTA.CFG && break; sleep 1; done
run ls "$lib/LASTA.CFG" | grep -q LASTA.CFG || fail "LASTA.CFG not written"
sleep 2
log="$(timeout 60 "$adb" -s "$serial" logcat -d -v brief)"
echo "$log" > "$out/logcat.txt"
grep -q 'CHOICE.TMP' <<<"$log" && fail "CHOICE.TMP error in the log"
grep -Eq 'operation_failed|favorite_failed' <<<"$log" && fail "a library operation failed (操作未完成)"
run ls "$lib/CHOICE.TMP" 2>&1 | grep -q 'No such file' || fail "CHOICE.TMP left behind"
run cat /mnt/sdcard/SONYLUT/DIAG/LOGS/UI0.TXT | grep -q '"library_reopen"' || fail "SD journal did not come back (no library_reopen in SONYLUT/DIAG/LOGS)"
say "OK selected: LASTA.CFG written, no CHOICE.TMP / 操作未完成, SD journal restored"
run input keyevent 4 >/dev/null || true
# The rebuilt library is still in the page cache: an emulator killed right
# after this run would leave 0-byte TABLE.CUB files on the vfat image.
run sync >/dev/null || true
echo PASS_CARD_FORMAT_RESUME | tee -a "$out/result.txt"
