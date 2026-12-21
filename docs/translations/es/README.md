# Notify

[简体中文](../../../README.md) · [English](../en/README.md) · [日本語](../ja/README.md) · [한국어](../ko/README.md) · **Español**

Notify es un asistente ligero para Android centrado en las notificaciones. Guarda de forma predeterminada en el dispositivo los horarios, las tareas, las notas y las conversaciones, y ayuda a organizar la información con el modelo de IA elegido por el usuario.

## Alcance del proyecto

- Las solicitudes a modelos en la nube y las acciones de las herramientas requieren configuración y autorización del usuario.
- La aplicación se centra en capturar notificaciones, gestionar horarios y tareas, crear recordatorios y organizar información con IA.
- El nombre visible es `Notify` y el applicationId de Android es `com.github.liuchip.notify`. El namespace de Kotlin y el paquete del código fuente siguen siendo `com.example.qqaihelper` para evitar cambios de rutas no relacionados.
- Los identificadores de aplicación antiguo y nuevo no comparten los datos automáticamente. Exporta desde la versión antigua, importa y verifica en la nueva, y conserva la instalación antigua hasta completar la revisión.
- Cada APK y AAB de Release debe tener como máximo 100.000.000 bytes. El límite total de la aplicación, modelos, base de datos, adjuntos, runtime y caché es de 300.000.000 bytes. Los paquetes de herramientas del usuario y sus dependencias específicas se miden por separado.

## Funciones

### Notificaciones y horarios

- Captura notificaciones de las aplicaciones seleccionadas por el usuario, con filtros, historial de procesamiento y reintentos seguros.
- Organiza una notificación en uno o varios candidatos de horario, tarea o nota que se pueden revisar por separado.
- Aplica reglas de datos compartidas a horarios, tareas y notas, con historial de origen y cambios, recordatorios, subtareas y recuperación desde la papelera.
- Las cinco secciones principales son Hoy, Horarios y tareas, Chat con IA, Herramientas y Ajustes. Las tareas sin fecha límite requieren un recordatorio único o recurrente elegido por el usuario.
- Permite importar y exportar archivos iCalendar estándar. La base de datos de la aplicación sigue siendo la fuente de datos interna.

### Chat e introducción de contenido

- Admite endpoints de modelos compatibles con OpenAI, conversaciones locales y asignaciones de modelo por tarea.
- El Agent usa llamadas a herramientas nativas del modelo para gestionar horarios, recordatorios, consultas y herramientas. La aplicación vuelve a comprobar permisos y estado antes de ejecutar.
- Permite compartir texto, imágenes y archivos desde otras aplicaciones de Android y revisar los adjuntos antes de enviarlos.
- Muestra el número de llamadas al modelo y el uso de tokens. Solo considera exactos los tokens que devuelve el proveedor.
- El módulo opcional `localllm` ofrece modelos locales. Los pesos no se incluyen normalmente en el APK principal.

### Herramientas y protección de datos

- Permite importar, revisar, activar, desactivar y eliminar paquetes de herramientas del usuario. El código de terceros usa los permisos de la aplicación y no cuenta con un sandbox del sistema operativo.
- Ofrece puntos de acceso controlados para Python y el procesamiento de documentos. El runtime de Python y los modelos grandes se inicializan cuando hacen falta.
- Permite previsualizar y restaurar copias completas, recuperar elementos eliminados y migrar datos entre dispositivos. Las claves API, los secretos de endpoints y las autorizaciones de terceros no se trasladan en las copias ordinarias.
- Las operaciones de archivos y almacenamiento respetan el límite de 300 MB de datos de la aplicación. Al superar el límite, se prioriza la caché eliminable y se conservan los datos del usuario.

## Privacidad y permisos

El acceso a notificaciones, su visualización, las alarmas exactas, el micrófono, las consultas de aplicaciones y las herramientas del Agent pueden requerir que el usuario los active o confirme. Los permisos necesarios dependen de la función y de la versión de Android.

No incluyas claves API, secretos de endpoints ni datos personales de la aplicación en el código, los datos de prueba, los registros o los Issues públicos. Las copias, los adjuntos, las notificaciones y los espacios de trabajo de herramientas pueden contener información sensible. Consulta [SECURITY.md](SECURITY.md) para conocer los límites de datos y cómo informar de vulnerabilidades.

## Compilar desde el código fuente

La cadena actual usa JDK 21, Gradle Wrapper, Android API 37, NDK 27.2.12479018 y CMake 3.22.1. Consulta [DEVELOPMENT.md](DEVELOPMENT.md) para preparar el entorno, firmar y ejecutar pruebas.

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Durante el desarrollo normal, ejecuta solo las pruebas afectadas por el cambio. Las regresiones más amplias se reservan para lotes de Release terminados, integraciones necesarias o solicitudes explícitas. El desarrollador debe designar el dispositivo físico para las pruebas. Los resultados del emulador no cubren las políticas de segundo plano de cada fabricante.

## Documentación del proyecto

| Documento | Contenido |
| --- | --- |
| [DEVELOPMENT.md](DEVELOPMENT.md) | Herramientas, compilación y preparación de Release |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Proceso de contribución y requisitos de código |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | Normas de convivencia y colaboración |
| [SECURITY.md](SECURITY.md) | Límites de seguridad e informes de vulnerabilidades |
| [Matriz de aceptación](../../../docs/ACCEPTANCE-MATRIX.md) | Comprobaciones en host, emulador, dispositivo y Release |
| [GitHub Issues](https://github.com/LiuChip/Notify/issues) | Requisitos y estado de las tareas |

Los planes de implementación, registros temporales, capturas de dispositivos, rutas locales y notas privadas de traspaso no son documentación pública del producto y no deben incluirse en los commits.

## Licencia

Notify se distribuye bajo [GPL-3.0](../../../LICENSE). Consulta el código correspondiente y los archivos de licencia incluidos para conocer las licencias de componentes y runtimes de terceros.
