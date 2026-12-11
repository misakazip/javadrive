#!/bin/sh
# The build prepends this script to the jar, yielding a single self-contained executable.
# Java reads a jar from its end, so it ignores these leading lines and "$0" is itself a valid jar.
exec java -jar "$0" "$@"
