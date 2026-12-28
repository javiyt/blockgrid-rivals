# BlockGrid Rivals · Reglas de la edición Aventura

Elige una pieza de la bandeja y colócala para completar filas y columnas. En el modo Libre intentas superar tu récord. En Aventura cada victoria añade una tesela a una ilustración de ocho partes. El reto diario concede un sello de calendario. Sin temporizador, compras ni conexión.

## Tablero y bandeja

- 8 × 8. Origen arriba a la izquierda, (fila, columna) de 0 a 7. Mostrar A–H para columnas y 1–8 para filas. Las formas tienen orientación fija. El ancla es la esquina superior izquierda de su caja, aunque dicha esquina esté vacía.
- Tres posiciones estables A, B y C, índices 0, 1 y 2. Se pueden usar en cualquier orden. Un hueco usado se queda vacío. Solo se reparte otra tanda al gastar las tres piezas. El motor nunca baraja al previsualizar, rotar la pantalla o reabrir la app.
- Una casilla ocupada bloquea. Una gema es un bloque ocupado. Solo se recoge al borrar la celda. No hay gravedad. El mismo motor sirve para los tres modos.

## Catálogo v1 y reparto

Cada forma se codifica por filas separadas por /, con X para ocupado y punto para hueco. El orden de esta tabla es parte del contrato.

| Índice | ID | Forma |
|---|---|---|
| 0 | punto | `X` |
| 1 | parH | `XX` |
| 2 | parV | `X/X` |
| 3 | tríoH | `XXX` |
| 4 | tríoV | `X/X/X` |
| 5 | codo | `X./XX` |
| 6 | ángulo | `.X/XX` |
| 7 | cuadro | `XX/XX` |
| 8 | te | `XXX/.X.` |
| 9 | escalón | `.XX/XX.` |
| 10 | vara | `XXXX` |
| 11 | silla | `X./X./XX` |

## Modo Libre

Inicio vacío, turno, puntos y racha a cero. Emplear un estado de 32 bits sin signo en Long. Para cada extracción calcular `s = (1664525L * s + 1013904223L) and 0xffffffffL` y obtener `(s * 12L) / 4294967296L` mediante división entera. Cada tanda consume tres extracciones, por orden A, B, C. Puede haber duplicados. Con semilla 0 salen 2, 3 y 9. La app elige la semilla al crear una sesión. El récord es el máximo de puntos alcanzado en Libre.

## Resolver una jugada

1. Validar sesión, fase, turno, hueco, límites y colisiones. Una acción inválida devuelve motivo sin gastar pieza, turno ni racha. Al soltar o tocar se confirma exactamente la posición previsualizada.
2. Marcar la pieza, calcular todas las filas y columnas completas antes de vaciarlas y borrar su unión. Si una gema pertenece a dos líneas se recoge una vez.
3. Sea n el tamaño colocado y L el total de líneas. Si L es cero, reiniciar racha a 0 y sumar n. Si L es positivo, incrementar racha y sumar `n + 12 × L² + 4 × (racha − 1)`. Usar Long. Combo significa varias líneas en una misma acción. Racha significa jugadas consecutivas con al menos una línea. Son reglas propias de puntuación.
4. Consumir el hueco, avanzar turno y objetivos. Una victoria de Aventura o Diario tiene prioridad sobre cualquier derrota. Si no se ganó y la bandeja quedó vacía, cargar la siguiente. Si no hay más tandas, perder. Si ninguna pieza restante cabe en ninguna posición, perder incluso con casillas libres. No saltar una pieza atascada ni adelantar el reparto.
5. Conservar al pausar y separar los tres modos. Una partida terminada no acepta entradas de juego. Reiniciar un nivel restaura sus tandas y tablero. En Libre genera nueva semilla.

## Casos de referencia

- Cuadro en (6,6) sobre vacío suma 4. En (6,7) se rechaza. Si solo (0,0) está ocupada, ángulo cabe con ancla en (0,0).
- Preparar fila 1 y columna 5 llenas salvo (1,5), resto vacío. Un punto en la intersección borra 15 casillas, suma 49 desde racha cero y deja racha 1. Si en otra posición preparada con racha 1 un par cierra una sola línea, suma 18. Una jugada sin líneas rompe la racha.
- En un damero con ocupación cuando (r+c) es par, parH, cuadro y parV quedan bloqueados. Si queda un punto sí hay jugada.
- L01 tiene seis bloques en la fila superior. La pieza A en G1 logra el objetivo en un turno y suma 14. La solución de referencia usa el cuadro en G1 y suma 16. Ambas deben ganar.

## Campaña incluida

La carpeta `content/` contiene `campaign.json`, `solutions.json` y `validate_levels.py`. Ejecuta `python3 content/validate_levels.py` para reproducir una victoria por nivel sin Android. La prueba JVM debe validar el motor real de manera independiente. Solo el JSON de campaña se empaqueta como recurso de juego. Las soluciones son datos de test.

- Cada nivel tiene id L01–L24, capítulo 1–3, ocho filas de ocho caracteres (`.` libre, `X` bloque, `*` gema), una lista finita trays con triples de índices de shapes, goalLines y goalGems. Los dos umbrales son acumulativos y deben cumplirse a la vez. Cero implica que el objetivo está satisfecho desde el inicio. La victoria es inmediata.
- Las soluciones contienen acciones [hueco, fila, columna] de base cero. Los huecos conservan su índice en cada tanda. No se restringen otras soluciones. La prueba comprueba viabilidad, sin garantizar dificultad ni optimalidad.
- L01–08, «Alba», enseñan a cerrar líneas. L09–16, «Jardín», requieren extraer gemas. L17–24, «Observatorio», exigen ambos objetivos. Al inicio solo está disponible L01. Cada primera victoria de campaña abre el siguiente nivel y añade la tesela de esa posición. Se permite repetir niveles y guardar mejor puntuación por nivel.
- Reto diario local. Para una fecha de calendario usar floorMod(fecha.toEpochDay(),24) como índice de nivel de base cero. Abrir la variante reflejada horizontalmente. Reflejar tablero y geometría de cada pieza dentro de su caja, aunque la nueva orientación no exista en el catálogo. Ancla reflejada (r, 8−c−ancho). El reto no desbloquea niveles. Un sello por fecha, sin penalización por faltar. Si cambia el día durante una partida se respeta la fecha de inicio. Al terminar se ofrece el reto vigente. No se promete contenido infinito.

## Interfaz

Pantalla inicial con Libre, Aventura y Reto diario. En vertical usar cabecera, tablero y bandeja. En horizontal colocar mandos al lado. Destacar con forma y color la validez del destino. Mantener el dedo fuera de la previsualización, ofrecer colocación por toques y controles accesibles. Arte de mosaicos propio, efectos breves y movimiento reducido. La beta se distribuye solo para prueba local.

## Duelo local

El cuarto modo reutiliza Aventura con dos tableros independientes. Ver [reglas de Duelo](DUELOS.md). Los tres modos individuales siguen funcionando sin red.
