# Política de seguridad

[README](README.md) · [Desarrollo](DEVELOPMENT.md) · [Contribuir](CONTRIBUTING.md)

## Informar de una vulnerabilidad

No publiques claves API, tokens de acceso, datos de firma, notificaciones o conversaciones reales, adjuntos, horarios, scripts explotables ni pasos completos de reproducción en Issues públicos, pull requests, capturas o registros.

Usa la [notificación privada de vulnerabilidades de GitHub](https://github.com/LiuChip/Notify/security/advisories/new). Si no está disponible, contacta con el mantenedor de forma privada y elimina datos sensibles de cualquier descripción pública.

Incluye la versión o el commit afectado, la versión de Android, los pasos mínimos para reproducir, el impacto y registros anonimizados. No incluyas credenciales ni datos personales.

## Datos y credenciales

- Las claves API, los secretos de endpoints, los filtros y los datos del usuario deben permanecer en el dispositivo.
- No escribas credenciales en código, recursos, pruebas, Issues, pull requests ni mensajes de commit.
- Las copias, registros, solicitudes a modelos, adjuntos y espacios de trabajo pueden contener información sensible.
- Revisa cuentas, notificaciones, rutas locales, identificadores de dispositivos y marcas de tiempo antes de compartir.

Las claves de los modelos de texto e imagen se cifran con una clave AES de Android Keystore y se guardan en preferencias privadas de la aplicación. No se incluyen en las copias de horarios. Los nombres de endpoint y modelo siguen almacenados localmente en texto claro, así que no pongas credenciales en una URL. Hay que volver a configurar credenciales tras reinstalar o cambiar la identidad de la aplicación.

## Permisos y herramientas

Solicita permisos de Android al iniciar la función correspondiente y vuelve a verificarlos antes de cada acción sensible. Los permisos del sistema, los ajustes de la aplicación, los permisos del Agent y la revisión de herramientas de terceros son controles separados.

Las herramientas de terceros se ejecutan con los permisos de la aplicación. La revisión no crea un sandbox del sistema operativo. Limita Python, la instalación de paquetes, el acceso a archivos, el procesamiento de documentos, el tiempo, el tamaño de salida y el espacio en disco.

## Red y Release

Las solicitudes a modelos en la nube de Release usan HTTPS y no siguen redirecciones automáticamente. Las excepciones HTTP de Debug se limitan a pruebas locales de loopback. No registres encabezados Authorization completos, cuerpos de solicitudes, endpoints privados ni contenido del usuario.

Antes de publicar, revisa el contenido del APK/AAB para detectar credenciales, datos de prueba, registros de dispositivos y archivos de depuración innecesarios. No incluyas pesos de modelos, SDK, imágenes de emuladores ni cachés en Git. Indica explícitamente las comprobaciones de seguridad que no se hayan ejecutado.
