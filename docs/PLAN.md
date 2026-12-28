# Orden de desarrollo

Avanza por ID. Las dependencias indican requisitos directos. Antes de pasar de hito comprueba el resultado descrito. Las fichas son la especificación inicial. El seguimiento y las revisiones corresponden a las issues y PR.

## M1 · Base Android

Compilar desde un clon limpio y comprobar el proyecto en CI.

| ID | Entrega | Requiere |
|---|---|---|
| [T01](tareas/T01.md) | Inicializar el proyecto Android y el motor JVM | — |
| [T02](tareas/T02.md) | Unificar la verificación local y GitHub Actions | T01 |

## M2 · Modo libre

Jugar por toques y arrastre en un tablero 8×8. Comprobar combos y fin de partida.

| ID | Entrega | Requiere |
|---|---|---|
| [T03](tareas/T03.md) | Modelar las 64 casillas y las doce formas | T01 |
| [T04](tareas/T04.md) | Validar anclas y aplicar colocaciones atómicas | T03 |
| [T05](tareas/T05.md) | Resolver filas y columnas simultáneas | T04 |
| [T06](tareas/T06.md) | Repartir tandas reproducibles de tres piezas | T03 |
| [T07](tareas/T07.md) | Resolver una jugada, combos, rachas y derrota | T05, T06 |
| [T08](tareas/T08.md) | Conectar el motor al ViewModel y dibujar el tablero | T07 |
| [T09](tareas/T09.md) | Jugar por toques, terminar y volver a empezar | T08 |
| [T10](tareas/T10.md) | Añadir arrastre con previsualización precisa | T09 |
| [T11](tareas/T11.md) | Conservar partidas de referencia y probar invariantes | T10 |

## M3 · Aventura

Completar tres capítulos y 24 niveles con gemas y objetivos de líneas.

| ID | Entrega | Requiere |
|---|---|---|
| [T12](tareas/T12.md) | Leer y validar el catálogo de Aventura | T11 |
| [T13](tareas/T13.md) | Resolver objetivos de líneas y gemas con tandas finitas | T12 |
| [T14](tareas/T14.md) | Reproducir las 24 soluciones en CI | T13 |
| [T15](tareas/T15.md) | Crear inicio y mapa de capítulos | T14 |
| [T16](tareas/T16.md) | Jugar la campaña y continuar tras cada victoria | T15 |

## M4 · Progreso y reto diario

Conservar el progreso, resolver el reto del día y desbloquear mosaicos.

| ID | Entrega | Requiere |
|---|---|---|
| [T17](tareas/T17.md) | Definir el guardado versionado y validar la lectura | T16 |
| [T18](tareas/T18.md) | Reanudar, pausar y proteger el récord local | T17 |
| [T19](tareas/T19.md) | Preparar el reto diario sin servidor | T18 |
| [T20](tareas/T20.md) | Guardar sellos diarios y completar mosaicos | T19 |
| [T21](tareas/T21.md) | Crear una identidad visual y adaptar el diseño | T20 |
| [T22](tareas/T22.md) | Enseñar a colocar, encadenar y recoger gemas | T21 |
| [T23](tareas/T23.md) | Ofrecer controles accesibles sin arrastrar | T21 |
| [T24](tareas/T24.md) | Añadir respuesta visual, háptica y sonora opcional | T21 |

## M5 · Beta local

Verificar el equilibrio, la fluidez y la instalación de una beta privada.

| ID | Entrega | Requiere |
|---|---|---|
| [T25](tareas/T25.md) | Automatizar los recorridos críticos de Android | T22, T23, T24 |
| [T26](tareas/T26.md) | Medir el equilibrio de las partidas sin modificar las reglas | T11, T25 |
| [T27](tareas/T27.md) | Medir fluidez y consumo durante una partida larga | T25 |
| [T28](tareas/T28.md) | Preparar y verificar la beta privada instalable | T26, T27 |

## M6 · Duelo en la misma WiFi

Dos personas resuelven el mismo nivel desde dos teléfonos y ven el mismo resultado.

| ID | Entrega | Requiere |
|---|---|---|
| [T29](tareas/T29.md) | Definir el reto compartido y las reglas de victoria | T14, T16 |
| [T30](tareas/T30.md) | Reproducir y validar los movimientos del rival | T29 |
| [T31](tareas/T31.md) | Definir el protocolo y probarlo en memoria | T30 |
| [T32](tareas/T32.md) | Diseñar la sala, el selector de nivel y la salida conjunta | T31, T18 |
| [T33](tareas/T33.md) | Conectar dos móviles por la WiFi del router | T32 |
| [T34](tareas/T34.md) | Jugar el duelo simultáneo y confirmar el marcador | T33 |
| [T35](tareas/T35.md) | Recuperar la conexión sin perder ni repetir jugadas | T34 |

## M7 · Conexión directa y pruebas

Añadir Bluetooth, Wi-Fi Direct, revancha y reto diario. Verificar los tres transportes.

| ID | Entrega | Requiere |
|---|---|---|
| [T36](tareas/T36.md) | Jugar por Bluetooth clásico entre móviles vinculados | T35 |
| [T37](tareas/T37.md) | Jugar con Wi-Fi Direct sin router | T35 |
| [T38](tareas/T38.md) | Compartir el reto diario y pedir revancha | T35, T19, T20 |
| [T39](tareas/T39.md) | Automatizar duelos y verificar dos dispositivos reales | T36, T37, T38, T25 |
| [T40](tareas/T40.md) | Entregar la beta de Duelo local | T39, T28 |
