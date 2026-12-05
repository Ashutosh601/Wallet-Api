#!/bin/sh
set -eu
VERSION=3.9.11
BASE_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
WRAPPER_DIR="$BASE_DIR/.mvn/wrapper"
MAVEN_HOME="$WRAPPER_DIR/apache-maven-$VERSION"
if [ ! -x "$MAVEN_HOME/bin/mvn" ]; then
  ZIP_FILE="$WRAPPER_DIR/apache-maven-$VERSION-bin.zip"
  URL="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$VERSION/apache-maven-$VERSION-bin.zip"
  echo "Downloading Apache Maven $VERSION..."
  if command -v curl >/dev/null 2>&1; then curl -fsSL "$URL" -o "$ZIP_FILE"
  else wget -q "$URL" -O "$ZIP_FILE"; fi
  unzip -q -o "$ZIP_FILE" -d "$WRAPPER_DIR"
fi
exec "$MAVEN_HOME/bin/mvn" "$@"
