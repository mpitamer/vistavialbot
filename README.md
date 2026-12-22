# 🚦 Vista Vial

**Bot de Telegram para consultar las cámaras de tráfico y las incidencias de toda España, casi en tiempo real.**

[![CI](https://github.com/mpitamer/vistavialbot/actions/workflows/ci.yml/badge.svg)](https://github.com/mpitamer/vistavialbot/actions/workflows/ci.yml)
[![Versión](https://img.shields.io/github/v/release/mpitamer/vistavialbot?label=versi%C3%B3n)](https://github.com/mpitamer/vistavialbot/releases/latest)
![Java](https://img.shields.io/badge/Java-21%2B-ED8B00?logo=openjdk&logoColor=white)
![Telegram](https://img.shields.io/badge/Telegram-Bot_API-26A5E4?logo=telegram&logoColor=white)
[![Licencia: MIT](https://img.shields.io/badge/licencia-MIT-green)](LICENSE)

Vista Vial muestra la imagen de cualquiera de las casi 2.000 cámaras de la DGT por carretera, punto kilométrico y
sentido, además de las de Cataluña y el País Vasco, resume las incidencias activas (cortes, obras, accidentes, meteorología, puertos de montaña) y te dice qué hay
cerca de tu ubicación. Está pensado para consultarse **antes de salir o con el vehículo detenido**: si detecta que te
desplazas, pide confirmar que viajas como acompañante (sin conducir) antes de enviar imágenes.

> [!IMPORTANT]
> 🚗 No uses el móvil mientras conduces. Vista Vial es una herramienta de consulta previa.

## Funcionalidades

| | |
| --- | --- |
| 📷 **Cámaras** | Por tipo de vía → carretera → tramo de PK → sentido, o escribiendo `A-6 km 20`. Navegación al PK anterior y siguiente, sentido contrario, mapa y álbum de hasta 10 imágenes. |
| 📍 **Cerca de mí** | Envía tu ubicación (o cualquier punto del mapa) y recibe las cámaras más cercanas, el semáforo de la zona, las incidencias y los paneles de mensaje variable. |
| 🏘️ **Por municipio** | Escribe el nombre de cualquiera de los 8.132 municipios de España (`Getafe`, `/cerca Donostia`) y verás lo mismo que en «Cerca de mí» alrededor de él. Sin tildes, en cualquier lengua oficial y con solo el principio del nombre; si varios se llaman igual, eliges. |
| ⚠️ **Incidencias** | Por ubicación, provincia, carretera o en tus favoritos, con fichas claras: tipo, tramo, sentido, municipio, detalle, gravedad y horario. Los cortes largos se tienen en cuenta en todo su tramo, no solo en su inicio. |
| 💥 **Accidentes** | Los accidentes activos cerca de ti, en tus favoritos, en toda España o en una carretera, provincia o municipio, cada uno con la foto de la cámara más próxima y su distancia. |
| ❄️ **Puertos y cadenas** | Incidencias de vialidad invernal: nieve, hielo, cadenas. |
| ⭐ **Favoritos** | Guarda cámaras o tramos completos, cámbiales el nombre y ordénalos en grupos («Casa», «Trabajo»…) para ver de una vez todas las cámaras de un lugar. Desde «Cerca de mí» puedes guardar varias cámaras cercanas en un grupo, y desde la ficha de cualquier cámara, guardarla en el grupo que elijas. Dentro de un grupo puedes borrar una cámara concreta o eliminar el grupo entero con sus cámaras. |
| 🔔 **Mi trayecto** | Alertas programadas («de lunes a viernes a las 07:40») con las cámaras e incidencias de tus favoritos. |
| 🚨 **Avisos** | Notificación automática de nuevos cortes y accidentes en tus favoritos, y de los que empeoran. |
| 🛣️ **Ruta** | Cámaras e incidencias entre dos puntos elegidos en el mapa. |
| 🔗 **Modo inline** | Comparte una cámara en cualquier chat: `@vistavialbot A-6 km 20`. |
| 🗺️ **Toda España** | Cataluña y el País Vasco, donde la DGT no gestiona el tráfico, se cubren con los datos de sus organismos: cámaras e incidencias del Servei Català de Trànsit, del Gobierno Vasco y de la Diputación Foral de Bizkaia. Lo que allí funciona distinto (cámaras sin sentido, incidencias sin gravedad, sin paneles) se explica en un aviso al consultar esas zonas. |
| ⚙️ **Ajustes** | Radio de búsqueda, número de cámaras, sentido preferido, avisos, idioma (español / inglés) y lectura sin emojis. Cada opción muestra su valor y explica para qué sirve. |

### Accesibilidad

- Cada icono va acompañado de texto, y el color nunca es la única señal: el semáforo dice «🟠 Retenciones», no solo 🟠.
- **Lectura sin emojis**: quita los emojis de mensajes y botones para que los lectores de pantalla lean solo el texto.
  La opción elegida se marca con «✓» y el sentido de cada cámara se escribe con palabras.
- Los textos en mayúsculas de las fuentes («LAS PALMAS», «VELOCIDAD CONTROLADA POR RADAR») se muestran en formato de
  frase, más fácil de leer y de pronunciar para un sintetizador de voz.
- Mensajes cortos, con lo importante primero, y **siempre** un botón para volver atrás o al menú, también tras un
  álbum, un mapa o una petición de ubicación (una prueba automática lo comprueba en cada pantalla).
- Notificaciones breves al pulsar un botón, para confirmar cada acción sin cambiar de pantalla.
- Botones que no se recortan en pantallas estrechas: si una fila no cabe, el bot la reparte en más filas.

### Modo acompañante

Si compartes tu **ubicación en tiempo real** y el bot calcula que te desplazas a más de 10 km/h, antes de enviar
imágenes te pide confirmar que viajas como **acompañante** y no conduces. Tras confirmarlo recibes exactamente lo que
habías pedido, y las fotos lo indican («👥 Modo acompañante»). La confirmación dura mientras compartas esa ubicación en
tiempo real; si empiezas a compartir otra, se vuelve a pedir. Una ubicación normal (no en tiempo real) no permite
calcular la velocidad, así que no activa esta comprobación.

## Puesta en marcha

### Requisitos

- [Java 21 o superior](https://adoptium.net/) (`java -version`).
- Un bot creado con [@BotFather](https://t.me/BotFather) y su token.

### 1. Descargar

Clona el repositorio (o descárgalo con **Code → Download ZIP**) y añade `vistavialbot.jar`, que puedes descargar de
la [última versión](https://github.com/mpitamer/vistavialbot/releases/latest) o compilar (ver más abajo). El `.jar`
va en la raíz del proyecto, al lado de `run.bat` y `run.sh`.

```sh
git clone https://github.com/mpitamer/vistavialbot.git
```

### 2. Configurar el token

```sh
cp config/application.properties.example config/application.properties
```

Edita `config/application.properties` y rellena `TELEGRAM_BOT_TOKEN=`. También puedes definir la variable de entorno
`TELEGRAM_BOT_TOKEN`, que tiene prioridad. El resto de opciones están comentadas en el propio fichero.

### 3. Arrancar

| Sistema | Comando |
| --- | --- |
| Windows | Doble clic en `run.bat` |
| Linux / macOS | `./run.sh` |
| Cualquiera | `java -jar vistavialbot.jar` |

La consola mostrará `Conectado a Telegram como @tu_bot` y, en un par de segundos, el número de cámaras e incidencias
descargadas. Abre el chat del bot y envía `/start`. Para detenerlo, cierra la ventana o pulsa `Ctrl+C`.

Los registros se guardan en `logs/vistavialbot.log` (rotación diaria; se conservan 14 días, con un máximo de 10 MB
por fichero y 200 MB en total) y los datos de los usuarios en `data/vistavial.db`. La variable de entorno `LOG_DIR`
cambia la carpeta de los registros, y `LOG_LEVEL=DEBUG` da más detalle.

### Funcionamiento permanente en Windows 10/11

Para que el bot funcione siempre, sin ventana abierta y aunque nadie inicie sesión, abre PowerShell **como
administrador** en la carpeta del bot y ejecuta:

```powershell
powershell -ExecutionPolicy Bypass -File windows\servicio.ps1 instalar
```

Se crea la tarea programada «Vista Vial», que arranca el bot al encender el equipo, lo vuelve a arrancar a los
30 segundos si se detiene y comprueba cada 5 minutos que sigue en marcha (por ejemplo, al salir de la suspensión).
Funciona con la cuenta del usuario actual y sin guardar su contraseña. Cierra antes cualquier ventana de `run.bat`:
Telegram no admite dos copias del mismo bot a la vez.

| Acción | Orden (en `windows\`) |
| --- | --- |
| Ver si está en marcha (no necesita administrador) | `servicio.ps1 estado` |
| Detenerlo (no vuelve a arrancar hasta `iniciar`) | `servicio.ps1 detener` |
| Reanudarlo | `servicio.ps1 iniciar` |
| Quitar la tarea y volver a `run.bat` | `servicio.ps1 desinstalar` |

Cada arranque y parada queda en `logs\vigilante.log`. Para actualizar el bot: `detener`, sustituir
`vistavialbot.jar` e `iniciar`. El equipo no debe suspenderse: en **Configuración › Sistema › Inicio/apagado y
batería › Suspender**, elige «Nunca» con el equipo enchufado (la instalación avisa si no es así).

### Copias de seguridad

El bot copia cada día la base de datos de usuarios en `data/backups/vistavial-AAAA-MM-DD.db`, sin detenerse, y
conserva las 14 más recientes (`backup.dir` y `backup.keep` en la configuración; `backup.keep=0` las desactiva). Si el
equipo está apagado a medianoche, la copia del día se hace al encenderlo. Para restaurar una: detén el bot, copia la
que quieras sobre `data/vistavial.db`, borra `data/vistavial.db-wal` y `data/vistavial.db-shm` si existen, y arráncalo.

### Registro de consultas

El bot anota cada consulta en `data/consultas.txt`, junto a la base de datos: fecha y hora, identificador de Telegram,
alias (@usuario) y lo que se pidió, en columnas que se leen con cualquier editor. Antes de cada escritura se
comprueba que el fichero sea accesible solo para el usuario del equipo que ejecuta el bot, y se corrige si hace
falta; si no se puede garantizar, no se anota nada y el bot sigue funcionando. `data/` no se sube al repositorio.
De quien no tiene permiso para usar el bot solo se anota «⛔ Sin permiso», sin su texto ni su ubicación. No se anotan las
búsquedas del modo inline (Telegram envía una por cada letra), las actualizaciones de la ubicación en directo ni los
cambios de página. Contiene datos personales de quienes usan el bot: guárdalo y bórralo con ese cuidado.

### Lista negra y lista blanca

Junto a la base de datos están `data/blacklist.txt` y `data/whitelist.txt`, con un identificador de Telegram por
línea (el número de la columna «Usuario» de `consultas.txt`); lo que va detrás de `#` es un comentario. El bot los
crea vacíos la primera vez, con un ejemplo comentado, y los vuelve a leer en cuanto cambian, sin reiniciarlo:

- **Lista negra:** quien figure en ella no puede usar el bot.
- **Lista blanca:** si tiene algún identificador, solo pueden usar el bot los que figuran en ella; vacía, el bot
  está abierto a todos.

Si la lista blanca tiene líneas pero ninguna es un identificador válido (por ejemplo, `@alias`), no entra nadie
hasta que se corrija: se escribió para restringir el bot, y el registro avisa de cada línea no válida.

La lista negra tiene prioridad, y las listas valen para todos, administradores (`admin.ids`) incluidos: si usas
la lista blanca, incluye tu propio identificador. El permiso se comprueba en cada mensaje y en cada botón, así que
retirarlo o darlo surte efecto en la siguiente acción del usuario, aunque ya estuviera usando el bot. Quien no tiene
permiso recibe el mensaje «⛔ No tienes permiso para usar este bot» y deja de recibir sus alertas y avisos; quien lo
tiene no nota nada.

### Compilar desde el código fuente

```sh
mvn clean verify
```

Genera `target/vistavialbot.jar` y una copia en la raíz del proyecto, lista para `run.bat` / `run.sh`.

## Comandos

| Comando | Acción |
| --- | --- |
| `/start` | Inicio y menú principal |
| `/camaras` | Cámaras por carretera y punto kilométrico |
| `/cerca` | Cámaras e incidencias cerca de ti (o de un municipio: `/cerca Getafe`) |
| `/incidencias` | Incidencias por zona o carretera |
| `/accidentes` | Accidentes y la cámara más próxima a cada uno (`/accidentes A-4`, `/accidentes Madrid`) |
| `/puertos` | Puertos de montaña y vialidad invernal |
| `/favoritos` | Tus cámaras y tramos guardados |
| `/alertas` | Alertas programadas de tu trayecto |
| `/ruta` | Cámaras entre dos puntos |
| `/ajustes` | Radio, sentido, avisos, idioma y accesibilidad |
| `/ayuda` | Cómo usar el bot |

Los usuarios indicados en `admin.chat.ids` disponen además de `/stats` (uso y estado de cada fuente),
`/recargar`, y `/pausar_avisos` y `/reanudar_avisos`, que detienen y reanudan los avisos de incidencias de todos los
usuarios (por ejemplo, si las fuentes publicaran información falsa; las alertas programadas siguen).

También puedes escribir directamente `A-6 km 20`, `ap7 300 decreciente`, `N-I 101,5`, solo `A-6` o un municipio
(`Getafe`). `/camaras`, `/incidencias` y `/accidentes` admiten lo mismo detrás (`/camaras A-6`, `/incidencias Madrid`), y
`/carreteras` es otro nombre de `/camaras`.

## Fuentes de datos

| Datos | Origen | Actualización |
| --- | --- | --- |
| Cámaras | [DGT · DATEX II 3.7](https://nap.dgt.es/dataset/camaras-dgt-datex2-v3-7) | cada 3 h |
| Incidencias | [DGT · DATEX II 3.7](https://nap.dgt.es/dataset/incidencias-dgt-datex2-v3-7) | cada 3 min |
| Paneles de mensaje variable | DGT · DATEX II 3.7 (ubicación y mensajes) | cada 3 min |
| Cámaras de Cataluña | [Servei Català de Trànsit](https://www.gencat.cat/transit/opendata/cameres.xml) (`sct.enabled`, activado) | cada 3 h |
| Incidencias de Cataluña | Servei Català de Trànsit, republicadas por la DGT en [DATEX II 1.0](https://nap.dgt.es/datex2/sct/SituationPublication/all/content.xml) (`sct.enabled`) | cada 3 min |
| Cámaras del País Vasco | [Open Data Euskadi](https://api.euskadi.eus/traffic/v1.0/cameras): Gobierno Vasco y Diputación Foral de Bizkaia (`euskadi.enabled`, activado) | cada 3 h |
| Incidencias del País Vasco | Gobierno Vasco, republicadas por la DGT en [DATEX II 1.0](https://nap.dgt.es/datex2/dt-gv/SituationPublication/all/content.xml) (`euskadi.enabled`) | cada 3 min |
| Cámaras de Vitoria-Gasteiz | Ayuntamiento de Vitoria-Gasteiz (`vitoria.enabled`, desactivado) | cada 3 h |
| Municipios | [Relación de municipios del INE](https://www.ine.es/daco/daco42/codmun/codmun_ind.htm) y, para su posición, habitantes y nombres en otras lenguas, [Wikidata](https://www.wikidata.org) (dominio público) | incluidos en el programa; se regeneran con `tools\municipios\descargar.ps1` |

Datos abiertos del [Punto de Acceso Nacional de Tráfico](https://nap.dgt.es), reutilizados conforme al
[aviso legal de la DGT](https://www.dgt.es/contenido/aviso-legal/). Los mensajes del bot indican siempre la fuente.

**Cobertura.** La DGT no gestiona el tráfico de Cataluña ni del País Vasco, que tienen sus propios organismos.
Allí el bot usa sus cámaras y sus incidencias, que se combinan con las de la DGT (sin repetir las que la DGT también
publica), y lo indica con un aviso cuando la zona consultada cae en esas comunidades. Diferencias con el resto de
España:

- **Cámaras sin sentido**: ninguna de las dos fuentes indica hacia qué sentido enfoca cada cámara, así que no se
  ofrece la del sentido contrario. En el País Vasco no hay cámaras urbanas de Bilbao ni de Vitoria-Gasteiz (sus
  servidores no ofrecen las imágenes), y algunas del Gobierno Vasco se actualizan solo cada media hora.
- **Incidencias sin gravedad**: el semáforo se basa solo en el tipo (corte, accidente, retención…). El Servei Català
  de Trànsit no indica el sentido de las que afectan a uno solo, y algunas incidencias se publican sin coordenadas:
  aparecen al consultar su carretera y, si hay una cámara a menos de 2 km de su PK, también en «Cerca de mí».
- **Sin paneles**: sus organismos no publican los mensajes de los paneles de mensaje variable.

## Imágenes siempre recientes

Las cámaras de la DGT toman una imagen cada 2 minutos, pero cada imagen tarda unos 5–7 minutos en estar disponible en
sus servidores, a través de una red de distribución (CDN). Por eso la imagen más reciente que se puede obtener suele
tener entre 4 y 9 minutos (a veces algo más); ese retraso es de la DGT. Vista Vial muestra siempre la última publicada
sin saturar esa infraestructura:

- Durante **10 segundos** una imagen se reutiliza sin preguntar al servidor. Así, si muchos usuarios piden la misma
  cámara a la vez, solo se hace una petición (`images.ttl.seconds` en la configuración).
- Pasado ese tiempo no se vuelve a descargar: se pregunta si ha cambiado (`If-Modified-Since`). Si no ha cambiado,
  la CDN responde «304», sin imagen y sin llegar a los servidores de la DGT; solo se descarga cuando hay una nueva.
- **🔄 Actualizar** siempre pregunta al servidor (como mucho una vez cada 3 s por cámara).
- Si el servidor falla un momento, se sigue mostrando la última imagen durante 10 minutos. El pie de foto indica
  siempre la hora real de la imagen y avisa si tiene más de 30 minutos.
- Nunca se retrocede: si la CDN entrega una copia anterior a la que ya se mostró, se sigue mostrando la más reciente.

## Muchos usuarios a la vez

- Cada usuario tiene su propio «carril» (un hilo virtual mientras tiene algo pendiente): sus acciones se procesan en
  orden y las de usuarios distintos en paralelo, sin que una descarga lenta de uno retrase a los demás.
- Cada imagen se sube a Telegram una sola vez: si otros usuarios piden la misma cámara y no ha cambiado, se reenvía
  por su `file_id`.
- Telegram admite unos 30 mensajes por segundo para todo el bot; Vista Vial envía como mucho 25 y **da prioridad a
  quien está usando el bot**: las alertas programadas y los avisos usan el ritmo que sobra, así que cientos de alertas
  a la misma hora no retrasan las respuestas. Cada usuario puede hacer hasta 30 acciones por minuto.
- Los avisos de incidencias se calculan para todos los suscritos con una consulta para sus favoritos y otra por
  usuario afectado, comparando cada favorito solo con las incidencias de su carretera.
- Las preferencias se guardan en memoria y las estadísticas se escriben en bloque; las sesiones inactivas se liberan.
- Las alertas de la misma hora se entregan en paralelo (16 a la vez) y no se pierden si el equipo estuvo ocupado unos
  minutos. Una alerta que espera turno no ocupa el carril de su usuario: lo que este pida mientras tanto no queda
  detrás.

Medido con la prueba de carga (`LoadIT`, en un PC normal, con 5.000 usuarios, 15.000 favoritos y un Telegram simulado
con la latencia de una red doméstica):

| Situación | Resultado |
| --- | --- |
| Quien usa el bot mientras salen 600 alertas a la vez | respuesta en 0,14 s (antes de la versión 1.7.0, hasta 1,5 min) |
| Quien consulta algo mientras se le envía su propia alerta | respuesta en 0,6 s (como mucho 1,2 s) |
| Recalcular los avisos de los 5.000 usuarios con cada parte nuevo | 0,7 s (antes, 2,4 s) |
| 600 alertas programadas a la misma hora | 100 s: el límite de Telegram (25 mensajes por segundo) |
| 300 personas escribiendo en el mismo segundo | mediana 6 s, la última 12 s: también el límite de Telegram |

El límite real para un PC doméstico es, por tanto, el de Telegram: unos 25 mensajes por segundo en total. Con uso
normal (cada persona hace unas pocas consultas al día, repartidas) eso da para muchos miles de usuarios; lo que se nota
son los picos de muchas alertas a la misma hora, que tardan más en llegar, no las respuestas.

## Arquitectura

Arquitectura hexagonal en Java 21 sin frameworks: el dominio y los casos de uso no dependen de Telegram, de la DGT ni
de SQLite. Todos los detalles, incluido cómo pasar a webhook o serverless, están en
[docs/arquitectura.md](docs/arquitectura.md).

Si vas a colaborar, la [guía de incorporación](docs/incorporacion.md) recorre una consulta de principio a fin y
explica los hilos, las fuentes de datos, el vocabulario y las pruebas.

```
src/main/java/es/vistavial/
├── domain/        Modelo: cámaras, incidencias, sentidos, consultas
├── application/   Catálogo, índice espacial, ruta, detector de movimiento, semáforo
├── ports/         Interfaces entre capas
├── adapters/
│   ├── dgt/         Descarga y lectura DATEX II (+ fuentes autonómicas)
│   ├── cache/       Caché de imágenes
│   ├── persistence/ SQLite
│   └── telegram/    Bot API, pantallas, textos y alertas
└── bootstrap/     Configuración y arranque
```

## Pruebas

```sh
mvn verify                                                            # 234 pruebas unitarias y de flujo
mvn test -Dtest=LiveDgtIT -Dsurefire.failIfNoSpecifiedTests=false     # integración con los datos reales de la DGT
mvn test -Dtest=LoadIT -Dsurefire.failIfNoSpecifiedTests=false        # carga: 5.000 usuarios simulados (unos 2 min)
```

Las pruebas de flujo recorren cada pantalla contra un Telegram simulado que valida el HTML, las longitudes máximas y
los botones de cada mensaje. La prueba de integración descarga las publicaciones reales y recorre todas las carreteras,
provincias y una muestra de cámaras en ambos idiomas.

## Solución de problemas

| Síntoma | Causa y solución |
| --- | --- |
| `Telegram ha rechazado el token` | Token incorrecto o revocado. Cópialo de nuevo desde @BotFather. |
| `Ya hay otra instancia del bot` | El bot ya está abierto en otra ventana u otro equipo. Ciérralo antes de arrancarlo de nuevo. |
| `el bot tiene un webhook configurado` | Otro despliegue recibe los mensajes del bot por webhook. Si quieres usar este equipo en su lugar, añade `telegram.replace.webhook=true` a la configuración. |
| `Unable to establish loopback connection` | Lo resuelve el propio bot usando `data/tmp`. Si persiste, arranca con `java -Djdk.net.unixdomain.tmpdir=C:\ruta\corta -jar vistavialbot.jar`. |
| Una cámara «no está disponible» | La DGT no ofrece imagen en ese momento (mantenimiento o fuera de servicio). Prueba la cámara cercana que propone el bot. |
| Las alertas no llegan | El bot debe estar en marcha a la hora programada (el equipo encendido y sin suspender). |
| El bot se detuvo con la tarea programada | `windows\servicio.ps1 estado` muestra las últimas líneas de `logs\vigilante.log`; el motivo suele estar en `logs\vistavialbot.log` o en `logs\vigilante-errores.log`. |
| Fuente `vitoria` con error de certificado | El servidor municipal no envía la cadena completa de certificados. Déjala desactivada (`vitoria.enabled=false`). |

## Autor

**Moisés Pita Merino** · [GitHub](https://github.com/mpitamer)

## Licencia

[MIT](LICENSE) © 2026 Moisés Pita Merino. Los datos de tráfico pertenecen a sus respectivos organismos publicadores.
