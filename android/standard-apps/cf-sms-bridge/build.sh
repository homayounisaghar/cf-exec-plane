#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?SDK required}"
sdk="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
bt="$ANDROID_HOME/build-tools/36.0.0"
lib="$ANDROID_HOME/platforms/android-36/android.jar"
if [[ ! -x "$bt/d8" || ! -f "$lib" ]]; then
  set +o pipefail
  yes | "$sdk" --licenses >/dev/null
  set -o pipefail
  "$sdk" "platforms;android-36" "build-tools;36.0.0"
fi
mkdir -p classes dex out
javac --release 17 -encoding UTF-8 -d classes Policy.java PolicyTest.java
java -cp classes dev.capabilityfabric.sms.PolicyTest
rm classes/dev/capabilityfabric/sms/PolicyTest.class
javac --release 17 -encoding UTF-8 -cp "$lib:classes" -d classes Main.java
jar cf input.jar -C classes .
"$bt/d8" --min-api 31 --release --lib "$lib" --output dex input.jar
"$bt/aapt2" compile --dir res -o resources.zip
"$bt/aapt2" link -I "$lib" --manifest AndroidManifest.xml -o base.apk --min-sdk-version 31 --target-sdk-version 36 resources.zip
zip -q -j base.apk dex/classes.dex
"$bt/zipalign" -f -P 16 4 base.apk out/unsigned.apk
"$bt/zipalign" -c -P 16 4 out/unsigned.apk
"$bt/aapt2" dump badging out/unsigned.apk >out/badging.txt
grep "package: name='dev.capabilityfabric.sms' versionCode='1' versionName='1.0.0'" out/badging.txt
cp provenance.txt out/
echo "public_source=$GITHUB_SHA" >>out/provenance.txt
(cd out && sha256sum unsigned.apk badging.txt provenance.txt > SHA256SUMS)
