# Guía de incorporación

Para quien llega al proyecto y quiere entender qué hace cada pieza antes de tocarla. Complementa
[arquitectura.md](arquitectura.md), que explica las capas y las decisiones de diseño, y
[CONTRIBUTING.md](../CONTRIBUTING.md), que fija las normas de estilo y de documentación.

## En cinco minutos

- El bot no tiene servidor web. `LongPollingSource` pide a Telegram las novedades (`getUpdates`, espera de 30 s) y
  las entrega a `BotController`.
- Los datos de tráfico no se guardan en disco. `TrafficFeeds` los descarga periódicamente y los publica en memoria
  como objetos inmutables (`CameraCatalog`, `IncidentIndex`), que se sustituyen enteros cuando llega una versión nueva.
- En SQLite solo se guarda lo que es del usuario: preferencias, favoritos, grupos, alertas y qué avisos se le han
  enviado. Lo gestiona `SqliteUserRepository`.
- Cada pantalla del bot es un método de un grupo de pantallas (`CameraScreens`, `NearbyScreens`…). Recibe un `Ctx`
  (usuario, preferencias, sesión, textos, destino del mensaje) y responde con `Messenger`.
- Las imágenes las descarga el bot (`ImageCache`) y las sube a Telegram. La excepción es el modo inline, en el que
  Telegram las descarga por su cuenta a partir de una dirección (véase `InlineSearch#versionedUrl`).

## Recorrido de una consulta: «A-4 km 26»

1. **Recepción.** `LongPollingSource#run` recibe la actualización y llama a `BotController#enqueue`. Ahí se registra
   la ubicación en directo, si la hay, para el modo acompañante. También se limita cuántas acciones puede tener
   pendientes cada usuario y la tarea se pasa a su carril (`UserLanes`).
2. **Reparto.** En el carril, `BotController#handle` distingue el tipo de actualización: mensaje, botón
   (`callback_query`) o consulta inline. Para un mensaje, `#message` comprueba el límite por minuto y crea el `Ctx`.
3. **Interpretación.** Como no es un comando, `#input` mira primero si había una pregunta pendiente en la `Session`
   (por ejemplo, «escribe el nombre del favorito»). Si no la había, `#search` interpreta el texto con
   `RoadQuery.parse`: carretera, PK y sentido opcional.
4. **Búsqueda.** `CameraScreens#searchPk` pide a `CameraCatalog#closestByPk` las cámaras más próximas a ese PK en el
   sentido preferido del usuario y, si no hay, en ambos. Si varias empatan, deja elegir.
5. **Imagen.** `CameraScreens#showCamera` pide la foto a `ImageCache#image`. Si la tiene de hace menos de 10 s, la
   reutiliza y responde al momento. Si no, pregunta al servidor si ha cambiado (`If-Modified-Since`) y solo la
   descarga si es nueva. Mientras tanto, el indicador «enviando foto…» viaja en paralelo
   (`Messenger#typingWhile`); la foto no se envía hasta que Telegram lo ha recibido, para que nunca llegue después.
   En un álbum, las imágenes se descargan de 5 en 5 a la vez (`CameraScreens#fetchAll`).
6. **Pie de foto.** `Views#caption` compone el texto: sentido, hora de la imagen, incidencias a menos de 5 km
   (`TrafficSource#incidentsAround`) y su antigüedad.
7. **Envío.** `Messenger#photo` edita el mensaje anterior o envía uno nuevo. `SendLimiter` reparte el límite global
   de envíos de Telegram y `TelegramClient#call` hace la petición. Si Telegram ya tiene esa misma imagen, se reenvía
   por su `file_id` sin volver a subirla.

La pantalla de accidentes (`AccidentScreens`) reutiliza estas piezas: elige la cámara más próxima a cada accidente
con `AccidentScreens#camerasFor` y la muestra con la ficha del accidente en el pie (`Views#accidentCaption`).

Los botones siguen el mismo camino. `BotController#callback` traduce la acción del botón (`cam:ID`, `rng:A-4:0`…) y
`#action` la ofrece a cada grupo de pantallas (`ScreenGroup#action`) hasta que una la reconoce por su prefijo. La tabla
de acciones está en el Javadoc de `BotController`.

## Hilos y tareas periódicas

Todos son hilos virtuales salvo el de cierre. Si algo se queda bloqueado, estos nombres aparecen en un volcado de
hilos (`jcmd <pid> Thread.dump_to_file`).

| Hilo | Quién lo crea | Qué hace | Frecuencia |
| --- | --- | --- | --- |
| `main` | `Main` | Long polling con Telegram | Continuo (esperas de 30 s) |
| `lane-N` | `UserLanes` | Acciones de un usuario, de una en una y en orden | Mientras el usuario tiene algo pendiente |
| `feed-N` | `TrafficFeeds` | Descarga e interpretación de cada fuente | Según la fuente (tabla siguiente) |
| `alerts` | `AlertScheduler` | Alertas programadas y avisos de cortes y accidentes | Cada 15 s |
| `typing` | `Messenger` | Envía el indicador «enviando foto…» mientras se descarga la imagen | Por cada foto o álbum que no está en caché |
| (sin nombre) | `CameraScreens#fetchAll` | Descarga en paralelo las imágenes de un álbum (5 a la vez) | Por cada álbum |
| `delivery-wait` | `AlertScheduler` | Espera un turno de entrega libre (como mucho 16 entregas a la vez) | Solo si están todos ocupados |
| `housekeeping` | `BotController` | Libera sesiones inactivas y contadores | Cada 10 min |
| `backups` | `DatabaseBackups` | Copia de seguridad diaria de la base de datos | Comprueba cada hora |

