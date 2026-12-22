# Política de seguridad

[README](README.md) · [Desarrollo](DEVELOPMENT.md) · [Contribuir](CONTRIBUTING.md)

## 1. Informar de un problema de seguridad

No publiques en Issues públicos, pull requests, capturas ni registros ninguno de estos elementos:

- Claves API, tokens de acceso o información de firma.
- Notificaciones, conversaciones, adjuntos o agendas personales reales.
- Solicitudes, rutas o scripts que permitan explotar directamente una vulnerabilidad.
- Detalles completos para reproducir una vulnerabilidad que todavía no se haya corregido.

Se recomienda usar el [informe privado de vulnerabilidades de GitHub](https://github.com/LiuChip/Notify/security/advisories/new). Si no está disponible, contacta primero con las personas mantenedoras por un canal privado al que tengan acceso. Limita las descripciones públicas a observaciones anonimizadas.

El informe debe incluir:

1. La versión o el commit afectados.
2. La versión de Android, la información del dispositivo o emulador y los parámetros de compilación necesarios.
3. Los pasos mínimos para reproducir el problema.
4. El impacto y las posibles formas de explotación.
5. Registros o capturas sin claves ni datos personales.

## 2. Límites de datos y credenciales

- Los endpoints API, las claves, las reglas de filtrado y los datos del usuario deben permanecer en el dispositivo.
- Nunca incluyas claves en el código Kotlin, los recursos, los fixtures de pruebas, los Issues, los pull requests ni los mensajes de commit.
- No escribas solicitudes completas a modelos, contenido de adjuntos, notificaciones ni espacios de trabajo de herramientas en registros públicos.
- Los archivos ZIP exportados, los registros de depuración y la salida de herramientas pueden contener información sensible. Trátalos como archivos privados.
- Antes de compartir materiales de aceptación de un dispositivo físico, elimina cuentas, notificaciones, rutas de archivos, identificadores del dispositivo e información de la cronología.

Las claves API de los modelos de texto e imagen se cifran con una clave AES de Android Keystore y se guardan en preferencias privadas de la aplicación. AES-GCM verifica el propósito de cada clave y su endpoint asociado. Las copias de seguridad de agendas no incluyen estas credenciales. Los nombres de endpoints y modelos se siguen guardando localmente en texto claro, así que no incluyas credenciales en las URL. La clave del servicio de audio se usa solo para la solicitud en curso.

Después de una actualización, la aplicación intenta migrar las credenciales antiguas al iniciarse. Primero verifica que pueda descifrar el texto cifrado y después sustituye el valor en texto claro mediante una única escritura de preferencias. Si Keystore no está disponible, conserva la configuración anterior e intenta migrarla de nuevo en un inicio posterior. Si no puede leer un valor cifrado existente, la aplicación no recurre al valor antiguo en texto claro. Desbloquea el dispositivo y vuelve a introducir la clave si es necesario. Debes volver a configurar las credenciales después de cambiar de dispositivo, reinstalar la aplicación o cambiar el applicationId.

La configuración de modelos no rellena una clave guardada en el campo. Si se mantienen el protocolo, el host y el puerto, se puede dejar vacío el campo de clave para reutilizar la guardada. Al cambiar el endpoint, vuelve a introducir la clave. Para eliminar una credencial, selecciona la opción de quitarla en los ajustes del modelo de texto y guarda, o cambia el modelo de imagen independiente para que vuelva a heredar la configuración.

## 3. Permisos y capacidades de alto riesgo

La aplicación puede solicitar acceso a notificaciones y red, micrófono, calendario, alarmas exactas, servicios en primer plano, ventanas superpuestas, inicio tras el arranque y consulta de aplicaciones instaladas. Los permisos deben:

- Solicitarse cuando el usuario inicie la función correspondiente.
- Volver a comprobarse antes de cada operación sensible.
- Tener su propósito y el efecto de desactivarlos explicados en Ajustes.
- No eludirse mediante texto generado por el modelo ni rutas de acceso ocultas.

Los permisos del sistema Android, los interruptores de la aplicación, los permisos de las herramientas del Agent y la revisión de scripts de terceros se comprueban por separado. Cuando una notificación entra en la cola de procesamiento, antes de cada intento de análisis con el modelo se vuelven a comprobar la autorización del listener del sistema, el interruptor de la aplicación, el intervalo horario y las reglas de origen. El Agent vuelve a comprobar el permiso pertinente al mostrar una herramienta, enviar una llamada y recibir la confirmación del usuario. Antes de ejecutarse, las herramientas de documentos también comprueban que estén habilitadas y que el tipo de archivo sea compatible. Los scripts de terceros requieren un registro de aprobación y que el interruptor global esté activado.

Una denegación se aplica durante el turno actual. Si el usuario deniega la lectura de un archivo, ese mismo archivo no puede leerse durante el turno mediante el terminal, Python ni una herramienta de documentos. Si deniega el envío de un paquete de herramientas, la aplicación no puede volver a intentarlo durante ese turno desde otra ruta de envío. Revocar un permiso bloquea las operaciones posteriores, aunque no puede retirar datos que ya se hayan enviado a un servicio remoto.

## 4. Seguridad de red

- Usa HTTPS de forma predeterminada.
- No uses proveedores API no confiables en producción.
- No imprimas URL completas, encabezados Authorization ni cuerpos de solicitudes en registros públicos.
- Limita cualquier excepción de HTTP en texto claro necesaria para desarrollo local a una dirección local explícita y a escenarios Debug.
- Durante las pruebas de conexión de endpoints, no escribas claves de usuario en el repositorio ni en los informes de pruebas.

Las solicitudes a modelos en la nube, la búsqueda de modelos y las pruebas de conexión de Release requieren HTTPS y no siguen redirecciones automáticamente. La configuración de seguridad de red del sistema mantiene una excepción de loopback para el servicio HTTP del modelo integrado en `127.0.0.1`. Las compilaciones Debug también permiten un servicio local en `127.0.0.1` o `localhost`. Usa solo datos sintéticos. La configuración de seguridad de red restringe a los clientes que la respetan, pero no aísla los scripts de terceros.

Al escribir y compartir registros se filtran campos de credenciales comunes y URL. Las excepciones solo registran su tipo. Al compartir se crea una instantánea independiente que contiene como máximo las 2.000 líneas más recientes. La anonimización no puede identificar todos los tipos de información personal, así que revisa la instantánea antes de compartirla.

## 5. Herramientas, Python y archivos

- Los paquetes de herramientas importados por el usuario deben revisarse antes de poder activarlos.
- Las herramientas se ejecutan con los permisos de la aplicación. La revisión no crea un sandbox del sistema operativo.
- No confundas las rutas arbitrarias, una shell root, Bash completo o Termux con capacidades predeterminadas de la aplicación.
- Python, pip, la lectura de archivos y el análisis de documentos necesitan límites de tiempo, tamaño, salida y disco.
- Pasa los archivos y las imágenes mediante adjuntos o espacios de trabajo administrados por la aplicación. No permitas que el modelo acceda libremente a rutas del teléfono.
- La salida de las herramientas y los paquetes de dependencias pueden contener contenido malicioso. Revisa su origen y manifest antes de ejecutarlos.

## 6. Dependencias y versiones

- Fija las versiones de las dependencias de terceros y conserva sus licencias correspondientes.
- Antes de publicar, inspecciona los APK/AAB en busca de claves, datos de prueba, registros de dispositivos y archivos de depuración innecesarios.
- Los pesos de modelos locales, Android SDK, imágenes de emulador, imágenes de Docker y cachés de compilación no deben incluirse en Git.
- Si una dependencia, modelo o herramienta de compilación presenta un problema de seguridad, registra en un Issue o pull request la conclusión sobre su corrección. No subas registros originales que contengan información sensible del entorno.

## 7. Alcance del soporte

Las correcciones de seguridad tienen prioridad en la rama mantenida actualmente y en la versión más reciente. Es posible que las versiones antiguas no reciban una corrección independiente. Cuando sea posible, actualiza a la versión más reciente y vuelve a revisar los permisos, endpoints y estados de los paquetes de herramientas.
