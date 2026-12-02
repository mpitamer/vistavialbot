# Registro de cambios

Formato basado en [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/); versiones según
[SemVer](https://semver.org/lang/es/).

## [1.5.2] - 2026-12-02

Correcciones de la verificación de la versión 1.5.1 y reorganización del código de las pantallas.

### Corregido
- **Un corte nuevo podía quedarse sin aviso.** Si un parte traía una incidencia ya avisada que aún se estaba enviando
  (A) y otra nueva (B), el aviso se descartaba entero y B esperaba al parte siguiente, o se perdía si desaparecía antes.
  Ahora el usuario se vuelve a revisar en la comprobación siguiente, cuando el envío anterior ha terminado, y B se
  avisa una sola vez.
- **Tramos sin identificador de registro.** Si la fuente no publica el identificador de un registro, cada tramo recibe
  una identidad propia (carretera, sentido y PK) en lugar de compartir la de la situación; no depende del orden del
  documento ni de los tramos hermanos.
- **Imágenes que retrocedían.** La red de distribución de la DGT a veces entrega, desde otro nodo, una copia de la
  cámara anterior a la que ya se había mostrado (unos minutos más antigua). Ahora se sigue mostrando la más reciente;
  si durante más de 15 min solo llegan copias anteriores (por ejemplo, porque la cámara se reinició con otra hora), se
  vuelve a aceptar lo que publique la DGT.

### Cambiado
- **Código de las pantallas reorganizado.** `BotController`, que reunía toda la conversación (unas 2.550 líneas), se
  limita ahora a recibir las actualizaciones, aplicar los límites de uso y dirigir cada comando, texto o botón a su
  pantalla. Las pantallas se reparten en un grupo por parte del menú (`MenuScreens`, `CameraScreens`, `NearbyScreens`,
  `IncidentScreens`, `FavoriteScreens`, `AlertScreens`, `SettingsScreens` e `InlineSearch`). El comportamiento del
  bot no cambia.
- 111 pruebas automáticas.

## [1.5.1] - 2026-12-02

Correcciones de una segunda revisión técnica.

### Corregido
- **Tramos de una misma situación.** Los registros de una situación que describen tramos distintos de la misma
  carretera (por ejemplo, en los PK 10 y 80) se reunían en una sola incidencia situada en el primero. Ahora cada tramo
  es una incidencia con su propia ubicación; solo se reúnen los registros del mismo tramo (mismo sentido y PK solapados
  o casi contiguos), y el hueco entre tramos no se da por afectado.
- **Identidad estable de las incidencias** (`situación/registro`): ya no cambia cuando aparecen o desaparecen tramos
  hermanos ni depende del orden del XML, así que no provoca avisos duplicados. Los avisos enviados con versiones
  anteriores se siguen reconociendo.
- **Rutas**: incluyen los cortes que cruzan el recorrido aunque sus dos extremos queden fuera de la franja.
- **Alertas que podían perderse al reiniciar**: las entregas se guardan como pendientes en la misma transacción que el
  último minuto revisado. Antes de cada intento se comprueba que la alerta siga existiendo, y el resumen y el álbum se
  registran por separado (si falla el álbum, no se repite el resumen). Esquema de base de datos 5.
- **Avisos fallidos**: se reintentan en la comprobación siguiente aunque no llegue un parte nuevo; se reservan todas
  las incidencias de un aviso mientras se envía (sin duplicados entre partes) y se limpian los contadores agotados.
- **«Desactivar avisos» ya no puede reactivarlos**: activar y desactivar son acciones distintas e idempotentes.
- **Botones de listas antiguas**: «Ver en álbum», «Siguientes» y «Guardar en un grupo» de un mensaje anterior ya no
  actúan sobre la lista más reciente; avisan de que esa lista ya no está disponible.
- **Grupos**: la base de datos impide asignar un favorito al grupo de otro usuario y repara al arrancar las
  asociaciones incoherentes; «ÁREA» y «área» son el mismo grupo (y los duplicados existentes se unen); guardar varias
  cámaras en un grupo es una sola operación que informa de cuántas se guardaron, se movieron de otro grupo o ya no
  están disponibles, y avisa antes si alguna se va a mover; Favoritos y el selector de grupo se paginan.
- **Botones que tardan**: las acciones que descargan varias imágenes confirman la pulsación a Telegram al empezar,
  para que el botón no se quede «cargando» ni se pierda la notificación.
- **Cambio de hora de marzo**: las alertas programadas en la hora que no existe (02:00–02:59) se envían al pasar a las
  03:00; antes se perdían.

### Cambiado
- El parte de incidencias se publica como una instantánea única (lista, fecha e índices), con índice por carretera y
  rectángulos envolventes de los tramos; las búsquedas por distancia calculan cada distancia una sola vez.
- Esperas largas pedidas por los servidores (`Retry-After` en segundos o como fecha, `retry_after` de Telegram): si
  superan 30 s (descargas) o 60 s (Telegram) no se hacen reteniendo el hilo; se reintenta más tarde.
- Si el bot tiene un webhook configurado (otro despliegue), el arranque se detiene en lugar de quitárselo; se puede
  autorizar con `telegram.replace.webhook=true`.
- Las imágenes se rechazan antes de decodificarlas si declaran más de 20 Mpx.
- Cada usuario puede tener como mucho 10 acciones en cola; se registran las esperas largas en los carriles, y al
  detener el bot se terminan las acciones en curso (hasta 5 s) antes de cerrar la base de datos.
- 108 pruebas automáticas.

## [1.5.0] - 2026-12-02

### Añadido
- **Grupos de favoritos** («Casa», «Trabajo», «Universidad»…), para consultar de una vez las cámaras de un lugar.
  - Desde «📍 Cerca de mí», el botón «⭐ Guardar en un grupo» permite marcar las cámaras cercanas y elegir el grupo
    con un toque: uno existente, uno de los habituales o cualquier otro nombre.
  - En «⭐ Favoritos» los grupos aparecen primero, plegados («📁 Trabajo · 3»). Cada grupo abre sus cámaras y un
    botón «📸 Ver todas en álbum».
  - El ✏️ de cada favorito abre su ficha: renombrarlo, cambiarlo de grupo o eliminarlo.
  - Los grupos se pueden renombrar (si el nombre ya existe, se unen) y deshacer; deshacer un grupo nunca borra sus
    favoritos, y los grupos vacíos desaparecen solos.
- Esquema de base de datos versión 4 (tabla `fav_groups`), con migración automática que conserva todos los datos.

## [1.4.0] - 2026-12-02

Segunda tanda de mejoras de la revisión técnica.

### Añadido
- **Incidencias como tramo.** Se lee también el final de cada tramo afectado y las distancias se miden hasta el tramo,
  no hasta su inicio. Una cámara o una ubicación a mitad de un corte de 15 km lo muestran aunque el inicio quede a
  más de 5 km, y las fichas indican «en el tramo». Una cámara también muestra las incidencias de su carretera cuyo
  tramo de PK la incluye, aunque la fuente no publique la posición del final.
- **Avisos de agravación.** Si una incidencia ya avisada empeora (por ejemplo, un accidente que acaba en corte total),
  se vuelve a avisar señalando «Ha empeorado».
- Los avisos muestran hasta cuatro incidencias y resumen el resto («… y 2 más en tus favoritos») con un botón
  «Ver todas», que abre la lista nueva de **incidencias en tus favoritos**. Ninguna queda a la espera de otro parte.
- **Álbumes por bloques**: las listas de más de 10 cámaras ofrecen «Siguientes» tras cada álbum.
- Al crear una alerta, los favoritos se muestran en **páginas de 10**: ya se pueden elegir más de 20.
- **«Última imagen disponible»**: si el servidor de una cámara falla y se muestra la última imagen obtenida, el pie de
  foto lo indica con su hora real, en lugar de presentarla como recién consultada.

### Cambiado
- Los registros nunca guardan el mensaje de un error (que podría contener texto escrito por un usuario): solo su tipo
  y el punto del código donde ocurrió.
- 92 pruebas automáticas.

## [1.3.1] - 2026-12-01

Correcciones de una revisión técnica externa del proyecto.

### Corregido
- **Incidencias que desaparecían estando activas.** La vigencia se calculaba para la situación completa: si uno de sus
  registros ya había terminado, otro abierto y sin fecha de fin no la mantenía. Ahora se decide registro a registro, y
  solo los registros vigentes aportan el tramo, los detalles, la gravedad y el horario. Una situación que afecta a
  varias carreteras genera una incidencia por carretera.
- Un parte de incidencias en el que ninguna está vigente se acepta como válido (antes se conservaba el anterior). Un
  catálogo de cámaras que llega vacío de golpe ya no sustituye al anterior.
- **«Actualizar» podía repetir una foto antigua.** Si una respuesta completa llegaba sin cabecera de fecha, heredaba
  la de la anterior y la imagen nueva se descartaba. Ahora una imagen se considera igual solo si su contenido es
  idéntico.
- **Alertas silenciadas.** SQLite reutilizaba el número de una alerta borrada; si aquella ya se había enviado ese día,
  la nueva no llegaba. Los números ya no se reutilizan (esquema de base de datos versión 3, con migración automática).
- **Alertas perdidas tras reiniciar el bot.** El último minuto revisado se guarda en la base de datos y, al volver a
  arrancar, se recuperan las alertas de los minutos en que estuvo parado (hasta 10 minutos).
- **Avisos dados por enviados sin haber salido.** Ahora se registran después de que Telegram los acepte y se
  reintentan hasta tres veces si fallan.
- Si un usuario bloquea el bot, sus alertas y avisos se **suspenden** en lugar de borrarse, y se reanudan cuando
  vuelve a escribir.
- La velocidad de la ubicación en directo se registra al recibirla, sin esperar detrás de una foto en preparación, y
  el modo acompañante se comprueba de nuevo justo antes de enviar imágenes. El modo inline usa el sentido preferido,
  como el chat, y no guarda resultados mientras hay una ubicación en directo activa.
- La base de datos se niega a abrirse con una versión anterior del bot (podría estropearla) y aplica las migraciones
  en una transacción. Borrar un favorito y limpiar sus alertas es una sola operación. Las estadísticas no se pierden
  si falla su escritura. El registro de avisos enviados se limpia periódicamente y la caché de preferencias está
  acotada.
- El registro del long polling indica el código de error de Telegram (por ejemplo, 409 si hay otra instancia).
- `.dockerignore` excluye el prompt original y otros ficheros con secretos o datos locales.

### Cambiado
- Dependencias actualizadas: Logback 1.6.8, JUnit 6.1.3 y complementos de Maven y de GitHub Actions.
- La prueba con datos reales ya no exige un número mínimo de incidencias, sino que el parte se lea correctamente.
- 83 pruebas automáticas (12 nuevas de regresión para estas correcciones).

## [1.3.0] - 2026-11-30

### Cambiado
- Las cámaras ya no muestran el destino de la señalización («hacia Bailén»): con la carretera, el PK y el sentido ya
  se identifican, y un destino lejano confundía más que orientaba. Se mantiene solo como nombre de las cámaras
  urbanas sin punto kilométrico.
- **Ajustes** más claros: ningún botón es un simple título. Cada fila muestra el valor actual («📏 Radio de búsqueda:
  25 km ›») y abre una pantalla con una explicación breve y las opciones; los interruptores dicen qué hacen
  («🚨 Avisos de cortes y accidentes: sí», «👁️ Lectura sin emojis: no»).
- **Imágenes más recientes**: la caché de imágenes pasa de 90 s a 10 s. Pasado ese tiempo, en lugar de descargar de
  nuevo, se pregunta al servidor si la imagen ha cambiado (`If-Modified-Since`, respuesta 304 sin imagen que atiende la
  CDN de la DGT), así que se muestra la última publicada sin aumentar la carga. «🔄 Actualizar» siempre comprueba si hay
  una imagen nueva, y si el servidor falla un momento se sigue mostrando la última durante 10 min.
- La hora de la imagen se indica como antigüedad («Imagen de las 19:59 · hace 1 min»).
- Textos sin información técnica para el usuario: «Mi trayecto» ya no habla del ordenador donde se ejecuta el bot y
  los botones antiguos dicen «ya no está disponible» en lugar de hablar de versiones.
- Tipos de vía con el número de carreteras entre paréntesis y explicado; lista «Cerca de ti» sin numeración (ya va
  ordenada por distancia); explicación de la ruta más sencilla.
- Los paneles indican el sentido con palabras, no solo con una flecha.
- **Botones que no se recortan**: el bot estima el ancho de cada texto y, si una fila no cabe en un móvil estrecho, la
  reparte en más filas en lugar de dejar que Telegram corte el texto. Textos más cortos donde no cabían
  («🛣️ Ruta», «❄️ Nieve y puertos», «🔎 Buscar por nombre», «🚨 Avisos de cortes: sí», «2 de 5» en la paginación,
  «👥 Acompañante, no conduzco»), y la explicación de los avisos y de la lectura sin emojis pasa al texto de Ajustes.
- Ficha de cámara con como mucho dos botones de texto por fila; «⭐ Guardar en favoritos» va en su propia fila.
- La paginación muestra «‹ Anterior» y «Siguiente ›» solo cuando llevan a algún sitio (sin botones vacíos «·»).

### Corregido
- La petición de ubicación (Cerca de mí y Ruta entre dos puntos) tiene «‹ Atrás» para abandonar el proceso; en el
  paso del destino, «Atrás» vuelve a pedir el origen. «Atrás» desde Incidencias o Favoritos vuelve a esa pantalla.
- Se eliminó del `.jar` una copia temporal de los textos que se había colado en la versión 1.2.0.
- En lectura sin emojis desaparecía la marca ✅ de la opción elegida (ajustes, días y favoritos de una alerta): ahora
  se usa «✓», que los lectores de pantalla leen. El sentido de los botones de cámara se escribe con palabras.
- Pulsar el indicador de página no daba ninguna respuesta: ahora explica cómo cambiar de página.

- Las cámaras sin sentido publicado (Servei Català de Trànsit) dejaban de aparecer en «Cerca de mí» si el usuario
  tenía un sentido preferido; ahora se muestran siempre.
- En los tramos cuyas cámaras no publican sentido ya no se pregunta «¿Qué sentido?» con tres botones que llevaban a
  la misma lista.
- Las cámaras catalanas sin carretera se agrupan por municipio en lugar de aparecer con un nombre vacío.
- Los textos largos se recortan sin partir un emoji ni una etiqueta HTML (Telegram habría rechazado el mensaje).
- Si un usuario bloquea el bot, se eliminan sus alertas y avisos en lugar de reintentarlos cada día.

### Documentación
- Javadoc completo de todas las clases, métodos, constantes y pruebas, una descripción por paquete y la tabla de
  acciones de los botones; cabecera de licencia en cada fichero fuente.

### Rendimiento (muchos usuarios)
- Cada imagen se sube a Telegram una sola vez: si otros usuarios piden la misma cámara, se reenvía por su `file_id`.
- Límite global de envíos (25 por segundo con ráfagas de 30) para no recibir errores 429 de Telegram.
- Las alertas de la misma hora se entregan en paralelo, y los minutos que se salten (equipo ocupado o suspendido) se
  recuperan sin repetir ni disparar alertas pasadas. Los avisos de incidencias solo se calculan cuando llega un parte
  nuevo.
- Preferencias en memoria, contador de consultas escrito en bloque cada minuto y SQLite en modo `synchronous=NORMAL`:
  una pulsación ya no implica escribir en disco.
- Se libera la memoria de sesiones inactivas (6 h), contadores y ubicaciones en directo caducadas.

## [1.2.0] - 2026-11-30

### Cambiado
- **Modo acompañante**: al detectar movimiento con la ubicación en tiempo real, el bot ya no bloquea la información;
  pide confirmar que el usuario viaja como acompañante y, tras confirmarlo, envía lo que había pedido. La confirmación
  dura mientras se comparta esa ubicación en tiempo real.
- Ficha de cámara más compacta: provincia junto al título, sin líneas en blanco y teclado de tres filas que muestra
  el PK de la cámara anterior y siguiente (solo aparecen los botones que llevan a algún sitio).
- Fichas de incidencia con detalle y gravedad en la misma línea; la antigüedad de los datos pasa al título de cada
  pantalla en lugar de ocupar una línea al final.
- Ajustes sin texto duplicado: los botones ya muestran el valor elegido.
- La explicación de «Mi trayecto» solo se muestra mientras no hay alertas.
- El aviso «no hay cámara en ese PK» se integra en el pie de la foto en lugar de enviarse como mensaje aparte.

### Corregido
- Siempre se puede volver atrás o al menú: tras un álbum se envía un mensaje con «Atrás» y «Menú», el mapa de una
  cámara incluye «Volver a la cámara», la petición de ubicación tiene un botón «Menú», y los avisos, la confirmación
  de borrado y el límite de consultas incluyen «Menú».
- «Atrás» desde las incidencias cercanas a una cámara vuelve a la cámara.
- La paginación de las cámaras sin punto kilométrico generaba una acción no válida.
- En lectura simplificada, los botones formados solo por un icono (✏️, 🗑) se quedaban sin texto.

## [1.1.0] - 2026-11-30

Revisión completa del proyecto tras probarlo con los datos reales de la DGT.

### Corregido
- El proyecto no compilaba: TelegramBots 10.4 pasó a Jackson 3 y el código usaba Jackson 2. Se elimina esa
  dependencia (solo se usaba para una clase trivial) y se declaran las dependencias reales.
- El cliente HTTP de Java fallaba en Windows con «Unable to establish loopback connection» cuando la carpeta temporal
  no admite sockets locales; el bot usa ahora su propia carpeta `data/tmp`.
- Los paneles de mensaje variable nunca mostraban su texto (se leía un campo que no existe en la publicación).
- Las incidencias se mostraban con códigos DATEX II en inglés («roadworks», «laneClosures»): ahora se traducen.
- Cada registro de una misma situación aparecía como incidencia distinta: ahora se agrupan por situación.
- El PK inicial y final de los tramos estaban invertidos (la DGT publica antes el punto «to» que el «from»).
- Las calzadas cortadas (`carriagewayClosures`) no se reconocían como cortes.
- Las carreteras se ordenaban alfabéticamente (A-1, A-10, A-2…): ahora en orden natural, también con números romanos.
- El texto «Madrid 20» se interpretaba como la carretera «MADRID», PK 20.
- Los botones antiguos quedaban sin respuesta tras actualizar el bot: ahora se reconocen y se muestra el menú.
- Dependencias con vulnerabilidades conocidas (Logback 1.2) actualizadas.

### Añadido
- Destino de cada cámara («⬇️ Decreciente · hacia Burgos») y hora real de la imagen; aviso si la imagen está congelada.
- Fichas de incidencia con tipo, tramo, sentido, municipio, detalle, gravedad y horario.
- Recuento por tipo (⛔ cortes, 🚧 obras…) y semáforo que combina color, icono y texto.
- Búsqueda de incidencias por provincia y carretera con botones, y búsqueda por texto.
- Lectura simplificada para lectores de pantalla (sin emojis) y traducción completa al inglés.
- Ajustes con botones (radio, número de cámaras, sentido, idioma, avisos, accesibilidad).
- Alertas en tres pasos con días y horas rápidas; confirmación antes de borrar favoritos.
- Ruta entre dos puntos eligiéndolos en el mapa de Telegram.
- Aviso de cobertura en Cataluña y el País Vasco; cámaras del Servei Català de Trànsit activadas por defecto.
- Notificaciones breves al pulsar botones («⭐ Cámara guardada en favoritos»).
- Descripción del bot y comandos en español e inglés.
- Registro en `logs/` con rotación diaria, CI en GitHub Actions, Dockerfile y documentación.
- 54 pruebas automáticas y una prueba de integración que recorre todas las pantallas con datos reales.

## [1.0.0] - 2026-11-30

Primera versión generada a partir del prompt inicial.
