# Seguridad

## El token del bot

El token de Telegram da control total sobre el bot. Por eso:

- Se guarda solo en `config/application.properties` (excluido de Git) o en la variable de entorno `TELEGRAM_BOT_TOKEN`.
- Nunca aparece en el código, en los registros ni en los mensajes de error.
- Si se filtra (por ejemplo, porque se pegó en un chat o se subió por error), **revócalo**: en Telegram, abre
  [@BotFather](https://t.me/BotFather), envía `/revoke`, elige el bot y copia el token nuevo en la configuración.

## Datos de los usuarios

El bot guarda en SQLite (`data/vistavial.db`) solo lo imprescindible: el identificador numérico de Telegram, las
preferencias, los favoritos, las alertas y un registro de avisos enviados (que se purga a los 90 días). Las ubicaciones
se procesan en memoria y **no se almacenan**.

Cada día se guarda una copia de la base en `data/backups` (configurable con `backup.dir`) y se conservan las 14 más
recientes (`backup.keep`). Contienen los mismos datos, así que se protegen igual: están excluidas de Git y no deben
compartirse.

## Versiones con soporte

Solo la última versión publicada recibe correcciones de seguridad. Para actualizar, sustituye `vistavialbot.jar` por el
de la última versión de *Releases*: la base de datos se migra sola al arrancar.

## Comunicar una vulnerabilidad

No abras una incidencia pública. Usa la opción **Report a vulnerability** de la pestaña *Security* del repositorio en
GitHub o contacta en privado con quien mantenga el proyecto. Es un proyecto mantenido por una sola persona: se
responde en cuanto es posible, normalmente en unos días, y se publica una versión corregida con una nota en el
CHANGELOG.
