# BlockGrid Rivals · Aventura y Duelo local

Puzle Android sin conexión. Coloca piezas en el tablero 8×8. Encadena líneas para superar tu récord, recoge gemas en 24 niveles y completa un reto diario.

La documentación incluye 40 tareas. T01 crea el proyecto. T09 ofrece una partida por toques y T10 incorpora el arrastre. T16 cierra el recorrido de Aventura, T19 activa el reto diario y T28 prepara la beta local.

## Requisitos y compilación (T01)

Versiones estables realmente compiladas (se conservan en `gradle/libs.versions.toml` y `gradle/wrapper/gradle-wrapper.properties`):

| Herramienta | Versión |
|---|---|
| JDK | 21 (OpenJDK; probado con 21.0.13) |
| Gradle (wrapper oficial) | 8.9 |
| AGP | 8.5.2 |
| Kotlin | 1.9.24 (Compose Compiler 1.5.14) |
| Compose BOM | 2024.06.00 |
| compileSdk / targetSdk | 34 / 34 |
| minSdk | 26 |
| build-tools | 34.0.0 |

Instalación del JDK y del SDK de Android (macOS con Homebrew; en otros sistemas use los instaladores oficiales):

```sh
brew install openjdk@21
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
brew install --cask android-commandlinetools
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```

Alternativa: Android Studio instala el SDK y acepta licencias desde su interfaz. No se necesita Android Studio para compilar ni para ejecutar pruebas.

Clon limpio y verificación (desde la raíz del repositorio; el wrapper es ejecutable y no requiere Gradle previo):

```sh
git clone https://github.com/javiyt/blockgrid-rivals.git && cd blockgrid-rivals
./gradlew :engine:test :app:assembleDebug :app:lintDebug
python3 content/validate_levels.py
```

El APK de depuración se genera en `app/build/outputs/apk/debug/app-debug.apk`. `local.properties` (con `sdk.dir=...`) y los builds quedan excluidos por `.gitignore`, igual que claves y keystores.

Para instalar en un dispositivo o emulador: `./gradlew :app:installDebug` (se requiere ADB y un dispositivo conectado).

## Duelo local

[T29–T40](docs/DUELOS.md) añaden partidas 1 contra 1 en la misma WiFi, Bluetooth clásico o Wi-Fi Direct, sin servidores externos. La primera partida por LAN se prueba en T34.

## Contenido jugable para integrar

- [24 niveles y 12 formas](content/campaign.json)
- [Soluciones para tests](content/solutions.json)
- [Validador](content/validate_levels.py), ejecutable con `python3 content/validate_levels.py`

## Empezar con una IA

Copia este encargo en una sesión con acceso al repositorio.

> Trabaja únicamente en T01 de BlockGrid Rivals. Lee AGENTS.md, docs/REGLAS.md, docs/ARQUITECTURA.md y docs/tareas/T01.md. Si tienes acceso a GitHub, comprueba también la issue [T01] por si se ha actualizado. Inspecciona el repositorio y ejecuta la tarea completa, incluidas las pruebas que tengas disponibles. Respeta el alcance y los criterios de aceptación. Al acabar, deja un resumen verificable y detente antes de T02. No hagas merge ni publiques la aplicación.

En sesiones posteriores sustituye T01 por el ID elegido y T02 por el siguiente. Para revisar una entrega usa [la plantilla de PR](.github/pull_request_template.md).

## Documentación

- [Orden de trabajo y dependencias](docs/PLAN.md)
- [Reglas y ejemplos](docs/REGLAS.md)
- [Arquitectura y comandos](docs/ARQUITECTURA.md)
- [Protocolo de la IA](AGENTS.md)

## Hitos

- **M1 · Base Android**. Compilar desde un clon limpio y comprobar el proyecto en CI.
- **M2 · Modo libre**. Jugar por toques y arrastre en un tablero 8×8. Comprobar combos y fin de partida.
- **M3 · Aventura**. Completar tres capítulos y 24 niveles con gemas y objetivos de líneas.
- **M4 · Progreso y reto diario**. Conservar el progreso, resolver el reto del día y desbloquear mosaicos.
- **M5 · Beta local**. Verificar el equilibrio, la fluidez y la instalación de una beta privada.
- **M6 · Duelo en la misma WiFi**. Dos personas resuelven el mismo nivel desde dos teléfonos y ven el mismo resultado.
- **M7 · Conexión directa y pruebas**. Añadir Bluetooth, Wi-Fi Direct, revancha y reto diario. Verificar los tres transportes.
