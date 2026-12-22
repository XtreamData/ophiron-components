#!/bin/sh
# Writes the component's folder, with the runtime jar its spec imports, into <out> (tools/classic.py runs this).
#   build.sh <out>
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$1
mvn -B -q -f "$HERE/pom.xml" package
VERSION=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$HERE/pom.xml" | head -1)
cp -r "$HERE/components/tPostgresqlCDCInput" "$OUT/"
cp "$HERE/target/ophiron-postgresql-cdc-$VERSION.jar" "$OUT/tPostgresqlCDCInput/"
