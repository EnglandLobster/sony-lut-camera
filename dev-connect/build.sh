#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk="${ANDROID_SDK:-/opt/homebrew/share/android-commandlinetools}"
bt="$sdk/build-tools/36.0.0"
jar="$sdk/platforms/android-36/android.jar"
java_home="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
export JAVA_HOME="$java_home" PATH="$java_home/bin:$PATH"
mkdir -p out/dev-connect/tests out/dev-connect/res/drawable dist
# Each APK must contain only classes compiled from the current source tree.
code_dir="$(mktemp -d out/dev-connect/code.XXXXXX)"
trap 'rm -rf -- "$code_dir"' EXIT
mkdir "$code_dir/classes" "$code_dir/dex"
python3 - <<'PY'
import zipfile
from PIL import Image,ImageDraw
im=Image.new('RGB',(72,72),(24,66,118));draw=ImageDraw.Draw(im)
draw.arc((7,14,65,70),205,335,fill='white',width=5)
draw.arc((18,27,54,63),205,335,fill='white',width=5)
draw.ellipse((31,49,41,59),fill='white')
im.save('out/dev-connect/res/drawable/icon.png')
# Reuse the verified v0.11 bridge and adbd, byte-for-byte. No firmware edits.
with zipfile.ZipFile('vendor/packages/OpenMemories-Tweak-release-0.11.apk') as src:
    for name in ('libtweak.so','libadbd.so'):
        target='out/dev-connect/'+name
        with open(target,'wb') as out:out.write(src.read('lib/armeabi/'+name))
PY
javac -encoding UTF-8 --release 7 -Xlint:-options -d out/dev-connect/tests dev-connect/src/io/github/englandlobster/sonydevconnect/WpaProfile.java dev-connect/tests/WpaProfileTest.java
java -cp out/dev-connect/tests io.github.englandlobster.sonydevconnect.WpaProfileTest
javac -encoding UTF-8 --release 7 -Xlint:-options -d out/dev-connect/tests dev-connect/src/io/github/englandlobster/sonydevconnect/WpaProfile.java dev-connect/src/io/github/englandlobster/sonydevconnect/WifiSeed.java dev-connect/tests/WifiSeedTest.java
java -Dfile.encoding=UTF-8 -cp out/dev-connect/tests io.github.englandlobster.sonydevconnect.WifiSeedTest out/dev-connect/tests
javac --release 7 -Xlint:-options -d out/dev-connect/tests dev-connect/src/io/github/englandlobster/sonydevconnect/ConnectionGate.java dev-connect/src/io/github/englandlobster/sonydevconnect/AdbShutdown.java dev-connect/tests/DebugLifecycleTest.java
java -cp out/dev-connect/tests io.github.englandlobster.sonydevconnect.DebugLifecycleTest
javac --release 7 -Xlint:-options -d out/dev-connect/tests dev-connect/src/io/github/englandlobster/sonydevconnect/ExitVisit.java dev-connect/tests/ExitVisitTest.java
java -cp out/dev-connect/tests io.github.englandlobster.sonydevconnect.ExitVisitTest
"$bt/aapt2" compile --dir out/dev-connect/res -o out/dev-connect/res.zip
"$bt/aapt2" compile --dir dev-connect/res -o out/dev-connect/app-res.zip
"$bt/aapt2" link -o out/dev-connect/unsigned.apk --manifest dev-connect/AndroidManifest.xml -I "$jar" --min-sdk-version 10 --target-sdk-version 10 -A dev-connect/assets out/dev-connect/res.zip out/dev-connect/app-res.zip
find dev-connect/src -name '*.java' > "$code_dir/sources.txt"
javac -encoding UTF-8 --release 7 -Xlint:-options -cp "$jar" -d "$code_dir/classes" @"$code_dir/sources.txt"
find "$code_dir/classes" -name '*.class' > "$code_dir/classes.txt"
java -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 10 --lib "$jar" --output "$code_dir/dex" @"$code_dir/classes.txt"
python3 - "$code_dir/dex/classes.dex" <<'PY'
import sys
import zipfile
with zipfile.ZipFile('out/dev-connect/unsigned.apk','a',compression=zipfile.ZIP_DEFLATED) as z:
    z.write(sys.argv[1],'classes.dex')
    # Same layout as LUT Camera: primary (armeabi-v7a) and secondary (armeabi)
    # ABI directories, regular files with 0755. The ARMv5TE Tweak binaries run
    # unchanged on the ARMv7 bodies; the app also extracts them itself if the
    # platform copy is missing (NativeLibs).
    for abi in ('armeabi-v7a','armeabi'):
        for name in ('libtweak.so','libadbd.so'):
            info=zipfile.ZipInfo('lib/'+abi+'/'+name,date_time=(2026,1,1,0,0,0))
            info.create_system=3
            info.external_attr=0o100755<<16
            info.compress_type=zipfile.ZIP_DEFLATED
            with open('out/dev-connect/'+name,'rb') as f:z.writestr(info,f.read())
PY
"$bt/zipalign" -f 4 out/dev-connect/unsigned.apk out/dev-connect/aligned.apk
"$bt/apksigner" sign --ks out/test.keystore --ks-pass pass:android --key-pass pass:android --min-sdk-version 10 --v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false --out dist/SonyDevConnect.apk out/dev-connect/aligned.apk
"$bt/apksigner" verify --min-sdk-version 10 --verbose dist/SonyDevConnect.apk
"$bt/aapt" dump badging dist/SonyDevConnect.apk
python3 - <<'PY'
import zipfile,hashlib,json
p='dist/SonyDevConnect.apk'
with zipfile.ZipFile(p) as z:
    assert z.read('classes.dex')[:8]==b'dex\n035\x00'
    assert z.testzip() is None
    for abi in ('armeabi-v7a','armeabi'):
        for name in ('libtweak.so','libadbd.so'):
            info=z.getinfo('lib/'+abi+'/'+name)
            assert (info.external_attr>>16)&0o777==0o755, info.filename
            assert z.read(info.filename)==open('out/dev-connect/'+name,'rb').read(), info.filename
    print(json.dumps({'artifact':p,'bytes':len(open(p,'rb').read()),'sha256':hashlib.sha256(open(p,'rb').read()).hexdigest(),'dex':'035','embedded_network_credentials':False}))
PY
