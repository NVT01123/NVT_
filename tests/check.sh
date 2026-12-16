#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmpdir=$(mktemp -d)
trap 'rm -rf "$tmpdir"' EXIT
src=app/src/main/java/dev/nvt/screenrelay
javac --release 17 -d "$tmpdir" "$src"/TextGeometry.java "$src"/ScreenChangeDetector.java \
    "$src"/ScrollMatch.java "$src"/TranslationContext.java "$src"/TextStyle.java \
    tests/TranslationChecks.java tests/UpgradeChecks.java
java -ea -cp "$tmpdir" dev.nvt.screenrelay.TranslationChecks
java -ea -cp "$tmpdir" dev.nvt.screenrelay.UpgradeChecks
python3 tests/compare.py
