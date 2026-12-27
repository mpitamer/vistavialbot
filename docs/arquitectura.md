# Arquitectura

> ¿Acabas de llegar? Empieza por la [guía de incorporación](incorporacion.md): recorrido de una consulta, hilos,
> fuentes de datos, glosario y pruebas.

Vista Vial sigue una arquitectura **hexagonal** (puertos y adaptadores): la lógica de negocio no sabe nada de
Telegram, de la DGT ni de SQLite, de modo que cualquiera de ellos puede sustituirse sin tocar el resto.

```mermaid
flowchart LR
    subgraph Adaptadores de entrada
        LP[LongPollingSource<br/>getUpdates]
    end
    subgraph Telegram
        BC[BotController<br/>recepción y reparto]
        SC[Screens<br/>pantallas por menú]
        V[Views + Texts<br/>formato e idiomas]
        M[Messenger<br/>envío y edición]
        AS[AlertScheduler<br/>alertas y avisos]
    end
    subgraph Núcleo
        D[domain<br/>Camera, Incident, Direction…]
        A[application<br/>CameraCatalog, GeoGrid,<br/>Corridor, MotionGuard]
    end
    subgraph Adaptadores de salida
        TF[TrafficFeeds<br/>DGT + Cataluña + País Vasco]
        IC[ImageCache]
        DB[SqliteUserRepository]
        TC[TelegramClient]
    end
    LP --> BC --> SC
    SC --> V
    SC --> M --> TC
    AS --> BC
    SC --> A --> D
    SC -. TrafficSource .-> TF
    SC -. ImageProvider .-> IC
    SC -. UserRepository .-> DB
```

## Paquetes

| Paquete | Responsabilidad |
| --- | --- |
| `domain` | Modelo inmutable: `Camera`, `Incident`, `Panel`, `Direction`, `IncidentType`, `RoadQuery`, `Region` (límites de Cataluña y el País Vasco), utilidades de carreteras. |
| `application` | Algoritmos sin dependencias externas: índice de cámaras por carretera y PK, rejilla espacial, corredor de ruta, detector de movimiento, semáforo y búsqueda de municipios (`Municipalities`, sobre la lista `municipios.tsv` incluida en el JAR). |
| `ports` | Interfaces entre capas: `TrafficSource`, `ImageProvider`, `UserRepository`, `MessageGateway`, `UpdateSource`. |
| `adapters.dgt` | Descarga periódica y lectura en streaming (StAX) de las publicaciones DATEX II 3.7 de la DGT y de las de Cataluña y el País Vasco (cámaras de sus organismos e incidencias en DATEX II 1.0), combinadas en un solo catálogo y un solo parte. |
| `adapters.cache` | Caché LRU de imágenes con caducidad, validación y conversión a JPEG. |
| `adapters.persistence` | SQLite con migraciones automáticas del esquema y copias de seguridad diarias (`DatabaseBackups`, con `VACUUM INTO`, sin detener el bot). |
| `adapters.telegram` | Cliente de la Bot API, long polling, teclados, textos y formato. `BotController` recibe las actualizaciones (carriles por usuario, límites de uso) y las dirige a las pantallas, repartidas en un grupo por parte del menú: `MenuScreens`, `CameraScreens`, `NearbyScreens` (cerca de mí y rutas), `IncidentScreens`, `AccidentScreens` (accidentes y su cámara más próxima), `FavoriteScreens` (favoritos y grupos), `AlertScreens`, `SettingsScreens` e `InlineSearch`. |
| `bootstrap` | Configuración y arranque. |

## Decisiones

- **Java 21 y un único JAR.** Hilos virtuales para atender a cada usuario en su propio «carril» (orden garantizado por
  usuario, paralelismo entre usuarios) sin agotar hilos del sistema. `UserLanes` crea el carril solo mientras el
  usuario tiene algo pendiente.
