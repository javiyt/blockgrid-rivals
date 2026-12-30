# Balance de juego sin cambiar las reglas (T26)

Informe de la medida de balance del issue #26 / [docs/tasks/T26.md](tasks/T26.md).
**No se cambió ninguna regla**: ni el motor (`Game.kt`, `Deal.kt`), ni el
catálogo de piezas, ni los premios, ni los contenidos. Todo el trabajo es
aditivo y vive en el source set de **test** de `:engine` más este documento
y `scripts/balance.sh`.

## Cómo reproducir

```bash
./scripts/balance.sh
```

El script ejecuta dos veces `./gradlew --no-daemon :engine:balanceSimulation`
(tarea opt-in registrada en `engine/build.gradle.kts`, **nunca** conectada a
`:engine:test` ni a ninguna tarea agregada: un push o PR jamás la ejecuta) y
compara los cuerpos de datos entre marcas `BEGIN_BALANCE_DATA` /
`END_BALANCE_DATA`. La única parte no determinista del script es la cabecera
(fecha, revisión, duración), que queda **fuera** de la región comparada.

- Datos de esta ejecución: **2026-12-30T18:18Z** (UTC).
- Revisión: `c51b54a840fcf70bf891963fbfd227d697c1a01c` (HEAD de
  `autopilot/issue-26`) **más los cambios de T26 sin commitear** en el
  worktree; el código del barrido es el de este árbol de trabajo.
- Entorno: macOS arm64, JDK 21 (toolchain Gradle), Gradle 8.9. El barrido es
  JVM puro: **no necesita Android SDK**.
- Determinismo: **PASS** — dos ejecuciones produjeron cuerpos de datos
  byte-idénticos (1091 líneas).
- Duración por ejecución: 3–4 s (500 partidas Free + 24 niveles de aventura ×
  2 estrategias).

Los datos completos están entre las marcas en la salida del script; las
tablas de abajo resumen y copian las secciones relevantes.

## Método

Dos estrategias deterministas sobre la API pública del motor (`place`,
`play`, `resolve`; sin tocar internos del motor), geometría entera de 64 bits
enmascarada (precedente `MoveOracle`):

- `FIRST_LEGAL_MOVE`: primera jugada legal en orden de slot (A→B→C) y luego
  fila por fila, columna por columna. Proxy de «juego descuidado».
- `HIGHEST_IMMEDIATE_SCORE`: máxima puntuación inmediata
  (`n + 12·L² + 4·(streak−1)`, docs/RULES.md paso 3), con el mismo orden de
  desempate. Proxy de «juego miopmente codicioso».

Free: semillas 0..499 (500 por estrategia), límite de 300 turnos. Una
partida se clasifica como `TERMINAL` (termina bloqueada antes del límite) o
`TRUNCATED` (alcanza el límite); el invariante `terminal + truncated = 500`
está testeado. Aventura: `content/campaign.json` versión 1, las 24 etiquetas
con sus lotes finitos; la semilla de sesión se deriva de la identidad del
nivel (docs/tasks/T13.md), así que cada nivel es reproducible.

Percentiles: rango más cercano (nearest-rank), aritmética entera exacta
(`ceil(p·n/100)`); la mediana es el «superior» de los dos centrales. Sin
punto flotante en los datos: los dos cuerpos comparados son byte-idénticos.

## Datos: modo Free (500 semillas por estrategia)

| Métrica | FIRST_LEGAL_MOVE | HIGHEST_IMMEDIATE_SCORE |
|---|---:|---:|
| Partidas terminales | 500 | 486 |
| Partidas truncadas (300 turnos) | 0 | 14 |
| Turnos: mediana / p10 / p90 | 38 / 23 / 65 | 106 / 47 / 212 |
| Puntos: mediana / p10 / p90 | 257 / 120 / 497 | 810 / 329 / 1664 |
| Partidas terminadas antes del turno 10 | 0 | 0 |
| Partidas con al menos un combo | 499 | 500 |
| Líneas totales (media por partida) | 5448 (10,9) | 20673 (41,3) |
| Racha máxima observada | 5 | 5 |

Filas notables (datos por semilla, sección `FREE` del cuerpo):

