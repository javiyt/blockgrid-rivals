# Contratos técnicos

Kotlin, Gradle Kotlin DSL, Android nativo, Compose y Material 3. Propuesta inicial de minSdk 26 y applicationId `dev.javiyt.blockgridrivals`. Anotar en la primera PR las versiones estables compatibles realmente compiladas, incluidas Java, Gradle, AGP, Kotlin, Compose y SDK. Conservarlas en el catálogo, wrapper y configuración de CI. No depender de Android Studio para ejecutar pruebas.

## Límites

- `:engine` es un módulo Kotlin/JVM puro. Modelos por valor, sin Context, reloj, E/S, Compose, coroutines ni generadores globales. Igualdad por contenido y colecciones inmutables de cara al llamador. Evitar exponer arrays mutables.
- `:app` depende de `:engine`. Una Activity, un ViewModel de partida y una interfaz declarativa. Inyección por constructor. Añadir adaptadores Android solo donde se necesiten. Persistencia privada mediante DataStore tipado y serializador versionado. En T29–T40 se añade :duel y se permite únicamente el transporte local descrito en DUELOS.md. Sin backend remoto.
- Flujo de datos unidireccional. Las vistas emiten intenciones, el ViewModel serializa y publica un único StateFlow. El motor calcula. La UI representa el resultado. No ejecutar jugadas en una recomposición. El arrastre se calcula localmente y cada intento lleva la identidad de sesión y el turno que vio el usuario.

## API orientativa, ampliable por tarea

| Entrada | Salida y responsabilidad |
|---|---|
| Board, Piece, Cell | Ocupación por valor, forma normalizada y posición |
| inspect(board, shape, anchor) | Celdas afectadas y causa de rechazo si la hay |
| resolve(placedBoard) | Tablero limpio, índices de líneas y unión de celdas borradas |
| draw(state) | Identificador de pieza y siguiente estado del generador |
| newGame(seed), play(state, action) | Estado inicial o resultado aceptado/rechazado. Un resultado aceptado incluye el delta visual de esa jugada |
| hasMove(state) | Consulta pura independiente de la fase almacenada |
| SessionStore | Cargar y guardar conjuntamente partida, récord y preferencias |

El estado estable incluye semilla inicial, s actual, catálogo/reglas, tablero, tres huecos con IDs opcionales, turno, puntos, racha, modo y fase. En campaña y reto guardar también ID y versión de contenido, índice de tanda, gemas, líneas y fecha de reto si procede. La campaña y el reto usan tandas fijas y no necesitan semilla. Persistir la versión de esquema por separado. Una sesión pausada conserva la partida activa. No guardar diálogos, animaciones, posición del dedo ni selección. Si una acción falla, el motor no modifica ni el estado de entrada ni la siguiente extracción.

## Comprobaciones

- Motor rápido con `./gradlew :engine:test`.
- Verificación normal desde T02 con `./scripts/check.sh`. Ejecuta pruebas JVM de ambos módulos, lint de debug y compilación del APK de depuración.
- Con emulador o dispositivo conectado, `./gradlew :app:connectedDebugAndroidTest`. Separar este trabajo de la verificación rápida. Declarar siempre qué dispositivo y qué pruebas faltan.
- Una tarea modifica los contratos solo en lo necesario. Si una prueba descubre una discrepancia entre reglas y código, añadir regresión y mantener las reglas documentadas. Si los propios requisitos se contradicen, describir la decisión pendiente.
