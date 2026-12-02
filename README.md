# 🚦 Vista Vial

**Bot de Telegram para consultar las cámaras de tráfico y las incidencias de la DGT, casi en tiempo real.**

[![CI](https://github.com/mpitamer/vistavialbot/actions/workflows/ci.yml/badge.svg)](https://github.com/mpitamer/vistavialbot/actions/workflows/ci.yml)
[![Versión](https://img.shields.io/github/v/release/mpitamer/vistavialbot?label=versi%C3%B3n)](https://github.com/mpitamer/vistavialbot/releases/latest)
![Java](https://img.shields.io/badge/Java-21%2B-ED8B00?logo=openjdk&logoColor=white)
![Telegram](https://img.shields.io/badge/Telegram-Bot_API-26A5E4?logo=telegram&logoColor=white)
[![Licencia: MIT](https://img.shields.io/badge/licencia-MIT-green)](LICENSE)

Vista Vial muestra la imagen de cualquiera de las casi 2.000 cámaras de la DGT por carretera, punto kilométrico y
sentido, resume las incidencias activas (cortes, obras, accidentes, meteorología, puertos de montaña) y te dice qué hay
cerca de tu ubicación. Está pensado para consultarse **antes de salir o con el vehículo detenido**: si detecta que te
desplazas, pide confirmar que viajas como acompañante (sin conducir) antes de enviar imágenes.

> [!IMPORTANT]
> 🚗 No uses el móvil mientras conduces. Vista Vial es una herramienta de consulta previa.

## Funcionalidades

| | |
| --- | --- |
| 📷 **Cámaras** | Por tipo de vía → carretera → tramo de PK → sentido, o escribiendo `A-6 km 20`. Navegación al PK anterior y siguiente, sentido contrario, mapa y álbum de hasta 10 imágenes. |
| 📍 **Cerca de mí** | Envía tu ubicación (o cualquier punto del mapa) y recibe las cámaras más cercanas, el semáforo de la zona, las incidencias y los paneles de mensaje variable. |
| ⚠️ **Incidencias** | Por ubicación, provincia, carretera o en tus favoritos, con fichas claras: tipo, tramo, sentido, municipio, detalle, gravedad y horario. Los cortes largos se tienen en cuenta en todo su tramo, no solo en su inicio. |
| ❄️ **Puertos y cadenas** | Incidencias de vialidad invernal: nieve, hielo, cadenas. |
| ⭐ **Favoritos** | Guarda cámaras o tramos completos, cámbiales el nombre y ordénalos en grupos («Casa», «Trabajo»…) para ver de una vez todas las cámaras de un lugar. Desde «Cerca de mí» puedes guardar varias cámaras cercanas en un grupo. |
| 🔔 **Mi trayecto** | Alertas programadas («de lunes a viernes a las 07:40») con las cámaras e incidencias de tus favoritos. |
| 🚨 **Avisos** | Notificación automática de nuevos cortes y accidentes en tus favoritos, y de los que empeoran. |
| 🛣️ **Ruta** | Cámaras e incidencias entre dos puntos elegidos en el mapa. |
| 🔗 **Modo inline** | Comparte una cámara en cualquier chat: `@vistavialbot A-6 km 20`. |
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

Los registros se guardan en `logs/vistavialbot.log` (rotación diaria, 14 días) y los datos de los usuarios en
`data/vistavial.db`.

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
| `/cerca` | Cámaras e incidencias cerca de ti |
| `/incidencias` | Incidencias por zona o carretera |
| `/puertos` | Puertos de montaña y vialidad invernal |
| `/favoritos` | Tus cámaras y tramos guardados |
| `/alertas` | Alertas programadas de tu trayecto |
| `/ruta` | Cámaras entre dos puntos |
| `/ajustes` | Radio, sentido, avisos, idioma y accesibilidad |
| `/ayuda` | Cómo usar el bot |

Los usuarios indicados en `admin.chat.ids` disponen además de `/stats` (uso y estado de cada fuente) y `/recargar`.

También puedes escribir directamente `A-6 km 20`, `ap7 300 decreciente`, `N-I 101,5` o solo `A-6`.

## Fuentes de datos

| Datos | Origen | Actualización |
| --- | --- | --- |
| Cámaras | [DGT · DATEX II 3.7](https://nap.dgt.es/dataset/camaras-dgt-datex2-v3-7) | cada 3 h |
| Incidencias | [DGT · DATEX II 3.7](https://nap.dgt.es/dataset/incidencias-dgt-datex2-v3-7) | cada 3 min |
| Paneles de mensaje variable | DGT · DATEX II 3.7 (ubicación y mensajes) | cada 3 min |
| Cámaras de Cataluña | [Servei Català de Trànsit](https://www.gencat.cat/transit/opendata/cameres.xml) (opcional, activado) | cada 3 h |
| Cámaras de Vitoria-Gasteiz | Ayuntamiento de Vitoria-Gasteiz (opcional, desactivado) | cada 3 h |

Datos abiertos del [Punto de Acceso Nacional de Tráfico](https://nap.dgt.es), reutilizados conforme al
[aviso legal de la DGT](https://www.dgt.es/contenido/aviso-legal/). Los mensajes del bot indican siempre la fuente.

**Cobertura.** La DGT no gestiona el tráfico de Cataluña ni del País Vasco, que tienen sus propios organismos. Allí las
incidencias pueden estar incompletas, y el bot lo indica cuando la ubicación consultada cae en esas comunidades.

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

- Cada usuario tiene su «carril» (hilo virtual): sus acciones se procesan en orden y las de usuarios distintos en
  paralelo.
- Cada imagen se sube a Telegram una sola vez: si otros usuarios piden la misma cámara y no ha cambiado, se reenvía
  por su `file_id`.
- Los envíos se reparten con un límite global (25 por segundo) para respetar los límites de Telegram, y cada usuario
  puede hacer hasta 30 acciones por minuto.
- Las preferencias se guardan en memoria y las estadísticas se escriben en bloque; las sesiones inactivas se liberan.
- Las alertas de la misma hora se entregan en paralelo y no se pierden si el equipo estuvo ocupado unos minutos.

## Arquitectura

Arquitectura hexagonal en Java 21 sin frameworks: el dominio y los casos de uso no dependen de Telegram, de la DGT ni
de SQLite. Todos los detalles, incluido cómo pasar a webhook o serverless, están en
[docs/arquitectura.md](docs/arquitectura.md).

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
mvn verify                                                            # 111 pruebas unitarias y de flujo
mvn test -Dtest=LiveDgtIT -Dsurefire.failIfNoSpecifiedTests=false     # integración con los datos reales de la DGT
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
| Fuente `vitoria` con error de certificado | El servidor municipal no envía la cadena completa de certificados. Déjala desactivada (`vitoria.enabled=false`). |

## Autor

**Moisés Pita Merino** · [GitHub](https://github.com/mpitamer)

## Licencia

[MIT](LICENSE) © 2026 Moisés Pita Merino. Los datos de tráfico pertenecen a sus respectivos organismos publicadores.
