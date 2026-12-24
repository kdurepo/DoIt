$ErrorActionPreference="Stop"
Set-Location $PSScriptRoot
$j=(Get-ChildItem jdk/*/bin/java.exe).Directory.FullName; $env:JAVA_HOME=(Split-Path $j);$env:PATH="$j;$pwd\build\android-15;"+$env:PATH;

function Check-Step {if ($LASTEXITCODE -ne 0) {throw "Build stopped $LASTEXITCODE"}}
$android="platform/android-35/android.jar"
javac --release 11 -encoding UTF-8 -classpath "$android;sensor.jar" -d prod14 Body.java Q.java Core.java Pose.java Voice.java Notes.java Main.java Pulse.java
Check-Step
jar cf app.jar -C prod14 .
java -cp build/android-15/lib/d8.jar com.android.tools.r8.D8 --min-api 30 --lib $android --output dex app.jar sensor.jar
Check-Step
aapt2 link -I $android --manifest AndroidManifest.xml -A assets -o base.apk
Check-Step
python assemble.py
Check-Step
if (!(Test-Path orbit.jks)){keytool -genkeypair -storepass android -keypass android -keystore orbit.jks -alias orbit -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=DoIt Watch Local";Check-Step}
foreach ($type in @('Mini','Full')){
 zipalign -f 4 "$type-raw.apk" "$type-aligned.apk"
 Check-Step
 java -jar build/android-15/lib/apksigner.jar sign --ks orbit.jks --ks-pass pass:android --out "DoIt14-$type.apk" "$type-aligned.apk"
 Check-Step
 java -jar build/android-15/lib/apksigner.jar verify --verbose "DoIt14-$type.apk"
 Check-Step
}
