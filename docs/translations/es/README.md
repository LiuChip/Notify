# Notify

[简体中文](../../../README.md) · [English](../en/README.md) · [日本語](../ja/README.md) · [한국어](../ko/README.md) · **Español**

Notify es un asistente ligero para Android centrado en las notificaciones. Guarda de forma predeterminada en el dispositivo las agendas, tareas, notas y conversaciones, y ayuda a organizar la información con un modelo de IA elegido por el usuario.

## Alcance del proyecto

- Los datos del usuario se guardan de forma predeterminada en el dispositivo. Las solicitudes a modelos en la nube y las acciones de herramientas requieren configuración y autorización del usuario.
- La aplicación se centra en capturar notificaciones, gestionar agendas y tareas, crear recordatorios y organizar información con IA. No pretende convertirse en una plataforma general de gestión de proyectos o automatización.
- El nombre visible es `Notify` y el `applicationId` de Android es `com.github.liuchip.notify`. El paquete del código Kotlin sigue siendo `com.example.qqaihelper` para evitar cambios de rutas no relacionados.
- La primera versión oficial de Notify es la **1.0** (`versionCode` de Android `10`). Consulta las reglas de numeración y las novedades en el [registro de cambios](CHANGELOG.md).
- Cada APK y AAB de Release debe tener como máximo 100.000.000 bytes. El almacenamiento de la aplicación, los modelos, la base de datos, los adjuntos, el runtime y la caché tiene un límite total de 300.000.000 bytes. Los paquetes de herramientas del usuario y sus dependencias específicas se miden por separado.

## Funciones

### Notificaciones y agenda

- Captura notificaciones de las aplicaciones elegidas por el usuario, con filtros, historial de procesamiento y reintentos seguros.
- Organiza una notificación en uno o varios candidatos de agenda, tarea o nota para que se revisen por separado.
- Aplica reglas de datos compartidas a agendas, tareas y notas, con historial de origen y cambios, recordatorios, subtareas y recuperación desde la papelera.
- Las cinco pestañas son Hoy (Today), Agenda (Schedule), Chat con IA (AI Chat), Herramientas (Tools) y Ajustes (Settings). Las tareas sin fecha límite requieren un recordatorio único o recurrente.
- Hoy muestra primero los eventos y las tareas pendientes del día. Cuando no queda nada pendiente, se despliega la agenda de mañana. Las tareas vencidas en días anteriores se muestran por separado. Los resúmenes de la noche y de la semana cuentan las tareas que vencen y los eventos que terminan hoy y en los últimos siete días según la fecha local.
- Agenda permite consultar borradores, buscar y filtrar por fechas. En Hoy y Agenda puedes abrir los detalles, marcar tareas como completadas y deshacer eliminaciones. También puedes recuperar elementos más tarde desde la papelera de Ajustes.
- Permite importar y exportar archivos iCalendar estándar. La base de datos de la aplicación sigue siendo la fuente de datos interna.

### Chat con IA y entrada de contenido

- Admite endpoints de modelos compatibles con OpenAI, conversaciones locales y asignaciones opcionales de modelo por tarea.
- En los ajustes del modelo en la nube puedes consultar las capacidades de `/models` y ajustar el uso de herramientas, la transmisión de respuestas, el protocolo y los límites de contexto y salida. Confirma por separado la compatibilidad con imágenes y archivos antes de enviarlos.
- El Agent usa llamadas nativas del modelo a herramientas para gestionar agendas, recordatorios, consultas y herramientas. La aplicación vuelve a comprobar permisos y estado antes de ejecutar.
- Permite compartir texto, imágenes y archivos desde otras aplicaciones de Android y revisar los adjuntos antes de enviarlos.
- Muestra el número de llamadas al modelo y el uso de tokens. Solo considera exactos los tokens que devuelve el proveedor.
- El módulo opcional `localllm` ofrece modelos locales. Los pesos no se incluyen normalmente en el APK principal. La descarga y descompresión de modelos cuentan para el límite total de 300 MB. Algunos modelos del catálogo pueden superar el espacio restante.

### Herramientas y protección de datos

- Permite importar, revisar, activar, desactivar y eliminar paquetes de herramientas del usuario. El código de terceros usa los permisos de la aplicación y no cuenta con un sandbox del sistema operativo.
- Ofrece puntos de acceso controlados para Python y el procesamiento de documentos. El runtime de Python y los modelos grandes se inicializan cuando hacen falta.
- Permite previsualizar y restaurar copias completas, recuperar elementos eliminados y migrar datos entre dispositivos. Las claves API, los secretos de endpoints y las autorizaciones de terceros no se trasladan en las copias ordinarias.
- Las operaciones de archivos y almacenamiento respetan el límite de 300 MB de datos de la aplicación. Al superar el límite, se prioriza la caché eliminable y se conservan los datos del usuario.

