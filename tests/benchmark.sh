#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
adb="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
"$adb" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$adb" shell run-as dev.nvt.screenrelay rm -f cache/translation.tsv
"$adb" shell am instrument -w dev.nvt.screenrelay.test/dev.nvt.screenrelay.TranslationBenchmark
mkdir -p app/build/review
"$adb" exec-out run-as dev.nvt.screenrelay cat cache/translation.tsv > app/build/review/translation.tsv
python3 tests/compare.py --run app/build/review/translation.tsv