- **Prioridad de las respuestas.** `SendLimiter` reparte los envíos para no superar el límite global de Telegram: las
  respuestas a los usuarios reservan turno por orden de llegada (aunque el cubo de fichas quede en deuda) y los envíos
  en segundo plano (alertas y avisos, marcados con `SendLimiter.background`) solo salen con las fichas que sobran. Así,
  un pico de alertas no retrasa a quien está usando el bot. Además, una alerta espera su turno de entrega (como mucho
  16 a la vez) antes de entrar en el carril de su usuario, para no dejar detrás lo que este pida mientras tanto. La
  prueba de carga `LoadIT` lo mide con 5.000 usuarios.
- **Una incidencia, dos fuentes.** La DGT republica algunas incidencias de Cataluña y el País Vasco. El parte muestra
  una sola copia (la de la DGT), pero conserva la autonómica y la equivalencia entre ambas: si el parte de la DGT se
  queda sin actualizar, los avisos usan la copia autonómica, y lo ya avisado con un identificador no se repite con el
  otro.
- **Incidencias autonómicas con respaldo.** Se leen de su organismo (`LiveIncidents`) y, si falla o sus datos no están
  al día, de la copia de la DGT (`RegionalIncidents`), que en diciembre de 2026 estuvo días congelada sin dar error. Un
  documento de más de 2 horas no se acepta; la página vasca no indica su fecha y se rechaza si pasa 24 horas sin
  novedades. No se usa la API de Open Data Euskadi porque no dice qué incidencias han terminado. Los datos vascos se
  extraen del código de esa página: si la rediseñan, habrá que adaptar `LiveIncidents.basque`.
- **Sin framework de Telegram.** La Bot API es HTTP + JSON; un cliente propio de unas 200 líneas sobre el `HttpClient`
  del JDK da control total sobre los tiempos de espera, el error 429 (`retry_after`) y la subida de imágenes, y evita
  dependencias que cambian de versión con frecuencia.
- **Lectura en streaming y comprimida.** Las publicaciones de la DGT ocupan varios megabytes; se piden en gzip (unas 30
  veces menos datos) y StAX las procesa en una pasada con memoria constante, descomprimiendo a la vez. Cada tramo de una `situation` (mismo sentido y PK solapados o casi contiguos) es una incidencia
  con su propia ubicación e identidad estable.
- **Datos externos no fiables.** Se limpian y se limitan donde entran (`DatexReader`, `RegionalParsers`,
  `HttpFetcher`): textos sin enlaces (`ExternalText`), imágenes solo de servidores conocidos (`TrustedHosts`), tamaño
  máximo tras descomprimir y nombres que caben en los botones. Para añadir una fuente con imágenes en otro servidor
  hay que incluirlo en `TrustedHosts`; si no, sus cámaras se descartan y consta en el registro.
- **Tolerancia a fallos.** Si una descarga falla se conservan los últimos datos válidos, el bot informa de su
  antigüedad y `/stats` muestra el error.
- **Imágenes subidas por el bot.** Se descargan, validan y suben a Telegram, en lugar de pasar la URL: así se detectan
  imágenes vacías o caducadas y se evita que Telegram reciba errores de los servidores de origen. La excepción es el
  modo inline, en el que Telegram solo admite una dirección: se le pasa la de la cámara con una versión que cambia
  cada 2 minutos, para que no reutilice una copia antigua.
- **Textos externos.** Todo texto visible está en `messages_*.properties`; los botones llevan un prefijo de versión
  para reconocer los de mensajes antiguos.

## Paso a webhook o serverless

1. Implementar `UpdateSource` con un endpoint HTTP que valide la cabecera `X-Telegram-Bot-Api-Secret-Token` y entregue
   cada actualización a `BotController.enqueue` (o `handle`, en un entorno sin estado).
2. Sustituir SQLite por una base de datos gestionada implementando `UserRepository`.
3. Llevar el estado efímero de conversación (`Session`) y de movimiento (`MotionGuard`) a un almacén
   compartido (Redis, DynamoDB…).
4. Ejecutar `TrafficFeeds` como tarea programada que publique los catálogos en un almacenamiento común, y
   `AlertScheduler.tick` desde un programador externo cada minuto.

El `Dockerfile` incluido ya permite ejecutar la versión actual en cualquier servidor con Docker.
