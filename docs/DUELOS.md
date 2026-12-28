# BlockGrid Rivals · Duelo local para dos

## Cómo se juega

1. Una persona entra en **Duelo local**, elige una conexión y pulsa **Crear sala**. La otra selecciona **Unirme**. Se verifica la conexión en ambos móviles y el anfitrión admite a una sola persona.
2. El anfitrión propone un nivel de los 24 disponibles o el reto del día. Ambos ven el nivel, las metas, las tandas disponibles y las reglas de desempate. Se permite escoger cualquier nivel sin alterar los desbloqueos personales.
3. Al pulsar ambos **Listo**, aparece una cuenta atrás de tres segundos. Cada persona juega a su ritmo en su propia copia del tablero 8×8. Se conservan el arrastre, la previsualización, los toques y las reglas de Aventura. No se envían gestos ni se espera a que el otro juegue para poder colocar otra pieza.
4. Ambas personas reciben las mismas bandejas en el mismo orden. Dentro de cada bandeja pueden elegir piezas y posiciones diferentes. Cada jugador ve sus puntos, los puntos confirmados del rival y el progreso de ambos. La pantalla del rival y sus jugadas quedan ocultas en la interfaz.
5. Cada tablero se cierra al resolver las metas, agotar las piezas o quedarse sin movimientos. Quien termina espera. Una pantalla final muestra los puntos, el objetivo, las líneas, las gemas y el motivo del resultado. Se puede pedir revancha, cambiar de nivel o salir.

## Reglamento propuesto

| Situación | Resultado |
|---|---|
| Solo una persona resuelve el reto | Gana quien lo resuelve, aunque sume menos puntos |
| Ambas lo resuelven | Gana la puntuación mayor |
| Ambas lo resuelven con la misma puntuación | Empate |
| Ninguna lo resuelve | Sin ganador. Ofrecer reintento |
| Una persona se rinde durante la partida y la otra confirma la recepción | Victoria por abandono, separada del resultado por puntos |
| Se corta la conexión y no se recupera | Partida interrumpida, sin adjudicar victoria |

No hay límite de tiempo de juego, bonificación por rapidez ni penalización por latencia. Se aplican la fórmula y el fin inmediato por objetivos de docs/REGLAS.md. El marcador del rival es provisional hasta que ambos verifican el cierre. Los duelos no cambian récords de Libre, progresión de campaña, sesiones individuales, mosaicos ni sellos diarios.

**Prueba de aceptación con dos teléfonos.** En L01, la fila superior tiene seis casillas ocupadas. El móvil A arrastra el par horizontal a G1 y gana 14 puntos. El B usa el cuadrado en G1 y obtiene 16. Ambos completan una línea y gana B, aunque A haya acabado primero. Repetir invirtiendo el anfitrión y después usando el par en ambos teléfonos para comprobar un empate.

## Diseño técnico

- Mantener `:engine` puro. Añadir `:duel` en Kotlin/JVM, dependiente de `:engine`, para reglas, mensajes y estados de dos participantes. `:app` adapta Android y Compose, permisos, descubrimiento y transporte. El motor y el protocolo deben poder probarse sin radios ni emulador.
- Un coordinador de sala define el reto y la salida, pero ambos móviles recalculan los dos tableros a partir de acciones. Cada jugador produce únicamente sus movimientos. El rival valida la secuencia con el motor, sin confiar en puntos enviados. Este diseño detecta discrepancias y jugadas ilegales, sin prometer protección contra aplicaciones modificadas.
- Fases de sala previstas: conexión, confirmación, propuesta, preparación, cuenta atrás, partida, pausa de enlace, comprobación, resultado y cierre. La fase de cada tablero es independiente. Un jugador finalizado permanece conectado para validar al otro.
- Reto inmutable con versión de protocolo, versión de reglas y catálogo, ID de ronda, nivel, variante reflejada, fecha de origen si procede y huella SHA-256 de la definición efectiva. Calcular con biblioteca estándar sobre un formato canónico UTF-8 documentado con vectores de prueba. Incluir geometrías, tablero con gemas, orden de todas las tandas, objetivos y versión de puntuación. Ambos cargan contenido local y rechazan diferencias antes de jugar. Para el reto diario usar la fecha fijada por el anfitrión y mostrarla en los dos móviles.
- Una sala admite dos jugadores. Identificadores aleatorios de sesión y ronda. Crear una ronda nueva con cada revancha. No aceptar mensajes antiguos ni permitir sustituir a un participante en mitad de la partida. El creador de la sala y el propietario de un grupo Wi-Fi Direct pueden ser personas distintas.

## Protocolo v1

Separar el transporte de la lógica. Usar un canal bidireccional de bytes con lectura y escritura cancelables. Para cada trama, longitud entera de cuatro bytes en orden de red y JSON UTF-8 de hasta 16 KiB. Rechazar tamaño cero, exceso, datos truncados y campos imposibles. No deserializar objetos arbitrarios. Una única cola acotada de escritura por canal. Las esperas de E/S quedan fuera del hilo principal.

| Mensajes | Comportamiento |
|---|---|
| HELLO, ACCEPT, REJECT | Negociar versión y roles. La identidad de jugador se vincula al canal admitido |
| OFFER, READY, START | Proponer el reto, confirmar la misma huella y lanzar una sola cuenta atrás. Cambiar la propuesta borra ambos listos |
| MOVE, ACK | Movimiento con ronda, jugador, secuencia desde 1, hueco 0–2, fila y columna 0–7. Confirmar el mayor prefijo aplicado por jugador |
| PING, PONG, RESUME | Detectar pérdida, intercambiar prefijos y recuperar acciones pendientes de la misma sesión |
| FINISH, RESULT, RESULT_ACK | Verificar fin de cada tablero, resolver el duelo y comparar el resultado canónico antes de presentarlo como confirmado |
| REMATCH, FORFEIT, LEAVE | Solicitar otra partida, registrar rendición expresa o cerrar la sala fuera de la partida |

