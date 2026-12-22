# Contribuir

[README](README.md) · [Desarrollo](DEVELOPMENT.md) · [Seguridad](SECURITY.md)

Gracias por tu interés en `Notify`. Se agradecen los informes de errores, las propuestas de funciones, las mejoras de documentación y las contribuciones de código.

## 1. Empieza por un Issue

Antes de enviar código, busca en los [Issues existentes](https://github.com/LiuChip/Notify/issues):

- Usa la plantilla de errores para informar de un error.
- Usa la plantilla de funciones para proponer una función.
- Abre un Issue antes de una refactorización grande e indica sus objetivos, exclusiones, riesgos y criterios de aceptación.
- No confirmes planes puntuales de implementación, notas de aceptación en dispositivos ni registros temporales de depuración.
- Si un plan contiene información útil para los usuarios, resume solo sus conclusiones estables en `README.md`, `SECURITY.md` o `CHANGELOG.md`.

GitHub Issues define los requisitos y las prioridades del producto.

## 2. Entorno de desarrollo

Usa Android Studio o una cadena de herramientas Android equivalente. Consulta [DEVELOPMENT.md](DEVELOPMENT.md) para conocer las versiones exactas de JDK, Android SDK, NDK y CMake, así como los pasos de compilación en un equipo limpio. Los teléfonos y emuladores se usan para las comprobaciones de aceptación. No copies datos del dispositivo, registros ADB ni imágenes de emulador al repositorio.

No confirmes `local.properties`, archivos de firma, claves API o de modelos, datos de usuario ni registros con información sensible. La firma de Release debe usar una configuración local no rastreada por Git o secretos de CI.

## 3. Comprobaciones habituales

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Durante el desarrollo habitual, ejecuta pruebas dirigidas al alcance del cambio. No hace falta ejecutar una regresión completa con cada cambio. Consulta la [matriz de aceptación](../../../docs/ACCEPTANCE-MATRIX.md) para conocer los niveles de aceptación y los criterios de Release.

Consulta [DEVELOPMENT.md](DEVELOPMENT.md) para conocer las restricciones de compilación y firma de Release. Si falta la configuración de firma, no consideres el artefacto un paquete formal listo para distribuir.

Si cambias modelos locales, Python, el análisis de documentos, paquetes de herramientas o el procesamiento de notificaciones en segundo plano, indica también en el Issue o pull request:

- Los parámetros de compilación utilizados.
- Si se necesitó un payload local adicional.
- Los resultados de las pruebas JVM y en dispositivo.
- Si se realizaron comprobaciones de aceptación en un dispositivo físico.
- Los riesgos que sigan sin probarse.

## 4. Requisitos de código y arquitectura

- Sigue el estilo oficial de Kotlin y da prioridad a la lógica que pueda probarse de forma unitaria.
- La interfaz no debe gestionar directamente detalles de la base de datos ni de la ejecución de herramientas.
- La aplicación debe volver a comprobar permisos, parámetros y efectos secundarios antes de ejecutar herramientas del Agent. No confíes en que el texto del modelo confirme que una operación tuvo éxito.
- Limita las solicitudes de red, la entrada de archivos, la salida de Python y los registros por tamaño, duración y ciclo de vida.
- Al añadir un campo persistente, considera las migraciones, la compatibilidad con datos antiguos y la reversión ante errores.
- No dupliques un repositorio, cliente LLM o protocolo de herramientas para corregir un problema de una sola pantalla.
- No incluyas claves, endpoints, rutas de dispositivos ni otros secretos en los prompts del sistema.

## 5. Documentación e higiene del repositorio

El repositorio debe contener documentación pública estable y reutilizable:

- `README.md` explica el alcance, el uso, la migración de datos y la compilación, e incluye un índice de idiomas y documentos.
- Al actualizar un documento principal, revisa sus cuatro traducciones en [`docs/translations/`](../README.md) y mantenlas al día.
- `SECURITY.md` para los límites de seguridad y el informe de vulnerabilidades.
- `CONTRIBUTING.md` para las reglas de colaboración.
- `DEVELOPMENT.md` para preparar el equipo de desarrollo y compilar.
- `CHANGELOG.md` para los cambios dirigidos a usuarios.
- `docs/ACCEPTANCE-MATRIX.md` para los requisitos de aceptación en host, emulador, dispositivo físico y Release.
- La licencia, el código de conducta y las plantillas de Issues y pull requests.

No confirmes lo siguiente:

- Android SDK/NDK, imágenes de emulador, imágenes de Docker ni cachés de Gradle.
- `build/`, `.cxx/`, `.externalNativeBuild/`, archivos APK/AAB, informes de pruebas ni capturas temporales.
- Salidas de ADB o Logcat, información real de dispositivos, adjuntos de usuarios ni cuerpos completos de solicitudes API.
- Rutas absolutas específicas del equipo, documentos puntuales de traspaso, planes obsoletos, evidencias de aceptación por lote ni notas personales de trabajo.

Para la limpieza local, prioriza Android Studio o SDK Manager, las funciones de limpieza de Docker o la papelera del sistema. No incluyas en la documentación ni en los mensajes de commit las rutas personales o los datos de dispositivos afectados por una limpieza.

## 6. Commits y pull requests

Los mensajes de commit deben describir el resultado y no el proceso. Por ejemplo:

```text
fix(agent): persist tool result before rendering final answer
docs: clarify local build artifacts and security boundaries
refactor(schedule): introduce unified organized item model
```

Cada pull request debe incluir como mínimo:

- El objetivo del cambio y el Issue relacionado.
- El alcance y las exclusiones conocidas.
- Los comandos de prueba y sus resultados.
- Los efectos sobre los datos, los permisos, la red y la compatibilidad.
- Las comprobaciones de aceptación pendientes. No presentes una prueba aprobada en emulador como si se hubiera aprobado en un dispositivo físico.

## 7. Problemas de seguridad

No publiques claves API, datos personales ni detalles explotables en Issues públicos, pull requests o registros. Sigue el proceso de notificación de [SECURITY.md](SECURITY.md).
