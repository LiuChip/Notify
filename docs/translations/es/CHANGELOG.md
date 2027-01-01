# Registro de cambios

Este registro agrupa los cambios destacados según las categorías de [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). La numeración de versiones sigue estas reglas.

- Los dos primeros números identifican la serie de versiones, actualmente `1.1`. El tercero indica el lote de desarrollo. Cada serie empieza por el lote 1.
- Si vuelves a compilar el mismo lote, conserva el número de versión. Al lote 10 le corresponde `1.1.10` y al siguiente, `1.1.11`.

## [1.1.10]

- Si la agenda está vacía, Hoy muestra un acceso directo a la guía de inicio rápido (Quick start). Puedes ocultarlo y volver a abrir la guía desde Ajustes.
- En **Ajustes → Acerca de** (Settings → About) puedes buscar versiones estables en GitHub. La opción **Código fuente** (Source code) abre el repositorio del proyecto en el navegador.
- Se ha mejorado el contraste del botón «+» junto a los filtros de grupo en los modos claro y oscuro.
- El dibujo del icono de inicio se ha reducido aproximadamente un 10 %. La máscara del sistema y los iconos de notificación se mantienen sin cambios.

## [1.1.9]

- Agenda, Chat, Herramientas y Ajustes son las cuatro pestañas de la nueva barra de navegación inferior. Hoy es ahora un filtro de Agenda.
- En Chat, el reloj de la esquina superior izquierda abre el historial. En la esquina superior derecha, «+» inicia un chat y el lápiz permite cambiar el título. Los títulos personalizados se conservan al enviar nuevos mensajes.

## [1.0]

La primera versión oficial de Notify tiene el valor `1.0` en `versionName` y `10` en el campo `versionCode` de Android. Incrementa el número entero `versionCode` en cada actualización posterior.

### Hoy, Agenda y migración de datos

- Hoy separa los pendientes del día, la vista previa de mañana y las tareas vencidas en días anteriores. Los resúmenes de la noche y de la semana cuentan las tareas y los eventos de hoy y de los últimos siete días según la fecha local.
- Agenda permite consultar borradores, buscar y filtrar por fechas. En ambas pestañas puedes ver los detalles, completar tareas y deshacer eliminaciones. También puedes restaurar elementos desde la papelera más tarde.
- El ID de aplicación cambió de `com.example.qqaihelper` a `com.github.liuchip.notify`. Previsualiza y combina una copia de seguridad. Comprueba los datos y recordatorios antes de retirar la aplicación anterior. Si la versión anterior carece de exportación o tienes una compilación Debug con el mismo ID y otra firma, lee primero la [sección 8 de la guía de desarrollo](DEVELOPMENT.md).
- Se añadió **Settings → Import legacy memos**. Elige `memo_list.txt` si está disponible. Los ZIP antiguos pueden contener claves. No los compartas.

### Capacidades del modelo y límites de las solicitudes

- Las capacidades del catálogo y los ajustes manuales se guardan por separado. Notify avisa antes del envío si una capacidad necesaria figura como no disponible. Cuando se fija un límite de contexto, reserva espacio para la respuesta y recorta turnos completos del historial. Las estimaciones no se incluyen en las estadísticas de uso.

### Seguridad

- Android Keystore protege las claves de los modelos de texto e imagen. Las claves guardadas solo se migran al actualizar la misma instalación con un ID de aplicación idéntico y una firma compatible. Vuelve a introducirlas al migrar entre aplicaciones o cambiar de endpoint. Ajustes oculta las claves guardadas.
- Las API en la nube de Release solo aceptan HTTPS. Se mantienen los servicios de modelos locales. Se restringió el uso compartido de registros y se filtran las URL y los campos sensibles más comunes.
- Se vuelven a comprobar los permisos antes de reintentar notificaciones, ejecutar herramientas y realizar acciones tras la confirmación del usuario. Si el usuario deniega la lectura de un archivo o el envío de un paquete de herramientas, ese turno de conversación no puede volver a intentarlo desde otra ruta.

### Corregido

