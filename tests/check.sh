#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmpdir=$(mktemp -d)
trap 'rm -rf "$tmpdir"' EXIT
src=app/src/main/java/dev/nvt/screenrelay
javac --release 17 -d "$tmpdir" "$src"/TextGeometry.java "$src"/TextRow.java "$src"/RowInk.java "$src"/ScreenChangeDetector.java \
    "$src"/ScrollMatch.java "$src"/TranslationContext.java "$src"/TranslationContinuity.java "$src"/TextStyle.java \
    "$src"/BadgeInk.java tests/BadgeInkChecks.java "$src"/PageHistory.java tests/PageHistoryChecks.java tests/TranslationChecks.java tests/UpgradeChecks.java tests/RowInkChecks.java
java -ea -cp "$tmpdir" dev.nvt.screenrelay.TranslationChecks
java -ea -cp "$tmpdir" dev.nvt.screenrelay.PageHistoryChecks
java -ea -cp "$tmpdir" dev.nvt.screenrelay.BadgeInkChecks
java -ea -cp "$tmpdir" dev.nvt.screenrelay.UpgradeChecks
java -ea -Djava.awt.headless=true -cp "$tmpdir" dev.nvt.screenrelay.RowInkChecks
python3 tests/compare.py