Guardar el historial en memoria durante la sala. Una acción inválida local no genera MOVE. Los duplicados idénticos reciben ACK sin reaplicar. Una secuencia futura solicita el prefijo pendiente. Dos acciones distintas con el mismo número provocan pausa por discrepancia. Reproducir acciones por jugador, con independencia del orden entre jugadores. El cierre incluye ambos últimos números y las huellas de los historiales. Si falta confirmación mostrar resultado pendiente o interrupción, sin adjudicar por silencio.

En primer plano emitir latido cada 3 s cuando no hay tráfico. Tras 10 s sin recibir nada, error de canal o pausa explícita por pasar a segundo plano, suspender entradas y dar 30 s de recuperación. Al volver usar el mismo canal o revalidar al mismo participante, reenviar desde el último ACK y comparar estados reconstruidos antes de continuar. Tratar relojes con tiempo monotónico local. Si el proceso muere o la recuperación falla, cancelar sin victoria. Los límites son configurables y se prueban con reloj simulado. No mantener un servicio de descubrimiento permanente.

## Conexiones y permisos

| Opción | Uso previsto | Implementación propuesta |
|---|---|---|
| WiFi compartida | Dos móviles conectados al mismo router, incluso sin salida a Internet | NSD/DNS-SD y TCP con puerto dinámico. Permitir IP y puerto locales si falla el descubrimiento |
| Bluetooth clásico | Dos móviles previamente vinculados en los ajustes de Android | RFCOMM seguro, UUID de aplicación compartido, sin escaneo ni publicidad propia |
| Wi-Fi Direct | Dos dispositivos compatibles cerca, sin router | WifiP2pManager y TCP. El propietario del grupo escucha en un puerto de aplicación documentado y el cliente usa groupOwnerAddress |

- Abrir conexiones únicamente al entrar en Duelo. Los otros modos funcionan con permisos denegados y radios apagadas. Bluetooth y Wi-Fi Direct son capacidades opcionales. No incluir backend, analítica, cuentas ni emparejamiento global.
- En WiFi compartida comprobar la red local y evitar la salida por datos móviles. El permiso de sockets INTERNET no implica dependencia de Internet. Comprobar ACCESS_LOCAL_NETWORK para Android 17 y target 37 o superior al usar acceso amplio a LAN. Verificar los requisitos concretos de cada operación y SDK en la documentación oficial. Una red de invitados puede aislar a los clientes. La IP manual no salva ese aislamiento.
- En Bluetooth pedir BLUETOOTH_CONNECT desde API 31 cuando corresponda y declarar permisos heredados acotados hasta API 30. El camino de dispositivos ya vinculados evita descubrir equipos nuevos. No llamar a APIs de escaneo o cancelación de escaneo sin sus permisos.
- Para Wi-Fi Direct comprobar compatibilidad, permisos de red y WiFi, NEARBY_WIFI_DEVICES en Android 13+ con target aplicable y ACCESS_FINE_LOCATION en versiones anteriores cuando proceda. Aplicar neverForLocation únicamente si es veraz. Contemplar los requisitos de ubicación del sistema para descubrir pares. No suponer que el permiso de una modalidad cubre las otras.
- Proteger los canales IP con TLS mediante bibliotecas mantenidas. Para el primer encuentro usar una verificación de identidad entre ambos dispositivos respaldada por una biblioteca o un mecanismo estándar de vinculación. Una opción es verificar en persona las huellas completas de ambos certificados antes de enviar datos de juego y fijarlas para la sala. No desactivar validación global ni usar el nombre de la sala como autenticación. RFCOMM debe usar el vínculo seguro del sistema. No publicar nombres personales, tokens, direcciones permanentes ni soluciones en anuncios o logs.

## Referencias oficiales para implementar

- [Descubrimiento NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd) y [acceso a la red local](https://developer.android.com/privacy-and-security/local-network-permission).
- [Bluetooth y permisos](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions) y [conexiones RFCOMM](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices).
- [Wi-Fi Direct](https://developer.android.com/develop/connectivity/wifi/wifip2p).

## Matriz mínima de prueba manual

Repetir con LAN, Bluetooth y Wi-Fi Direct. Anotar los dos modelos, versiones Android, versión de app, roles, contexto de red, pasos, resultados en A y B y limitaciones. Para cada fila usar «pasa», «falla» o «pendiente». Un simulador no acredita conectividad física.

| Prueba | Preparación | Resultado esperado |
|---|---|---|
| Duelo básico | L01, A usa el par y B el cuadro en G1 | 14–16 y gana B en ambas pantallas |
| Empate | Ambos usan el par de L01 en G1 | 14–14 y empate |
| Cambio de anfitrión | Invertir roles de la primera prueba sin cambiar piezas | Vuelve a ganar el jugador del cuadro |
| Nivel combinado | L17, repetir la ruta de pruebas en ambos a ritmos distintos | Mismos objetivos y empate final |
| Recuperación | Cortar después de un MOVE y recuperar antes del límite | No se duplica la jugada |
| Corte prolongado | Agotar plazo de recuperación | Sin victoria automática |
| Incompatibilidad | Catálogo de pruebas distinto o protocolo anterior | Se informa antes de empezar |
| Contenido diario | Fechas locales diferentes y medianoche | Ambos usan la propuesta fijada |
| Aislamiento | Denegar permisos, cancelar sala, abrir Libre y Aventura | El juego individual funciona |
| Ciclo de vida | Rotar, volver de segundo plano, revancha y salida | Sin segunda sala, mensajes antiguos ni listeners activos |
