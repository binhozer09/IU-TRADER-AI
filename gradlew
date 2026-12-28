#!/bin/sh
# Gradle wrapper launcher (equivalente ao script padrão do Gradle 8.7).
APP_HOME=$(cd "$(dirname "$0")" && pwd)
if [ -n "$JAVA_HOME" ]; then JAVACMD="$JAVA_HOME/bin/java"; else JAVACMD="java"; fi
exec "$JAVACMD" -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \
  org.gradle.wrapper.GradleWrapperMain "$@"
