# Guía de trabajo para la IA

Implementa una sola tarea por sesión. Empieza por T01 y utiliza el orden de docs/PLAN.md salvo indicación distinta. Los IDs Txx son estables. El número de GitHub puede ser distinto.

## Al empezar

1. Lee la issue indicada, este archivo, docs/REGLAS.md, docs/ARQUITECTURA.md y solo la ficha correspondiente en docs/tareas. Revisa cambios posteriores en la issue antes de aplicar la ficha inicial.
2. Inspecciona la rama base, el estado del árbol y las pruebas relacionadas. Comprueba que las dependencias están integradas en el código. Si falta alguna, identifica qué falta. Respeta cambios ajenos.
3. Enuncia en tres líneas el resultado observable, los archivos previstos y el riesgo principal. Sigue con la implementación. Una rama y una PR por tarea si trabajas con GitHub y tienes autorización. Usa un nombre como feat/t04-colocacion.

## Al implementar

- Código y nombres de API en inglés. Conversación, documentación, textos de la aplicación e informes en español. Usa UTF-8.
- Escribe primero una prueba de comportamiento o regresión cuando corresponda. Usa datos reproducibles. No cambies las reglas para que un test pase.
- Respeta los límites entre el motor y Android. Para T29–T40 lee docs/DUELOS.md. Solo Duelo puede usar conectividad local. Evita servicios externos, SDK publicitarios, telemetría y cambios de alcance. Usa solo recursos originales o con permiso documentado.
- No ocultes errores con tests desactivados. Si falta el SDK, sigue con lo que puedas verificar y señala el bloqueo exacto. No afirmes que una comprobación pasó sin ejecutarla.

## Al terminar

Ejecuta los comandos de la ficha y las regresiones afectadas. Revisa el diff, los ficheros sin seguimiento y los criterios uno por uno. Actualiza la documentación de uso si cambia un comando. Para cambios de UI incluye un recorrido manual reproducible. No publiques, hagas merge o cierres issues sin autorización. No empieces otra tarea en la misma sesión.

Entrega un resumen que pueda leer el siguiente agente sin el chat anterior.

- ID, resultado y archivos clave.
- Criterios cumplidos y pendientes con evidencia.
- Comandos exactos, resultado y entorno. Distingue fallo y prueba no ejecutada.
- Cómo probarlo en el móvil, si procede.
- Riesgos, bloqueos y próxima tarea desbloqueada.