- `111` con FIRST_LEGAL: la partida más corta del barrido — 14 turnos, 56
  puntos, `BLOCKED`, 1 línea. Es la traza de referencia preservada
  (`BalanceReferenceTraces.freeTrace`, reproducida por test). Con HIGHEST la
  misma semilla dura 62 turnos y 411 puntos.
- `361` con FIRST_LEGAL: única semilla sin ningún movimiento que limpie
  líneas — 16 turnos, 49 puntos, `BLOCKED`, 0 combos. Con HIGHEST: 85
  turnos, 675 puntos, 1 combo.
- Las 14 semillas truncadas de HIGHEST (todas en el límite de 300): 12, 33,
  123, 131, 158, 160, 162, 225, 287, 288, 327, 335, 343, 437.

## Datos: modo Aventura (24 niveles × 2 estrategias)

Resumen de resultados (sección `CAMPAIGN` completa en el cuerpo de datos):

- Ganados por **ambas** estrategias: L01, L02, L08, L11 (4 niveles).
- Ganados solo por FIRST_LEGAL: L13, L17 (2).
- Ganados solo por HIGHEST: L04, L05, L10 (3).
- Ganados por ninguna: 15 niveles (L03, L06, L07, L09, L12, L14, L15, L16,
  L18–L24).

La traza de referencia de aventura es L01 con HIGHEST: la pieza cuadrada del
slot B en G1 completa la fila 0 y gana en 1 turno con 16 puntos
(`BalanceReferenceTraces.campaignTrace`), la ruta de solución documentada en
docs/RULES.md y content/solutions.json.

## Sesgo de cada estrategia y del límite de 300 turnos

**FIRST_LEGAL_MOVE** subestima lo alcanzable: no persigue combos ni
prepara rachas, así que su puntuación mediana (257) es ~⅓ de la del juego
codicioso (810) y limpia ~1 línea por partida frente a ~41. Sus partidas
terminan de forma natural (p90 = 65 ≪ 300): el límite de 300 **no recorta
ninguna** de sus 500 partidas, así que sus estadísticos no están censurados.
Mide «cuánto dura un juego descuidado», no «cuánto se puede puntuar».

**HIGHEST_IMMEDIATE_SCORE** es un optimizador miop: maximiza puntos
inmediatos sin planificar. Alarga las partidas (mediana 106, p90 212) y el
límite de 300 turnos **censura 14 de 500 partidas (2,8 %)**: para esas
semillas, turnos y puntos son **cotas inferiores**, no mediciones. El límite
es una válvula de seguridad del barrido, no una regla del juego; no cambia
ninguna dinámica, solo corta la simulación.

Ambas estrategias son bots deterministas: no aprenden, no se adaptan, no
experimen con el drag/rotación de la UI, y en Free no hay premios ni gemas.
Sirven para comparaciones internas (sesgo relativo entre estrategias y entre
versiones del contenido), **no** como modelo de comportamiento humano.

## Observaciones (datos) frente a hipótesis (no datos)

**Observaciones** (derivadas directamente de los datos acima):

1. La puntuación alcanzable con juego descuidado es ~3× menor que con juego
   miop (257 vs 810 de mediana); la brecha crece en la cola (497 vs 1664 en
   p90).
2. Ninguna estrategia termina una partida en menos de 10 turnos (`ENDINGS_
   BEFORE_TURN_10 = 0` en ambas); la más corta es de 14 turnos (semilla 111).
3. El juego codicioso casi cuadruplica el rendimiento (41,3 vs 10,9 líneas
   por partida) a cambio de ~2,8× más turnos y del 2,8 % de partidas
   censuradas por el límite.
4. En Aventura, ninguna de las dos estrategias gana 15 de 24 niveles, y las
   que ganan son distintas (FIRST gana L13/L17; HIGHEST gana L04/L05/L10).
   `content/solutions.json` contiene rutas humanas verificadas por nivel:
   las estrategias codiciosas **no** son la ruta de solución prevista.
5. La racha máxima observada es 5 en ambas estrategias sobre 1000 partidas.

**Hipótesis** (pendientes de verificación, **no** afirmaciones de datos):

