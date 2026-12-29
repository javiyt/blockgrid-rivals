#!/usr/bin/env bash
# Verificación reproducible de BlockGrid Rivals (T02).
#
# Fuente única de la lista de tareas de verificación: el workflow "Android CI"
# (.github/workflows/android-ci.yml) ejecuta este script, de modo que la
# verificación local y la de CI son idénticas por construcción.
#
# - Ejecutable y llamable desde cualquier directorio (resuelve la raíz del
#   repositorio a partir de la propia ruta del script).
# - Falla ante el primer error con código de salida distinto de cero
#   (set -euo pipefail); la salida de Gradle se muestra íntegra.
#
# Requisitos del entorno: JDK 21 y Android SDK (android-34, build-tools
# 34.0.0), visibles vía JAVA_HOME/ANDROID_HOME o local.properties (ver README).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

# Tareas en el mismo orden que docs/tareas/T02.md:
# pruebas JVM de ambos módulos, lint de debug y APK de depuración.
./gradlew --no-daemon :engine:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug