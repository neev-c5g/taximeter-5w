#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
JDK="${JDK:?set JDK to a JDK 17 home}"
OUT=$(mktemp -d "${TMPDIR:-/tmp}/taxi-migration-test.XXXXXX")
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 8 -d "$OUT" "$ROOT/tests/migration-stubs/android/content/Context.java" "$ROOT/tests/migration-stubs/android/content/pm/PackageManager.java" "$ROOT/app/src/dev/neevc5g/taximeter/MigrationGate.java" "$ROOT/tests/MigrationGateTest.java" "$ROOT/bridge/src/hmgapi/vehicle/TaxiUidPolicy.java" "$ROOT/tests/TaxiUidPolicyTest.java"
"$JDK/bin/java" -cp "$OUT" dev.neevc5g.taximeter.MigrationGateTest
"$JDK/bin/java" -cp "$OUT" hmgapi.vehicle.TaxiUidPolicyTest
