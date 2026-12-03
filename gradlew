#!/bin/sh
# VYRA Gradle launcher.
# - If gradle/wrapper/gradle-wrapper.jar exists, behaves like the standard Gradle wrapper.
# - Otherwise it downloads the Gradle distribution named in gradle-wrapper.properties once
#   (needs curl or wget, and unzip or jar) and runs it. Regenerate the official wrapper with:
#       ./gradlew wrapper --gradle-version 8.9
APP_HOME=$(cd "$(dirname "$0")" && pwd -P) || exit 1
WRAPPER_JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

if [ -f "$WRAPPER_JAR" ]; then
    if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then JAVACMD="$JAVA_HOME/bin/java"; else JAVACMD=java; fi
    exec "$JAVACMD" $JAVA_OPTS $GRADLE_OPTS "-Dorg.gradle.appname=gradlew" \
        -classpath "$WRAPPER_JAR" org.gradle.wrapper.GradleWrapperMain "$@"
fi

PROPS="$APP_HOME/gradle/wrapper/gradle-wrapper.properties"
URL=$(sed -n 's/^distributionUrl=//p' "$PROPS" | sed 's#\\##g')
[ -n "$URL" ] || { echo "distributionUrl missing in $PROPS" >&2; exit 1; }
NAME=$(basename "$URL" .zip)
DIR_NAME=$(echo "$NAME" | sed 's/-bin$//; s/-all$//')
DIST="${GRADLE_USER_HOME:-$HOME/.gradle}/vyra-bootstrap"
GRADLE_BIN="$DIST/$DIR_NAME/bin/gradle"

if [ ! -x "$GRADLE_BIN" ]; then
    mkdir -p "$DIST" || exit 1
    ZIP="$DIST/$NAME.zip"
    echo "gradle-wrapper.jar not found; downloading $URL" >&2
    if command -v curl >/dev/null 2>&1; then curl -fL -o "$ZIP" "$URL" || exit 1
    elif command -v wget >/dev/null 2>&1; then wget -O "$ZIP" "$URL" || exit 1
    else echo "Need curl or wget to download Gradle." >&2; exit 1; fi
    if command -v unzip >/dev/null 2>&1; then unzip -q -o "$ZIP" -d "$DIST" || exit 1
    elif command -v jar >/dev/null 2>&1; then (cd "$DIST" && jar xf "$ZIP") || exit 1
    else echo "Need unzip or jar to unpack Gradle." >&2; exit 1; fi
    rm -f "$ZIP"
    chmod +x "$GRADLE_BIN"
fi
exec "$GRADLE_BIN" "$@"