## Fuentes de datos

| Fuente (`/stats`) | Contenido | Intervalo | Tamaño aproximado |
| --- | --- | --- | --- |
| `cameras` | Catálogo de cámaras de la DGT | 3 h | 3,8 MB (97 KB comprimido) |
| `incidents` | Parte de incidencias de la DGT | 3 min | 4,2 MB (144 KB comprimido) |
| `panel.locations` | Ubicación de los paneles de mensaje variable | 3 h | 4,6 MB (110 KB comprimido) |
| `panels` | Mensajes activos de los paneles | 3 min | 5 MB (96 KB comprimido) |
| `sct`, `sct.incidents` | Cámaras e incidencias de Cataluña | 3 h / 3 min | 21 KB / 1,1 MB (35 KB comprimido) |
| `euskadi`, `euskadi.incidents` | Cámaras e incidencias del País Vasco | 3 h / 3 min | Paginado / 0,6 MB (21 KB comprimido) |
| `vitoria` | Cámaras municipales de Vitoria-Gasteiz (desactivada por defecto) | 3 h | Pequeño |

`HttpFetcher#get` pide las publicaciones comprimidas (gzip). Las de la DGT y las incidencias autonómicas lo admiten y
ocupan unas 30 veces menos. Los intervalos se pueden cambiar con `<fuente>.refresh.seconds`; el mínimo es 60 s.

## Glosario

| Término | Significado |
| --- | --- |
| **PK** | Punto kilométrico: la posición a lo largo de una carretera. Las cámaras urbanas y algunas autonómicas no tienen (`Camera#hasPk`). |
| **Sentido creciente / decreciente** | Hacia PK mayores o menores (`Direction.UP` / `DOWN`). No es un punto cardinal. |
| **DATEX II** | Formato europeo de intercambio de datos de tráfico. La DGT publica la versión 3.7 y los organismos autonómicos la 1.0. Lo lee `DatexReader`. |
| **NAP** | Punto de Acceso Nacional de la DGT (`nap.dgt.es`), desde donde se descargan todas las publicaciones. |
| **Situation / record** | En DATEX II, una situación agrupa uno o varios registros. El bot convierte cada tramo en una `Incident`. |
| **Parte** | El conjunto de incidencias vigentes de todas las fuentes (`IncidentIndex`). |
| **Carril** | La cola de acciones de un usuario (`UserLanes`): orden garantizado por usuario y paralelismo entre usuarios. |
| **Alerta** | Resumen programado por el usuario a una hora y unos días (`Alarm`). |
| **Aviso** | Notificación automática de un corte o accidente grave en los favoritos (`AlertScheduler#warnUser`). |
| **Modo acompañante** | Si el usuario comparte una ubicación en directo que se mueve, el bot no muestra imágenes hasta que confirme que no conduce (`MotionGuard`). |
| **`file_id`** | Identificador que Telegram asigna a una imagen ya subida; permite reenviarla sin volver a subirla (`Messenger`). |
| **Prefijo de versión** | Las acciones de los botones empiezan por `Keyboard.VERSION`; al cambiarlo, los botones de mensajes antiguos llevan al menú en lugar de hacer algo inesperado. |

## Pruebas

| Prueba | Qué cubre | Cómo se ejecuta |
| --- | --- | --- |
| `BotControllerTest`, `AlertSchedulerTest`, `ConcurrencyTest` | Flujos completos del bot con Telegram y fuentes simulados | `mvn verify` |
| `DgtParsersTest`, `RegionalSourcesTest` | Lectura de las publicaciones, con muestras reales en `src/test/resources/datex` | `mvn verify` |
| `SqliteUserRepositoryTest`, `DatabaseBackupsTest` | Base de datos, migraciones y copias, con ficheros temporales | `mvn verify` |
| `LiveDgtIT` | Descarga las fuentes reales y comprueba que se interpretan (necesita Internet, unos 4 min) | `mvn test -Dtest=LiveDgtIT -Dsurefire.failIfNoSpecifiedTests=false` |
| `LoadIT` | 5.000 usuarios simulados: tiempos de respuesta con alertas masivas | `mvn test -Dtest=LoadIT -Dsurefire.failIfNoSpecifiedTests=false` |

Piezas para escribir pruebas nuevas:

- `FakeTraffic` es una fuente de tráfico e imágenes en memoria.
- `RecordingGateway` hace de Telegram: guarda cada llamada para comprobar qué pantalla se mostró.
- `TestData` crea cámaras e incidencias de ejemplo.
- `BotControllerTest` tiene utilidades para simular a un usuario (`send`, `press`, `pressLabel`, `screen`).

## Errores habituales

- **Mostrar un texto sin escaparlo.** Los mensajes usan HTML de Telegram: todo texto que venga de una fuente o del
  usuario pasa por `Views#html`.
- **Añadir un texto solo en español.** `ViewsTest#bothLanguagesDefineTheSameKeys` exige las mismas claves en `messages_es.properties` y
  `messages_en.properties`.
- **Bloquear un carril.** Una descarga lenta dentro de una pantalla solo retrasa a ese usuario. Aun así, las acciones
  que descargan varias imágenes confirman antes el botón (`Ctx#ackNow`) para que Telegram no muestre un error.
- **Modificar los datos publicados.** `CameraCatalog`, `IncidentIndex` y las listas que devuelve `TrafficSource` son
  inmutables y compartidos entre hilos. Para cambiarlos se construye uno nuevo.
- **Acciones de botón de más de 64 bytes.** Telegram las rechaza. `Keyboard` lo comprueba al crear el botón; conviene
  usar identificadores cortos.
