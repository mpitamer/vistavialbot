# Registro de cambios

Formato basado en [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/); versiones según
[SemVer](https://semver.org/lang/es/).

## [Sin publicar]

## [1.10.1] - 2026-12-27

### Corregido
- Las incidencias de Cataluña y del País Vasco habían desaparecido porque la copia que ofrece la DGT llevaba días sin
  actualizarse. Ahora se leen directamente del Servei Català de Trànsit y del Gobierno Vasco, y la copia de la DGT
  queda de respaldo. Las de Cataluña indican además el sentido respecto al PK.
- Un fallo de una fuente se avisa en el registro una sola vez mientras dura, con el nombre de la fuente y, si sus datos
  son antiguos, su fecha. Antes se repetía cada 3 minutos.

## [1.10.0] - 2026-12-22

### Seguridad
- Protección frente a fuentes de datos manipuladas o averiadas:
  - Las descargas se cortan a los 32 MB ya descomprimidas (la mayor ocupa unos 5 MB) y a los 20.000 registros: un
    fichero comprimido a propósito ya no puede agotar la memoria.
  - Los enlaces, menciones y caracteres invisibles se quitan de los textos externos, para que nadie pueda usar los
    avisos del bot para llevar a los usuarios a una página fraudulenta.
  - Solo se aceptan imágenes y redirecciones de los servidores de tráfico conocidos, nunca de la red local.
  - Un registro erróneo (por ejemplo, una carretera con un número absurdo) ya no impide cargar el catálogo.
- Cada usuario recibe como mucho 6 mensajes de aviso por hora; los que no caben se agrupan en el siguiente.
- El bot hace como mucho 12 descargas a la vez a cada servidor de cámaras, entre todos los usuarios.
- Máximo de 200 favoritos y 20 alertas por usuario.

### Añadido
- `/pausar_avisos` y `/reanudar_avisos`, solo para administradores: detienen los avisos de incidencias de todos los
  usuarios si las fuentes publicaran información falsa. La pausa se conserva al reiniciar y consta en `/stats`.

### Cambiado
- Al llegar a 5 MB, `data/consultas.txt` pasa a llamarse `consultas.anterior.txt` y se empieza otro.
- Dependencias al día: Jackson 2.23.1 y Logback 1.6.10.

## [1.9.1] - 2026-12-11

### Corregido
- El bot ya no se detiene al arrancar con «Unable to establish loopback connection» cuando la carpeta está en una
  ruta larga y el antivirus bloquea las conexiones internas de Java en `AppData`: ahora prueba antes en la carpeta
  personal del usuario.

## [1.9.0] - 2026-12-11

### Añadido
- Registro de consultas en `data/consultas.txt`: fecha y hora, usuario, alias y lo que se pidió, en columnas. Solo
  lo puede abrir el usuario del equipo que ejecuta el bot.
- Lista negra (`data/blacklist.txt`) y lista blanca (`data/whitelist.txt`) de usuarios, por identificador de
  Telegram. Quien no tiene permiso recibe un aviso claro y no recibe alertas. Los cambios se aplican sin reiniciar.

### Cambiado
- Dependencias al día: SQLite JDBC 3.55.0.0 y JaCoCo 0.8.16.
- Una lista blanca con líneas pero sin ningún identificador válido (por ejemplo, `@alias`) no deja entrar a nadie,
  en vez de abrir el bot a todos.
- De quien no tiene permiso solo se anota «⛔ Sin permiso» en el registro de consultas, sin su texto ni su
  ubicación.

### Corregido
- Las listas negra y blanca leen el primer identificador aunque el editor haya guardado una marca BOM al principio.
- El registro de consultas comprueba antes de cada escritura que solo pueda leerlo el usuario del equipo, y lo
  corrige; si no puede, no anota nada.
- Un aviso o una alerta que espera turno se vuelve a comprobar justo antes de enviarlo: no se envía si el usuario se
  dio de baja, bloqueó el bot o perdió el permiso, ni si la incidencia se resolvió o cambió.
- Una alerta no repite sus fotos si solo falla el mensaje de navegación que va detrás.
- Una cámara caída no se vuelve a pedir en cada consulta: se espera unos segundos entre intentos y entretanto se
  muestra la última imagen.
- Un usuario que pulsa sin parar ya no retrasa a los demás mientras se le avisa de que espere.
- Una entrega de alerta no se queda bloqueada tras un error de la base de datos ni al cerrar el bot.
- Una alerta que vence justo al arrancar espera (hasta 5 min) a que se lean las cámaras, en vez de llegar sin fotos.

### Interno
- Los comentarios del código se parten por frases y, si una frase no cabe, a 110 columnas, para leerlos en GitHub.
- Pruebas más fiables: se reactiva la que estaba desactivada, `MainTest` no depende de la ruta de la carpeta
  temporal y `HttpFetcherTest` pasa de 32 s a 4 s.
- 259 pruebas automáticas, ninguna omitida.

## [1.8.1] - 2026-12-08

### Corregido
- Las provincias con nombre doble, como «Alacant/Alicante», se encuentran por cualquiera de sus nombres en
  las listas y búsquedas de incidencias y accidentes.
- Abrir una pantalla sin botón de álbum (una ruta sin cámaras, una ubicación con una sola) ya no deja inservible el
  botón «Ver en álbum» de un mensaje anterior.
- Al elegir cámaras para un grupo, desmarcar una después de haber empezado desde un favorito ya no mueve ese favorito.
- Un mensaje recortado por ser demasiado largo ya no supera el límite ni deja una entidad HTML a medias, que Telegram
  rechazaba. El comentario de un accidente con varias líneas ya no rompe el formato del pie de foto.
- En lectura sin emojis, el pie de foto de un accidente indica el sentido de la cámara en palabras.
- Una descarga que se queda colgada a mitad se abandona en lugar de bloquear la actualización de los datos.
- Un fallo inesperado al atender a un usuario ya no deja sus siguientes mensajes sin respuesta, y un cambio hacia
  atrás del reloj del sistema ya no detiene las alertas programadas ni repite avisos.
- Las variables de entorno sustituyen a cualquier clave de la configuración y no dependen del idioma del sistema; un
  valor no válido indica qué clave lo tiene.
- El botón de avisos dice «🚨 Avisos: activados» / «🔕 Avisos: desactivados»: antes decía «Avisos de cortes», pero los
  avisos también incluyen accidentes.
- Textos en inglés revisados: «warnings» y «alerts» con un único sentido cada uno, «KP» en lugar de «PK», comillas
  “ ” y otros términos. En español, «1 imagen no estaba disponible» en singular.

### Cambiado
- Respuestas algo más rápidas: las expresiones regulares de los caminos más usados se compilan una sola vez y la
  búsqueda de incidencias por carretera usa el índice.
- El vigilante de Windows guarda en `logs\vigilante.log` la salida de errores de cada arranque, que antes se perdía al
  reiniciar el bot.
- Las peticiones se identifican con la versión real del programa.
- 228 pruebas automáticas; `mvn verify` genera además el informe de cobertura (`target/site/jacoco`).

### Interno
- Cada grupo de pantallas atiende sus propios botones (`ScreenGroup#action`) en lugar de un único `switch` en
  `BotController`; los métodos más complejos se han dividido y se ha borrado el código sin uso.
- Más pruebas de comportamiento: errores al pulsar un botón, límite de la cola por usuario, conversión UTM lejos del
  meridiano central, recortes en el límite exacto y olvido de los avisos de incidencias que desaparecen.
- Los botones y los comandos se atienden con una tabla por prefijo (`ScreenGroup#on`) en lugar de un `switch` por
  grupo, y una prueba comprueba que ningún prefijo se repite entre grupos. Las decisiones del arranque (`Main`) son
  funciones puras con pruebas. Ningún método supera ya un índice CRAP de 10.
- Los comentarios del código se escriben con un párrafo por línea, sin cortar las frases a 120 columnas.
- Compilación reproducible (`project.build.outputTimestamp`), los avisos del compilador hacen fallar la construcción y
  la integración continua cancela las ejecuciones obsoletas.

## [1.8.0] - 2026-12-07

### Añadido
- **Accidentes**: nuevo botón «💥 Accidentes» en el menú principal, con el número de accidentes activos, y comando
  `/accidentes`. Se eligen los de alrededor (ubicación enviada), los que afectan a tus favoritos o los de toda
  España, y también directamente por carretera, provincia o municipio (`/accidentes A-4`, `/accidentes Madrid`,
  `/accidentes Getafe`). Cada accidente indica dónde está, desde cuándo y a qué distancia tiene la cámara más
  próxima. Al pulsarlo llega la foto de esa cámara con la ficha del accidente en el pie, y se puede actualizar, ver
  en un álbum las cámaras de la zona, guardarla en favoritos o abrir su ficha. Se elige la cámara de la misma
  carretera y sentido (si no hay, la del otro sentido y, en último lugar, la de cualquier vía cercana); si está a más
  de 3 km se avisa de la distancia antes de mostrarla, porque probablemente no se vea el accidente. Solo cuentan los
  accidentes, también los que han obligado a cortar la carretera (que se muestran con el icono de corte): obras y
  retenciones siguen en «Incidencias». Se respeta el modo acompañante.

### Cambiado
- El menú principal reordena sus botones para hacer sitio a «Accidentes».
- 183 pruebas automáticas.

## [1.7.1] - 2026-12-05

### Corregido
- En el modo inline (`@vistavialbot A-4 km 26` en cualquier chat) la foto podía ser de horas o días antes: Telegram
  descarga esas imágenes por su cuenta y guardaba su copia, porque la dirección de cada cámara es siempre la misma.
  Ahora la dirección lleva una versión que cambia cada 2 minutos, el ritmo al que las cámaras publican foto nueva.

### Cambiado
- Las publicaciones de la DGT y las incidencias autonómicas se descargan comprimidas (gzip): unas 30 veces menos
  datos, de unos 5 GB diarios a unos 140 MB, y descargas más rápidas. Las fuentes que no comprimen se leen igual que
  antes.
- Nueva [guía de incorporación](docs/incorporacion.md) para colaboradores: recorrido de una consulta de principio a
  fin, hilos y tareas periódicas, fuentes de datos con su frecuencia y tamaño, glosario, pruebas y errores habituales.
- Las cámaras se muestran antes: si la imagen está en caché se responde sin el indicador «enviando foto…», y si
  hay que descargarla el indicador se envía a la vez que la descarga en lugar de esperar antes a Telegram (una ida y
  vuelta menos, unos 60–100 ms).
- Los álbumes descargan sus imágenes de 5 en 5 a la vez en lugar de una tras otra: con cámaras reales de la A-4, un
  álbum de 10 pasa de 190–480 ms a unos 65 ms de descarga. También acelera las alertas programadas.
- 176 pruebas automáticas.

## [1.7.0] - 2026-12-04

Cataluña y el País Vasco funcionan como el resto de España, en todo lo que permiten sus datos.

### Añadido
- **Búsqueda por municipio**: escribir el nombre de un municipio (`Getafe`), o `/cerca Getafe`, muestra lo mismo que
  «Cerca de mí» alrededor de él. Incluye los 8.132 municipios de la relación del INE a 1 de enero de 2026, con su
  posición, habitantes y nombres en otras lenguas de Wikidata (dominio público). No distingue tildes, admite los nombres
  en catalán, euskera y gallego («Donostia», «Gasteiz», «Girona») y el artículo opcional («Coruña», «Hospitalet»), y
  basta con el principio del nombre; si varios coinciden, se elige entre los más poblados. `/carreteras` es otro nombre
  de `/camaras`. La lista se regenera con `tools\municipios\descargar.ps1`.
- **Incidencias de Cataluña y del País Vasco**: las del Servei Català de Trànsit y las del Gobierno Vasco, que la DGT
  republica en DATEX II 1.0, se combinan con las de la DGT cada 3 minutos (sin repetir las que la DGT también
  publica). Aparecen en «Cerca de mí», en las listas por provincia y carretera, en los pies de foto, en los favoritos,
  en las alertas programadas y en los avisos de cortes y accidentes. Su ficha indica el organismo que las publica.
- **Cámaras del País Vasco**: las del Gobierno Vasco (A-8, AP-68, AP-1, N-I…) y las de la Diputación Foral de Bizkaia,
  del catálogo de Open Data Euskadi (`euskadi.enabled`, activado). Se convierten sus coordenadas UTM y se corrige el
  dominio antiguo de las imágenes del Gobierno Vasco, que el catálogo aún publica.
- **Avisos informativos** en «Cerca de mí», en las listas de incidencias, en los paneles y en el pie de las cámaras
  cuando la zona está en Cataluña o el País Vasco, explicando qué funciona distinto: cámaras sin sentido, incidencias
  sin gravedad ni (en Cataluña) sentido, algunas sin posición exacta, y sin mensajes de paneles.
- Las incidencias autonómicas publicadas sin coordenadas se sitúan junto a la cámara de su carretera con el PK más
  próximo, si está a 2 km o menos; si no, se encuentran por carretera y PK.
- Las descargas confían también en la autoridad de certificación Izenpe (incluida en el programa), que usan los
  servidores del Gobierno Vasco y que Java no trae de serie.
- Las descargas se identifican como `VistaVial/1.7`: el cortafuegos de Open Data Euskadi rechaza los agentes que
  contienen «bot».
- **Funcionamiento permanente en Windows 10/11** (`windows\servicio.ps1 instalar`): una tarea programada arranca el
  bot sin ventana al encender el equipo, aunque nadie inicie sesión, lo vuelve a arrancar a los 30 segundos si se
  detiene y comprueba cada 5 minutos que sigue en marcha. `servicio.ps1` también indica su estado, lo detiene, lo
  reanuda y lo desinstala; cada arranque y parada queda en `logs\vigilante.log`.
- **Copias de seguridad automáticas** de la base de datos de usuarios: una al día en `data/backups`
  (`vistavial-AAAA-MM-DD.db`), sin detener el bot, conservando las 14 más recientes (`backup.dir`, `backup.keep`).

- **Preparado para muchos usuarios en un PC**, medido con una prueba de carga de 5.000 usuarios simulados (`LoadIT`):
  - Las respuestas a quien usa el bot tienen prioridad sobre las alertas y los avisos, que usan el ritmo de envío que
    sobra: mientras salen 600 alertas a la vez, una consulta se responde en 0,14 s (antes, hasta 1,5 minutos).
  - Cada usuario tiene su propio carril, en lugar de repartirse entre 32: la descarga lenta de uno no retrasa a otros.
  - Los avisos de incidencias se calculan 3 veces más rápido (0,7 s para 5.000 usuarios): una consulta para los
    favoritos de todos y otra por usuario afectado (antes, una por usuario más hasta 11 por incidencia), comparando
    cada favorito solo con las incidencias de su carretera.
  - Como mucho 16 alertas se preparan a la vez, en lugar de cientos de descargas de imágenes de golpe.
  - Las listas de incidencias de una carretera usan el índice por carretera, sin recorrer todo el parte.

### Corregido
- Las imágenes de las cámaras del Servei Català de Trànsit no se mostraban: su catálogo las publica con `http://`,
  pero ese servidor ya solo responde por HTTPS. Se piden por HTTPS (los favoritos guardados se conservan).
- Escribir una carretera de dos o más cifras sin PK (`C-32`, `A-62`, `AP-68`) se interpretaba como la carretera de
  una cifra y un PK («C-3, km 2»): ahora muestra sus tramos.
- Una incidencia autonómica en el sentido contrario a otra de la DGT en el mismo PK se descartaba como repetida:
  ahora solo se descarta si los sentidos no se contradicen.
- Dos incidencias autonómicas sin PK en la misma carretera se contaban como una aunque estuvieran a decenas de
  kilómetros: ahora se distinguen por su posición, y las que no tienen ni PK ni posición se conservan todas.
- Los avisos de cortes y accidentes solo se calculaban cuando llegaba un parte nuevo de la DGT: un corte nuevo de
  Cataluña o del País Vasco esperaba a la siguiente actualización de la DGT, y si la DGT dejaba de responder no se
  avisaba. Ahora se calculan cuando cambia cualquier fuente, y cada incidencia cuenta solo si su fuente está al día.
- Las incidencias autonómicas sin actualizar durante 30 minutos solo se retiraban si llegaba otra actualización: ahora
  se retiran cada minuto, y también si el servidor sirve una y otra vez un documento de más de 2 horas.
- Las cámaras sin punto kilométrico guardadas en favoritos recibían los avisos del PK 0 de su carretera: ahora se
  usan las incidencias de alrededor de la cámara (5 km).
- En una carretera con cámaras con y sin PK, las que no lo tienen no se podían elegir: ahora tienen su botón
  «Sin punto kilométrico».
- El catálogo del Servei Català de Trànsit incluye una cámara del Ayuntamiento de Terrassa y otra del Govern
  d'Andorra: ya no se atribuyen al Servei Català de Trànsit, la de Andorra aparece en su carretera (CG-2) con su PK
  exacto y la de Terrassa con el nombre de su calle.
- La antigüedad de las incidencias que se muestra en «Cerca de mí», en las listas de incidencias y en los pies de foto
  de Cataluña y del País Vasco era la de los datos de la DGT: ahora es la de su propia fuente, y avisa si están
  desactualizados.
- `/camaras A-6` mostraba el menú general de carreteras en lugar de la A-6: ahora los comandos `/camaras` e
  `/incidencias` seguidos de una carretera (o de carretera y PK, o de una provincia) van directos a ella.
- Se han eliminado los avisos del compilador.
- Un catálogo de cámaras del País Vasco incompleto (menos elementos de los anunciados, una página repetida o más de
  100 páginas) se rechaza entero y se conserva el anterior, en lugar de publicarse a medias.
- El identificador de las cámaras del Servei Català de Trànsit no cambiará si su catálogo empieza a publicar los
  enlaces con HTTPS: los favoritos seguirán funcionando.
- `.dockerignore` excluye `dist/` y los `.zip`: el paquete portable lleva el token y nunca debe llegar a una imagen.
- Una incidencia de Cataluña o del País Vasco que la DGT también publica no se avisaba si el parte de la DGT estaba
  desactualizado (se conservaba la copia de la DGT, que ya no contaba): ahora se avisa con la del organismo
  autonómico, y una sola vez aunque después vuelva la de la DGT.
- Una alerta borrada (o pasada de plazo) mientras su envío esperaba turno se enviaba igualmente: ahora se comprueba
  justo antes de enviarla.
- Mientras una alerta esperaba turno de envío ocupaba el carril de su usuario, y lo que este pidiera entretanto quedaba
  detrás: ahora solo entra en el carril cuando le toca.
- Un fichero vacío o dañado con el nombre de la copia de seguridad de hoy se daba por bueno y podía desplazar a las
  copias válidas: ahora cada copia se comprueba (base SQLite íntegra con las tablas del bot), una no válida se aparta
  (`.invalid`) y se rehace, y las antiguas solo se borran cuando la de hoy es válida.
- Una cámara sin PK guardada en favoritos, cuya fuente aún no se había cargado (o que se ha retirado), volvía a recibir
  avisos del PK 0 de su carretera: ahora no recibe ninguno hasta saber dónde está.
- Las incidencias autonómicas sin identificador de registro recibían uno según su orden en el documento, que cambiaba
  si la fuente los reordenaba: ahora se calcula con sus datos (carretera, PK, posición, sentido, tipo e inicio).
- Un catálogo de cámaras del País Vasco que cambiaba mientras se descargaba (una página que anuncia otro número de
  páginas o de elementos que la primera) se aceptaba a medias: ahora se rechaza y se conserva el anterior.
- La antigüedad de las incidencias de Cataluña y el País Vasco era la de su descarga, aunque el documento fuera de
  hacía una hora: ahora se muestra la de su publicación (para decidir si están al día sigue contando la descarga). El
  resumen de las alertas programadas tiene en cuenta los datos de todas las zonas del trayecto, y los avisos de cortes
  y accidentes muestran la antigüedad de la fuente de sus incidencias.
- `tools\municipios\descargar.ps1` usa una carpeta nueva en cada ejecución, se detiene si falla un paso y solo
  sustituye la lista si está completa.

### Cambiado
- El total del menú de incidencias ya no dice «en la red de la DGT», porque incluye Cataluña y el País Vasco.
- Los límites de Cataluña y del País Vasco son polígonos simplificados en lugar de rectángulos: Perpiñán, Fraga,
  Andorra, Castro Urdiales o Miranda de Ebro ya no reciben el aviso por error.
- `sct.enabled` está activado por defecto y también incluye las incidencias de Cataluña. `euskadi.enabled` ya no
  activa las cámaras municipales de Vitoria-Gasteiz (para eso está `vitoria.enabled`).
- Las incidencias autonómicas que no se pueden actualizar durante 30 minutos se retiran, para no mostrar como vigentes
  accidentes que quizá ya se resolvieron.
- 172 pruebas automáticas, más la prueba de carga (`LoadIT`, bajo demanda). La prueba con datos reales recorre
  también las cámaras de Cataluña y del País Vasco y comprueba que todas sus fuentes funcionan.
- **Documentación para colaboradores**: todo el código, también el privado, tiene Javadoc completo (parámetros,
  valores devueltos, excepciones y campos). `mvn clean javadoc:javadoc` lo comprueba sin admitir ningún aviso y la
  integración continua lo ejecuta en cada cambio. Cada paquete describe sus dependencias permitidas, y
  `CONTRIBUTING.md` indica por dónde empezar según el tipo de cambio.

## [1.6.0] - 2026-12-04

Grupos de favoritos más prácticos y paquete portable. Se publicó junto con la 1.7.0, sin etiqueta propia.

### Añadido
- **Guardar en un grupo desde la ficha de una cámara**: el botón «📁 Guardar en un grupo» permite elegir un grupo
  existente, uno sugerido o uno nuevo para la cámara que se está viendo (si ya era favorita de otro grupo, se mueve).
  «Atrás» vuelve a la cámara.
- **Borrar una cámara sin salir del grupo**: cada cámara de un grupo tiene su botón 🗑; tras confirmar, se vuelve al
  grupo (que desaparece si se queda vacío).
- **Eliminar un grupo entero**: «🗑 Eliminar grupo» sustituye a «Deshacer grupo» y borra el grupo con sus favoritos,
  que también se quitan de las alertas, tras una confirmación que indica cuántos son. Los botones «Deshacer grupo» de
  mensajes anteriores siguen funcionando como antes.
- `run.bat` usa el Java de una carpeta `runtime` si existe, para poder llevar el bot a otro PC con Java incluido.

### Cambiado
- Si la carpeta del bot tiene una ruta muy larga, las conexiones internas del cliente HTTP usan una carpeta corta en
  `%LOCALAPPDATA%\VistaVial\tmp`.
- La pantalla de elegir grupo para una sola cámara o un favorito ya no muestra «paso 2 de 2», y al guardar una sola
  cámara la confirmación dice «Guardado en «Grupo»».
- 114 pruebas automáticas.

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
- `.dockerignore` excluye la especificación original y otros ficheros con secretos o datos locales.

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

Primera versión, construida a partir de la especificación inicial.

[Sin publicar]: https://github.com/mpitamer/vistavialbot/compare/v1.10.1...HEAD
[1.10.1]: https://github.com/mpitamer/vistavialbot/compare/v1.10.0...v1.10.1
[1.10.0]: https://github.com/mpitamer/vistavialbot/compare/v1.9.1...v1.10.0
[1.9.1]: https://github.com/mpitamer/vistavialbot/compare/v1.9.0...v1.9.1
[1.9.0]: https://github.com/mpitamer/vistavialbot/compare/v1.8.1...v1.9.0
[1.8.1]: https://github.com/mpitamer/vistavialbot/compare/v1.8.0...v1.8.1
[1.8.0]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.8.0
[1.7.1]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.7.1
[1.7.0]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.7.0
[1.5.2]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.5.2
[1.5.1]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.5.1
[1.5.0]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.5.0
[1.4.0]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.4.0
[1.3.1]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.3.1
[1.3.0]: https://github.com/mpitamer/vistavialbot/releases/tag/v1.3.0
