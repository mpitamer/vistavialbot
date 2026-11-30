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
- Javadoc en todas las clases, métodos y constantes, también los privados: qué hace, sus parámetros si no son
  evidentes y, sobre todo, **por qué** se hace así. `mvn javadoc:javadoc -Dshow=private -Ddoclint=all` debe terminar
  sin errores ni avisos.

## Textos de la interfaz

- Todo texto visible va en `src/main/resources/messages_es.properties` **y** `messages_en.properties`. Una prueba
  comprueba que ambos ficheros tienen las mismas claves y HTML válido.
- Pautas de accesibilidad: cada icono acompaña a un texto, el color nunca es la única señal, lo importante va primero
  y los mensajes usan frases cortas. Comprueba también el modo de lectura simplificada (sin emojis).

## Arquitectura

Consulta [docs/arquitectura.md](docs/arquitectura.md). La regla principal: `domain` y `application` no dependen de
Telegram, de la DGT ni de SQLite.

## Commits y pull requests

- Mensajes de commit en imperativo y breves («Añade avisos de cadenas en puertos»).
- Un pull request por cambio lógico, con pruebas cuando corresponda.