- La dificultad de los niveles finales (L18+) puede venir del diseño de
  lotes más que de la habilidad; solo lo dirá una prueba humana.
- El sistema de rachas premia planificar sobre la codicia inmediata; la
  brecha 2↔3 de las observaciones es consistente con ello, pero no lo
  demuestra.
- Un jugador humano real puntuaría entre ambas estrategias (o por encima de
  HIGHEST con planificación); esto **no** se puede afirmar sin usuarios.

## Propuestas (máximo tres, cada una con métrica verificable)

1. **Estrategia con búsqueda de 1 turno** («HIGHEST con mirada de un paso»):
   añadir una tercera estrategia al barrido que evalúe el tablero resultante
   de cada jugada (no solo el puntaje inmediato). Métrica de éxito: la
   mediana de puntos de la nueva estrategia supera a HIGHEST en ≥ 15 %
   verificable reejecutando `scripts/balance.sh` y comparando
   `POINTS_MEDIAN`; si no supera el umbral, la miopía no es la métrica
   dominante y se documenta.
2. **Prueba humana de dificultad de Aventura** — **PENDIENTE** (requiere
   personas; no se realizó en esta tarea): 5 probadores × 24 niveles,
   registrando intentos y tiempo por nivel. Métrica de éxito: identificar
   niveles con tasa de completado < 50 % o salto > 2× en intentos medios
   respecto al nivel anterior; esos niveles se marcan como Saltos de
   dificultad en un issue posterior. Sin esta prueba no se afirma nada sobre
   dificultad real.
3. **Análisis de sensibilidad del límite**: reejecutar las 14 semillas
   truncadas de HIGHEST con límite 600. Métrica de éxito: contar cuántas
   terminan (`TERMINAL`) antes del turno 600; si es 0, el límite de 300 no
   oculta comportamiento terminal en esas semillas y basta con reportarlo;
   si es > 0, el límite censuraa dinámicas reales y se documenta el tramo
   perdido.

Ninguna propuesta cambia reglas ni contenido; todas se verifican reejecutando
el mismo barrido determinista.

## Guía de prueba manual (reproducible)

En el teléfono (apk debug de `:app:assembleDebug`):

1. **Modo Free**: jugar 10 partidas completas anotando turnos y puntos de
   cada una; ninguna regla cambia, así que los números deben ser jugables
   (sin crasheos, sin líneas fantasma). Viaje mínimo: abrir la app → JUGAR →
   terminar una partida hasta BLOQUEO → anotar.
2. **Aventura L01 (caso de referencia)**: entrar en Aventura → nivel 1 →
   colocar la pieza cuadrada en G1 (fila 0, columna 7) con la pieza del slot
   B: la fila se limpia y el nivel se gana en 1 turno con 16 puntos
   (docs/RULES.md, «Reference cases»). Si el engine cambia, este viaje debe
   fallar primero en `BalanceReferenceTracesTest`.
3. **Reproducción del barrido en el teléfono no aplica**: el barrido es JVM
   puro; en el teléfono solo se usan las rutas 1 y 2.

En escritorio (replicable sin teléfono):

```bash
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools  # solo para :app
./scripts/balance.sh        # barrido + comparación de determinismo
./gradlew --no-daemon :engine:test --tests '*balance*'   # regresiones rápidas
```

## Archivos relacionados

- `engine/src/test/.../balance/BalanceStrategy.kt` — estrategias y geometría.
- `engine/src/test/.../balance/BalanceSimulator.kt` — simulador Free/Aventura.
- `engine/src/test/.../balance/BalanceSimulationMain.kt` — `main()` del
  barrido opt-in (marcas de datos, agregados).
- `engine/src/test/.../balance/BalanceReferenceTraces.kt` — trazas cortas
  revisadas (Free semilla 111; Aventura L01).
- `engine/src/test/.../balance/BalanceSimulationTest.kt` y
  `BalanceReferenceTracesTest.kt` — regresiones rápidas (invariante de
  conteo, determinismo, desempates, fórmula de puntuación, percentiles,
  contenido real, guarda estructural del barrido opt-in).
- `engine/build.gradle.kts` — registro opt-in de `balanceSimulation`.
- `scripts/balance.sh` — ejecutor opt-in con doble ejecución y diff.