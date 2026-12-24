#!/bin/bash
# Linux equivalent of make.ps1 (+ assemble.py). Run from doit14-optimized/.
set -e
cd "$(dirname "$0")"
BT=build-tools
JDK=$(echo $BT/jdk-17*)
export JAVA_HOME=$PWD/$JDK
export PATH=$JAVA_HOME/bin:$PWD/$BT/android-15:$PATH
SRC=work
ANDROID=$BT/android-35/android.jar
rm -rf prod14 dex app.jar base.apk Mini-raw.apk Full-raw.apk Mini-aligned.apk Full-aligned.apk
mkdir -p dex
javac --release 11 -encoding UTF-8 -classpath "$ANDROID:$BT/sensor.jar" -d prod14 \
  $SRC/Body.java $SRC/Q.java $SRC/Core.java $SRC/Pose.java $SRC/Voice.java $SRC/Notes.java $SRC/Main.java $SRC/Pulse.java
jar cf app.jar -C prod14 .
java -cp $BT/android-15/lib/d8.jar com.android.tools.r8.D8 --min-api 30 --lib $ANDROID --output dex app.jar $BT/sensor.jar
aapt2 link -I $ANDROID --manifest $SRC/AndroidManifest.xml -A $SRC/assets -o base.apk
python3 - <<'PY'
import zipfile, shutil
for x in ['Mini','Full']:
    p=x+'-raw.apk'
    shutil.copyfile('base.apk',p)
    with zipfile.ZipFile(p,'a') as z:
        z.write('dex/classes.dex','classes.dex',compress_type=8)
        z.write('build-tools/ko.zip','assets/ko.zip',compress_type=0)
        for arch in ['arm64-v8a','armeabi-v7a']:
            z.write('work/lib/'+arch+'/liborbit.so','lib/'+arch+'/liborbit.so',compress_type=8)
            z.write('work/lib/'+arch+'/libvoice.so','lib/'+arch+'/libvoice.so',compress_type=8)
            z.write('work/vosk/jni/'+arch+'/libvosk.so','lib/'+arch+'/libvosk.so',compress_type=8)
        if x=='Full':
            z.write('build-tools/q.gguf','assets/q.gguf',compress_type=0)
PY
if [ ! -f orbit.jks ]; then
  keytool -genkeypair -storepass android -keypass android -keystore orbit.jks -alias orbit \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=DoIt Watch Local"
fi
for type in Mini Full; do
  zipalign -f 4 "$type-raw.apk" "$type-aligned.apk"
  java -jar $BT/android-15/lib/apksigner.jar sign --ks orbit.jks --ks-pass pass:android \
    --out "DoIt14-$type.apk" "$type-aligned.apk"
  java -jar $BT/android-15/lib/apksigner.jar verify --verbose "DoIt14-$type.apk" | head -5
done
ls -lh DoIt14-Mini.apk DoIt14-Full.apk