## Migrar datos anteriores

- La aplicación anterior (`com.example.qqaihelper`) y Notify pueden coexistir. Exporta una copia de seguridad desde la aplicación anterior. En Notify, abre **Settings → App backup and transfer → Preview and restore** y elige combinar los datos. Conserva la instalación anterior y la copia hasta comprobar los datos y recordatorios, volver a conceder permisos y configurar las claves.
- Para migrar solo las notas, abre **Settings → Import legacy memos** y elige `memo_list.txt` si está disponible. Los ZIP antiguos pueden contener claves. No los compartas.
- Si la versión anterior carece de una opción de exportación o tienes una compilación Debug con el mismo ID de aplicación y otra firma, consulta primero la [sección 8 de la guía de migración](DEVELOPMENT.md). Comprueba que la copia de seguridad funcione antes de desinstalar o borrar datos.

## Privacidad y permisos

El acceso a notificaciones, su visualización, las alarmas exactas, el micrófono, las consultas de aplicaciones y las herramientas del Agent pueden requerir que el usuario los active o confirme. Los permisos necesarios dependen de la función y de la versión de Android.

No incluyas claves API, secretos de endpoints ni datos personales de la aplicación en el código fuente, los datos de prueba, los registros o los Issues públicos. Las copias, los adjuntos, las notificaciones y los espacios de trabajo de herramientas pueden contener información sensible. Consulta [SECURITY.md](SECURITY.md) para conocer los límites de datos y cómo informar de vulnerabilidades.

## Compilar desde el código fuente

La cadena actual usa JDK 21, Gradle Wrapper, Android API 37, NDK 27.2.12479018 y CMake 3.22.1. Consulta [DEVELOPMENT.md](DEVELOPMENT.md) para preparar un equipo de desarrollo limpio, firmar y ejecutar pruebas.

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Durante el desarrollo normal, ejecuta solo las pruebas afectadas por el cambio. Las regresiones más amplias se reservan para lotes de Release terminados, integraciones necesarias o solicitudes explícitas. El desarrollador debe designar el dispositivo físico para las pruebas. Los resultados del emulador no cubren las políticas de segundo plano de cada fabricante.

## Estructura del repositorio

```text
app/src/main/java/com/example/qqaihelper/
├── agent/       # Ejecuciones del Agent, protocolo de herramientas e interfaces Python
├── ai/          # Proveedores de modelos, análisis y decisiones
├── data/        # Grafos de capacidades, SQLite, repositorios y migraciones
├── input/       # Entrada de audio, imágenes y archivos
├── reminder/    # Programación y recuperación de recordatorios
├── tools/       # Paquetes de herramientas, revisión de importaciones y adaptadores de documentos
└── ui/          # Activities, fragments, ViewModels e interacciones
localllm/        # Módulo opcional de modelos locales
tools/           # Scripts reproducibles de comprobación y apoyo a la compilación
docs/            # Matriz de aceptación estable y traducciones de documentos principales
```

## Documentación del proyecto

| Documento | Contenido |
| --- | --- |
| [DEVELOPMENT.md](DEVELOPMENT.md) | Herramientas, compilación y preparación de Release |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Proceso de contribución y requisitos de código |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | Normas de convivencia y colaboración |
| [SECURITY.md](SECURITY.md) | Límites de seguridad e informes de vulnerabilidades |
| [CHANGELOG.md](CHANGELOG.md) | Historial de versiones para usuarios |
| [docs/ARCHITECTURE.md](../../../docs/ARCHITECTURE.md) | Responsabilidades de AppGraph y los grafos de capacidades |
| [Matriz de aceptación](../../../docs/ACCEPTANCE-MATRIX.md) | Aceptación en host, emulador, dispositivo físico y Release |
| [GitHub Issues](https://github.com/LiuChip/Notify/issues) | Requisitos del producto y estado de las tareas |

Los planes de implementación, registros temporales de depuración, capturas de dispositivos, rutas específicas del equipo y notas privadas de traspaso no son documentación pública del producto y no deben confirmarse en Git.

## Licencia

Notify se distribuye bajo la licencia [GPL-3.0](../../../LICENSE). Consulta el código correspondiente y los archivos de licencia incluidos para conocer las licencias de componentes y runtimes de terceros.
