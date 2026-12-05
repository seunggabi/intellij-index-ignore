#!/bin/bash
# Usage: ./build.sh [install|release]
#   (none)   compile against the installed IntelliJ, run the matcher tests, write dist/index-ignore-<version>.jar
#   install  also copy the jar into the IDE plugins dir (restart to apply)
#   release  also tag v<version> and publish a GitHub release with the jar
set -euo pipefail
cd "$(dirname "$0")"
IDE="${IDE:-$HOME/Applications/IntelliJ IDEA.app/Contents}"
[ -d "$IDE" ] || IDE="/Applications/IntelliJ IDEA.app/Contents"
# JDK 21+; falls back to the IDE's bundled runtime
JAVAC="${JAVAC:-$(/usr/libexec/java_home -F -v 21+ 2>/dev/null || true)/bin/javac}"
[ -x "$JAVAC" ] || JAVAC="$IDE/jbr/Contents/Home/bin/javac"
export PATH="$(dirname "$JAVAC"):$PATH"
VERSION=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' resources/META-INF/plugin.xml)
rm -rf out && mkdir -p out/classes out/test dist
"$JAVAC" --release 21 -nowarn -encoding UTF-8 -cp "$IDE/lib/*" -d out/classes src/seunggabi/indexignore/*.java
"$JAVAC" --release 21 -nowarn -encoding UTF-8 -cp out/classes -d out/test test/seunggabi/indexignore/*.java
"$(dirname "$JAVAC")/java" -cp out/classes:out/test seunggabi.indexignore.IgnoreRulesTest
cp -R resources/. out/classes/
JAR="dist/index-ignore-${VERSION}.jar"
(cd out/classes && jar cf "../../$JAR" .)
echo "built: $JAR"
if [ "${1:-}" = install ]; then
  IDE_VER=$(python3 -c "import json,sys;v=json.load(open(sys.argv[1]))['version'].split('.');print(v[0]+'.'+v[1])" "$IDE/Resources/product-info.json")
  DEST="$HOME/Library/Application Support/JetBrains/IntelliJIdea${IDE_VER}/plugins/index-ignore/lib"
  mkdir -p "$DEST" && cp "$JAR" "$DEST/index-ignore.jar"
  echo "installed: $DEST — restart the IDE"
fi
if [ "${1:-}" = release ]; then
  git diff --quiet && git diff --cached --quiet || { echo "commit first"; exit 1; }
  git tag "v$VERSION" && git push origin HEAD "v$VERSION"
  gh release create "v$VERSION" "$JAR" --title "v$VERSION" --latest \
    --notes "$(sed -n 's:.*<change-notes><!\[CDATA\[\(.*\)\]\]></change-notes>.*:\1:p' resources/META-INF/plugin.xml | sed 's:<br>:\n:g' | head -1)"
fi
