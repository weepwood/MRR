#!/bin/sh
# Maven Wrapper calls unzip only after verifying its pinned ZIP checksum.
set -eu
if [ "${1:-}" = "-q" ]; then shift; fi
[ "$#" -eq 3 ] && [ "$2" = "-d" ] || exit 2
archive=$1
directory=$3
(cd "$directory" && jar xf "$archive")
found=false
for executable in "$directory"/apache-maven-*/bin/mvn; do
    [ -f "$executable" ] || continue
    chmod +x "$executable"
    found=true
done
[ "$found" = true ]
