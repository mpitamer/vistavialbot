# Cómo contribuir

¡Gracias por tu interés! Algunas pautas para que los cambios se integren sin fricción.

## Entorno

- JDK 21 o superior y Maven 3.9 o superior.
- `mvn verify` compila, ejecuta las pruebas y genera `vistavialbot.jar`.
- Prueba de integración con los datos reales de la DGT (necesita Internet, unos 4 minutos):

  ```sh
  mvn test -Dtest=LiveDgtIT -Dsurefire.failIfNoSpecifiedTests=false
  ```

## Estilo

- Código y comentarios en español; nombres de clases y métodos en inglés.
- Sangría de 4 espacios y líneas de 120 caracteres como máximo (ver `.editorconfig`).
- Cada fichero Java empieza con la cabecera de licencia (`SPDX-License-Identifier: MIT`) y cada paquete tiene su
  `package-info.java`.
- Javadoc en todas las clases, registros, constructores, métodos, campos y constantes, también los privados: qué hace,
  `@param`, `@return` y `@throws` completos y, sobre todo, **por qué** se hace así cuando no es evidente (límites de
  Telegram, peculiaridades de cada fuente, decisiones de concurrencia). Los campos de dominio llevan sus unidades
  (km, segundos Unix, hora de Madrid).
- La comprobación de la documentación está configurada en el `pom.xml` y la ejecuta la integración continua; debe
  terminar sin errores ni avisos:

  ```sh
  mvn clean javadoc:javadoc
  ```

  (`clean` evita que Maven se salte la comprobación por considerar la documentación al día.)

## Textos de la interfaz

- Todo texto visible va en `src/main/resources/messages_es.properties` **y** `messages_en.properties`. Una prueba
  comprueba que ambos ficheros tienen las mismas claves y HTML válido.
- Pautas de accesibilidad: cada icono acompaña a un texto, el color nunca es la única señal, lo importante va primero
  y los mensajes usan frases cortas. Comprueba también el modo de lectura simplificada (sin emojis).

## Arquitectura

Si acabas de llegar, empieza por la [guía de incorporación](docs/incorporacion.md) y después consulta
[docs/arquitectura.md](docs/arquitectura.md). La regla principal: `domain` y `application` no dependen de
Telegram, de la DGT ni de SQLite.

Por dónde empezar, según el cambio:

| Quiero… | Mira primero |
|---|---|
| Añadir o cambiar una pantalla o un botón | `adapters/telegram/*Screens.java`, `BotController#action` (tabla de acciones en el Javadoc de la clase) y `messages_*.properties` |
| Añadir una fuente de datos autonómica | `adapters/dgt/TrafficFeeds#start` (programación de cada fuente), `RegionalParsers` (cámaras), `LiveIncidents` y `RegionalIncidents` (incidencias) |
| Cambiar cómo se guardan los datos | `ports/UserRepository` y `adapters/persistence/SqliteUserRepository` (migraciones por versión de esquema) |
| Cambiar alertas o avisos | `adapters/telegram/AlertScheduler` (turnos de entrega, claves de envío) y `AlertScreens` |
| Ajustar límites de envío o concurrencia | `adapters/telegram/SendLimiter` y `UserLanes` |

Cada paquete tiene un `package-info.java` con su responsabilidad y sus dependencias permitidas.

## Commits y pull requests

- Título del commit breve, en presente y en español («Añade avisos de cadenas en puertos»).
- Cuerpo con tres partes: **por qué** hacía falta, **qué** cambia y **cómo se comprobó** (pruebas añadidas, `mvn verify`,
  prueba en vivo…).
- Commits pequeños: cada uno compila y pasa las pruebas por sí solo.
- Un pull request por cambio lógico, con pruebas cuando corresponda.
