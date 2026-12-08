#!/bin/sh
# Vista Vial - arranque en Linux y macOS. Pulsa Ctrl+C para detener el bot.
set -eu
cd "$(dirname "$0")"

if [ ! -f vistavialbot.jar ]; then
  echo "No se encuentra vistavialbot.jar. Compílalo con: mvn clean package" >&2
  exit 1
fi

JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! "$JAVA" -version >/dev/null 2>&1; then
  echo "No se encuentra Java. Instala Java 21 o superior: https://adoptium.net/" >&2
  exit 1
fi

exec "$JAVA" -jar vistavialbot.jar "$@"
