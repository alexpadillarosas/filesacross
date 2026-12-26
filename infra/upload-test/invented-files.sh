#!/usr/bin/env bash
# Builds the maker of the invented files (transfers/src/test), for test.mjs and measure-reading.sh.
set -eu
cd "$(dirname "$0")/../.."
./mvnw --batch-mode --quiet -pl transfers -am test-compile \
  org.apache.maven.plugins:maven-dependency-plugin:3.9.0:build-classpath \
  -Dmdep.outputFile=target/invented-files.classpath -Dmdep.includeScope=test
echo "Ready."
