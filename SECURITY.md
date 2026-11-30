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

## Comunicar una vulnerabilidad

No abras una incidencia pública. Usa la opción **Report a vulnerability** de la pestaña *Security* del repositorio en
GitHub o contacta en privado con quien mantenga el proyecto.