- El análisis de notificaciones ya no envía otra solicitud al modelo cuando solo ha pasado tiempo. El contexto se vuelve a comprobar si se supera una fecha límite o cambian datos relacionados.
- Se leen de las notificaciones del sistema Android el texto expandido, varios mensajes y la información disponible del remitente.
- Las tareas vencidas e incompletas siguen apareciendo en agendas, búsquedas y organización con IA. Durante la actualización se restauran las tareas vencidas que una versión anterior archivó automáticamente, sin cambiar las decisiones de archivo manual.

### Eliminado

- Se eliminó la recepción de mensajes mediante Webhook en la red local y sus ajustes. Al iniciar, la aplicación borra los interruptores, puertos y tokens antiguos. El servicio de modelos local sigue escuchando únicamente en la dirección loopback del dispositivo.

### Documentación e higiene del repositorio

- Se actualizó el nombre del producto a Notify en las descripciones del módulo de modelos locales y en los scripts de compilación. También se documentó la finalidad de compatibilidad de las antiguas rutas de almacenamiento público.
- `README.md` incluye un índice de idiomas, un resumen de funciones e instrucciones de migración. Los documentos principales están disponibles en inglés, japonés, coreano y español. Consulta los requisitos y el progreso en [GitHub Issues](https://github.com/LiuChip/Notify/issues).
- Se corrigió `SECURITY.md` para añadir el proceso de notificación de vulnerabilidades y los límites de seguridad de claves API, adjuntos, paquetes de herramientas, Python, red y versiones. Se quitó el texto de la guía de contribución que se había copiado allí por error.
- Se amplió `CONTRIBUTING.md` para aclarar la función de los Issues y pull requests frente a la documentación duradera, y para indicar que Android SDK, emuladores, Docker, cachés de Gradle, registros ADB y artefactos de compilación no deben confirmarse.
- Se eliminaron planes históricos, evidencias de aceptación por lote, capturas de dispositivos, notas de traspaso y documentos puntuales de auditoría del Agent. Las tareas detalladas de implementación corresponden a GitHub Issues o pull requests. La documentación pública solo debe conservar conclusiones estables.
- Se añadió `tools/README.md` con descripciones de las comprobaciones del código y herramientas auxiliares de compilación que siguen en uso. Los materiales experimentales de compilación y de dispositivos físicos dejaron de mantenerse como documentación pública del proyecto.
- Se amplió `.gitignore` para cubrir directorios de compilación Android, Gradle y nativos, APK/AAB, registros y materiales locales de aceptación.

### Corregido

- **Revisión de scripts de herramientas largos** — Ahora se puede desplazar el texto descriptivo y el código fuente de las herramientas. La casilla de revisión y los botones para rechazar o aprobar ya no quedan fuera del diálogo.
- **URL de solicitudes de chat** — Al guardar una URL base de versión como `/v1`, las solicitudes de mensajes y análisis de agenda ahora añaden `/chat/completions` automáticamente, sin tener que volver a guardar los ajustes. Una URL completa no se concatena dos veces. Los errores de agenda ahora distinguen entre configuración, red, estado HTTP y formato de respuesta, en vez de indicar erróneamente que el análisis terminó.
- **Fechas en chino y creación manual** — Se interpretan números chinos en expresiones como «reunión mañana a las cinco de la tarde». Se redujeron los análisis de agenda accidentales cuando un mensaje solo menciona una fecha o actividad. Los botones para guardar y los avisos de validación permanecen al final de los formularios de creación y edición, sin desaparecer al desplazarlos.

### Añadido

- **Instalación de pip en tiempo de ejecución para paquetes de herramientas** — La IA puede solicitar ruedas de Python puro y dependencias transitivas de PyPI, con confirmación para cada solicitud, para usarlas en herramientas revisadas. «Herramientas → Administración de dependencias de Python» permite instalarlas manualmente, consultar sus versiones y eliminarlas. Se admiten restricciones de versión, reversión tras un fallo y un comando controlado `pip install` en el terminal. Es necesario reconstruir un paquete de intérprete ARM64 que incluya pip. No se admiten extensiones nativas ni compilaciones desde el código fuente.
- **Permisos de herramientas en el chat con IA** — Se añadieron consultas de agenda y, tras la confirmación, cambios o eliminaciones. Se admiten espacios de trabajo por sesión, creación e importación de paquetes de herramientas ZIP, ejecución tras revisión, envío de versiones nuevas, cálculos restringidos en Python, comprobación sin conexión de dependencias y un terminal de solo lectura. Todos los permisos, excepto el de crear agendas, están desactivados de forma predeterminada. Para ejecutar Python, el intérprete debe incluirse durante la compilación.
- **Llamadas nativas a herramientas en el chat con IA** — El modelo elige `create_schedule` en vez de que la aplicación prediga las llamadas según palabras clave. Se admiten horas concretas, eventos de todo el día y eventos de varios días. La aplicación valida y guarda el evento y después devuelve el resultado real mediante `tool_call_id`. El permiso para crear agendas se puede desactivar en la página Herramientas. Despliega «Proceso del modelo» para revisar las llamadas y los resultados de ejecución.
- **➕ Creación visible de elementos de agenda** — La acción «Nuevo», situada arriba a la derecha en la página Agenda, ahora crea un elemento visible en vez de un contenedor de evento vacío e invisible. Después de guardar, aparece en la lista y se rechazan las horas pasadas.
- **🧭 Interfaz principal con cinco pestañas** — Hoy, Agenda (con el acceso a borradores en esta misma página), Chat con IA, Herramientas y Ajustes. La navegación inferior usa iconos lineales coherentes.
- **💬 Página independiente de chat con IA** — Guarda conversaciones de varios turnos y permite cambiar de modelo, enviar mensajes, editar con una pulsación larga y volver a generar, o retirar los turnos posteriores que dependan de uno anterior. El estado de razonamiento, el contexto, la lectura de archivos y otros detalles del proceso se pueden contraer. No se fuerza la visualización del texto completo de la cadena de razonamiento.
- **📎 Adjuntos de archivos de texto en el chat** — Tras seleccionar un archivo, se pueden leer archivos de texto habituales de hasta 512 KiB y previsualizarlos antes de enviar la solicitud. El nombre y el contenido del archivo se guardan en la conversación local.
- **🔎 Administración de modelos en la nube** — Permite probar el endpoint API actual y recuperar, buscar y agrupar automáticamente modelos mediante una API `/models` compatible con OpenAI. Los endpoints y las claves no se incluyen en el código fuente, los recursos ni las pruebas.
- **🔐 Acceso a la administración de permisos** — Permite solicitar permisos de ejecución para notificaciones, micrófono y calendario, y abrir los ajustes Android para el acceso a notificaciones, las alarmas exactas y el permiso de ventanas superpuestas.
- **🗑️ Eliminación directa de herramientas** — Permite eliminar del catálogo paquetes de herramientas instalados por el usuario y sus versiones asociadas sin habilitar los permisos de ejecución del Agent. Las herramientas integradas siguen protegidas.

### Cambiado

- Se unificaron los iconos adaptables del launcher en Android 8 y versiones posteriores con las imágenes de sistemas antiguos mediante el mismo diseño de tarjetas de mensajes de Material 3.
- Se armonizaron la configuración del modelo local y los registros de diagnóstico con los roles de color y el estilo de tarjeta compartido de Material 3, respetando los temas claro y oscuro del sistema.
- Se miden por separado la conexión con el modelo de texto, la primera salida, los siguientes periodos de inactividad y el tiempo total de solicitud. El temporizador de inactividad comienza al recibir un fragmento de razonamiento, respuesta o llamada a herramienta. Si el modelo se desconecta o informa de una generación incompleta, una respuesta parcial ya no se considera completa.
- El tamaño de las solicitudes de chat se calcula en bytes UTF-8 reales. Al superar el límite, se eliminan los turnos completos más antiguos del historial y se conservan la pregunta actual, las llamadas a herramientas de este turno y sus resultados. Si la solicitud sigue siendo demasiado grande, se pide al usuario que acorte el texto.
- Tras cambiar el endpoint del modelo o borrar una clave, el filtrado de notificaciones, el análisis de agenda y el aprendizaje de herramientas usan la nueva configuración en la siguiente solicitud.

- **🎙️ Entrada de audio y Whisper local** — Admite permiso de micrófono bajo demanda, grabaciones temporales privadas, selección WAV/M4A, un modelo Whisper base sin conexión verificado con SHA-256 y transcripción en la nube tras el consentimiento explícito. Todos los resultados se previsualizan primero.
- **📄 Analizadores de PDF/XLSX para producción** — Las dependencias de Python puro con versiones fijadas se incluyen en el paquete, se verifican y se extraen a un directorio privado. Los formatos de documento conocidos ya no recurren al aprendizaje de scripts generativos.
- **🖼️ Límites de seguridad para imágenes** — Se muestra el destino del servicio antes de reconocer una imagen. El reconocimiento no inserta datos en el contexto de agendas o perfiles. El usuario debe elegir explícitamente las herramientas de imagen revisadas y sus resultados siguen previsualizándose.
- **🔐 Ruta de análisis unificada local y en la nube** — Ambos proveedores de modelos comparten `LlmClient` y `AnalysisCoordinator`. El contexto incluye todas las agendas vigentes y los perfiles confirmados. Se eliminó la antigua preferencia de tres niveles de modo.

- La aplicación actualiza `models.json` desde los orígenes remotos configurados y lo almacena en caché durante seis horas. Sin conexión, utiliza la caché o el catálogo integrado.
- El catálogo del repositorio incluye Qwen2.5 de 0.5B, 1.5B y 3B, Qwen3 0.6B, MiniCPM4 0.5B y DeepSeek-R1 1.5B. Las descargas e instalaciones deben respetar el límite total de 300 MB de la aplicación.
- **❓ Guía para elegir un modelo** — Se añadió al diálogo de descarga el botón «¿Cómo elijo?», con recomendaciones según la memoria del teléfono, descripciones de los modelos y consejos para el primer uso.

### Seguridad y privacidad

- La grabación solo comienza tras una acción explícita del usuario y la concesión del permiso `RECORD_AUDIO`. Antes de subir audio para transcripción en la nube, se vuelve a confirmar el destino. Solo se aceptan archivos de modelo que coincidan con una suma SHA-256 fija.
- Se actualizó el README para distinguir los límites de aprobación humana del procesamiento sin conexión, la transcripción en la nube, el reconocimiento de imágenes, el análisis de documentos y las herramientas creadas por usuarios.

### Cambiado

- **🔧 Plantillas de prompt JNI configurables** — `llm_jni.cpp` ya no fija el formato Qwen en el código. Ahora lee campos opcionales de `config.json` del complemento:
  - `prompt_template`, que incluye un prompt de sistema con los marcadores `{system}` y `{user}`.
  - `prompt_template_no_system`, sin prompt de sistema y con el marcador `{user}`.
  - `eos_token`, marcador de fin cuyo valor predeterminado es `<|im_end|>`.
  - Si faltan estos campos, la implementación usa el formato Qwen2.5 ChatML para mantener la compatibilidad completa con complementos antiguos. Los modelos con otros formatos de conversación, como `<｜User｜>` de DeepSeek, pueden declarar su plantilla en el complemento.

### Corregido

- **🧠 Desbordamiento del presupuesto de tokens en modelos de razonamiento (DeepSeek-R1 / Qwen3)** — El valor predeterminado de `maxTokens`, 512, podía consumirse durante el razonamiento y truncar la respuesta final. Además, el texto de razonamiento no se eliminaba de la salida. Se añadió `stripThinking()` en JNI para quitar el contenido `thinking…`. El valor predeterminado de `maxTokens` subió de 512 a **2048** y el máximo de 4096 a **8192**.

### Documentación y atribución

- Esta versión incluye modificaciones independientes sustanciales del proyecto original. Se conservan los avisos de copyright del proyecto original y las declaraciones de licencia de terceros. Estas modificaciones no implican que los autores o proyectos upstream hayan revisado, patrocinado ni avalado este proyecto.

---

> Primera versión formal de Notify. Los registros históricos de versiones heredados del proyecto anterior permanecen en el historial de Git.
