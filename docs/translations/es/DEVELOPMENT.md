# Guía de desarrollo

[README](README.md) · [Contribuir](CONTRIBUTING.md) · [Seguridad](SECURITY.md)

Esta guía explica cómo compilar el repositorio desde un equipo de desarrollo limpio. Registra la cadena de herramientas configurada actualmente y utilizada por CI. Actualízala cuando cambien la configuración de Gradle o CI. Los Issues de GitHub definen la dirección y las prioridades del producto.

## 1. Base de compilación actual

La aplicación Android usa las versiones configuradas en el repositorio:

| Componente | Requisito actual |
| --- | --- |
| JDK | 21, igual que en `.github/workflows/android-ci.yml` |
| Gradle | Wrapper 9.6.0, fijado en `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle Plugin | 9.4.1, fijado en `gradle/libs.versions.toml` |
| Android SDK Platform | API 37 para `compileSdk` y `targetSdk` |
| Android NDK | 27.2.12479018, fijado en `app/build.gradle.kts` |
| CMake | 3.22.1, fijado en `app/build.gradle.kts` |
| Python 3 | Necesario para algunas pruebas de empaquetado y comprobación. No es una dependencia de runtime para compilar el APK Android. |

La aplicación tiene `minSdk` 26. Estos valores describen el código actual y no garantizan los requisitos de futuras versiones. Se recomienda instalar Android SDK Platform, NDK y CMake mediante SDK Manager de Android Studio. No reduzcas `compileSdk`, `targetSdk`, NDK ni Gradle para evitar un error de compilación.

Una compilación Debug normal no necesita teléfono ni emulador, imagen de Docker, payload de Termux, pesos de modelos locales ni API Key. `localllm` es un módulo opcional de modelos locales. No descargues ni copies pesos para una compilación normal.

## 2. Obtener el código y configurar el equipo

```bash
git clone --branch dev https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

Si continúas en una rama de desarrollo existente, revisa primero la rama y el árbol de trabajo. Después cambia o crea una rama según indique el Issue de GitHub. No copies al repositorio cachés, SDK, imágenes de emulador ni archivos privados de traspaso de otro equipo.

Antes de la primera compilación, instala Git, JDK 21, Android SDK Platform API 37, NDK 27.2.12479018 y CMake 3.22.1. Puedes usar Android Studio o un Android SDK existente. Gradle Wrapper descargará Gradle 9.6.0 y las dependencias Maven indicadas por el repositorio. La primera compilación necesita red y espacio adicional en disco.

Android Gradle Plugin localiza el SDK mediante SDK Manager o Android Studio. Si el IDE no ha escrito la ruta del SDK, crea `local.properties` en la raíz del repositorio solo para este equipo. Git ignora este archivo.

```properties
sdk.dir=/path/to/Android/Sdk
```

La ruta es solo un ejemplo. Sustitúyela por la ruta real del equipo y no confirmes `local.properties`.

## 3. Compilaciones y comprobaciones habituales

Ejecuta los comandos desde la raíz del repositorio.

```bash
# Comprobar el entorno Java y Gradle
java -version
./gradlew --version

# Pruebas Kotlin/JVM afectadas por el cambio
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'

# Análisis estático de Android
./gradlew :app:lintDebug

# APK Debug
./gradlew :app:assembleDebug

# APK y AAB Release, cada uno sujeto al límite de 100 MB
./gradlew :app:assembleRelease :app:bundleRelease
```

En los push y pull requests dirigidos a `dev` y `master`, CI ejecuta estas comprobaciones y analiza los APK Debug y Release sin firmar. Si tienes Python 3 instalado, puedes reproducir las comprobaciones pequeñas:

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Para una compilación firmada, sustituye la ruta de análisis de Release por la ruta del APK real. Si falla una comprobación, registra el comando completo y el error anonimizado. No publiques registros que contengan rutas del equipo, notificaciones, claves o datos del usuario.

El APK Debug suele encontrarse en `app/build/outputs/apk/debug/app-debug.apk`. Instalarlo en un dispositivo de prueba personal es opcional. El desarrollador debe elegir el dispositivo y verificar que la identidad del paquete sea la esperada. Las pruebas automatizadas y en emulador no sustituyen las comprobaciones físicas de permisos de notificación, límites en segundo plano, enlaces a ajustes del sistema, recuperación tras reinicio o políticas de ahorro de energía del fabricante. Marca como pendientes las pruebas que no se hayan ejecutado.

## 4. Versiones y firma de Release

La primera versión oficial de Notify tiene el valor `1.0` en `versionName` y `10` en el campo `versionCode` de Android. Incrementa el número entero `versionCode` en cada actualización posterior.

- Los dos primeros números identifican la serie de versiones, actualmente `1.1`. El tercero indica el lote de desarrollo. Cada serie empieza por el lote 1.
- Si vuelves a compilar el mismo lote, conserva el número de versión. Al lote 10 le corresponde `1.1.10` y al siguiente, `1.1.11`.

Define la serie con `notifyMajor` y `notifyMinor` en `app/build.gradle.kts`. Actualiza `notifyBatch` una sola vez por lote. El valor de `versionCode` de Android se calcula con la fórmula `notifyMajor * 100000 + notifyMinor * 1000 + notifyBatch`. A la versión `1.1.10` le corresponde el código `101010`. La herramienta de exportación para instalaciones antiguas conserva su versión.

La firma Release no es necesaria para una compilación Debug normal. Los scripts crean la configuración de firma Release solo cuando `local.properties` contiene todos los valores requeridos. En caso contrario, el artefacto Release generado no debe considerarse un paquete formalmente firmado para distribuir. Las claves de configuración son:

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

Proporciona los archivos y contraseñas de firma solo mediante una configuración local segura o secretos protegidos de CI. No confirmes claves, archivos de firma, API Keys ni endpoints privados en el código, Issues, registros, datos de prueba o capturas. No reutilices una ruta de ejemplo de esta guía como configuración real.

Usa una firma compatible en las siguientes versiones oficiales. Comprueba el ID de la aplicación, la versión y el certificado de firma antes de distribuirla. Firma por separado el exportador de la sección 8.

## 5. Payload opcional de Termux/CPython

Una compilación `assembleDebug` normal no requiere `termuxPayloadDir`. Prepara un payload validado por separado únicamente si vas a verificar o compilar una variante que incluya runtime CPython. Debe contener los archivos que exige `app/build.gradle.kts`:

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

Después establece la propiedad local de Gradle `-PtermuxPayloadDir=<payload-directory>`. Compila el payload desde el código fuente u obténlo de forma segura según el Issue o las instrucciones de la herramienta correspondiente. No incluyas payloads de runtime, imágenes de Docker, cachés de compilación ni directorios experimentales en commits ordinarios. `task33CpythonSpike` y `task33NativeLauncherSpike` son interruptores experimentales, no forman parte del desarrollo ni de la publicación habituales.

## 6. Límites de aceptación en dispositivos físicos

Solo hace falta probar en un dispositivo cuando el cambio afecta a su comportamiento. Distingue estos niveles:

- **Pruebas automatizadas/unitarias** para lógica pura, repositorios, protocolos y máquinas de estado.
- **Aceptación en emulador** para diseño de UI, interacciones habituales, flujos de permisos y escenarios reproducibles.
- **Aceptación en dispositivo físico** para fuentes reales de notificaciones, acceso a notificaciones, actividad o congelación en segundo plano, reinicio de la aplicación, entrega de recordatorios y comportamiento específico del fabricante.

Antes de conectar un dispositivo, instalar o desinstalar la aplicación, borrar sus datos o cambiar ajustes del sistema, confirma el dispositivo de destino y el alcance de la operación. No presupongas acceso root. No elimines archivos del usuario ni datos de aplicaciones ajenas. Registra si influyeron listas de excepción para apps congeladas, la pantalla bloqueada, la red, permisos u otras condiciones del entorno. No registres contenido sensible.

## 7. Artefactos, cachés e higiene de datos

Los siguientes elementos son datos locales o generados y no deben confirmarse en Git:

- `local.properties`, material de firma, API Keys y credenciales de endpoints.
- Android SDK/NDK, imágenes de emulador y cachés de Gradle/Maven.
- `build/`, `.gradle/`, `.cxx/`, `.externalNativeBuild/`, APK/AAB e informes de pruebas.
- Registros de dispositivos, muestras de notificaciones o adjuntos, capturas de prueba y bases de datos del usuario.

Los artefactos y cachés suelen estar en directorios ignorados del repositorio o del usuario. Si falta espacio, revisa primero el uso concreto y limpia mediante Android Studio/SDK Manager, Gradle o herramientas de administración del sistema. No ejecutes borrados masivos de alcance ambiguo ni confundas datos del usuario con caché. Limpiar cachés no cambia el código fuente ni las conclusiones de pruebas.

## 8. Identidad de Notify y migración de datos

El nombre visible es `Notify` y el `applicationId` de Android es `com.github.liuchip.notify`. El `namespace` de Kotlin y el paquete fuente siguen siendo `com.example.qqaihelper` para evitar una migración innecesaria de directorios. El repositorio está en `https://github.com/LiuChip/Notify`.

### Migrar desde la aplicación anterior

La aplicación anterior (`com.example.qqaihelper`) y Notify tienen distintos ID de aplicación. Pueden coexistir y Android mantiene sus datos separados. Consulta el [Issue #35](https://github.com/LiuChip/Notify/issues/35).

1. Crea una copia de seguridad en la aplicación anterior y selecciona las categorías necesarias. Se recomienda cifrarla y guardarla fuera del directorio privado de la aplicación. Si no hay una opción de exportación, lee primero la siguiente sección.
2. En Notify, abre **Settings → App backup and transfer → Preview and restore**. Selecciona el archivo y elige **Merge and keep local data**. Si la copia está cifrada, introduce la contraseña. Al seleccionar adjuntos o espacios de trabajo, incluye las conversaciones correspondientes. Revisa las incorporaciones, los conflictos y los elementos omitidos antes de confirmar la restauración.
3. Comprueba los eventos, las tareas, las notas, los borradores, los perfiles, los filtros, las conversaciones y los adjuntos según lo que hayas exportado. Revisa los recordatorios. El formato antiguo 1 excluye las conversaciones y los adjuntos. Vuelve a configurar las claves de API y los secretos de los endpoints, revisa las herramientas y concede los permisos necesarios. Conserva la instalación anterior y la copia hasta completar las comprobaciones. Si la migración falla, evita borrar datos o desinstalar la aplicación anterior.

### Aplicación anterior sin opción de exportación

Para compilar el APK de transición, ejecuta este comando explícitamente en la raíz del repositorio.

```powershell
./gradlew.bat :app:assembleRelease -PlegacyExport=true
```

El comando genera únicamente el APK sin firmar `app/build/legacy-export/outputs/apk/release/app-release-unsigned.apk`. Omite la configuración de firma de Notify. Fírmalo por separado con la clave privada correspondiente al certificado de la aplicación instalada. Comprueba que el ID de aplicación, el certificado y el código de versión permitan actualizarla. **Sin la clave de firma original no puedes actualizar la instalación anterior.** Consérvala y utiliza una copia de seguridad existente o la opción de importar notas descrita más abajo.

**La actualización conserva los datos y sustituye todas las funciones de la aplicación anterior por una pantalla que solo permite exportar.** Exporta eventos, tareas, notas, borradores, perfiles, filtros y preferencias de programación transferibles a partir de una copia de la base de datos y de los ajustes. Si no hay base de datos de agenda, busca notas antiguas en el directorio privado de la aplicación.

El exportador excluye las conversaciones y los adjuntos de forma predeterminada. Para incluirlos, marca «同时导出 AI 对话和附件» (incluir conversaciones con IA y adjuntos). Se excluyen herramientas, espacios de trabajo, autorizaciones y claves. Debes introducir y confirmar una contraseña de al menos 8 caracteres. Si la pierdes, no podrás restaurar la copia. Tras la exportación, sigue los pasos anteriores para previsualizar, combinar y comprobar los datos en Notify.

### Importar solo las notas antiguas

En **Settings → Import legacy memos**, elige `memo_list.txt` si está disponible. Esta opción solo combina las notas y omite los ajustes de los ZIP antiguos. Estos archivos pueden contener claves. Guarda los originales de forma privada y evita subirlos o compartirlos.

### Compilación Debug con el mismo ID de aplicación

Si la compilación Debug instalada usa `com.github.liuchip.notify` y un certificado de firma distinto, no puedes actualizarla directamente a la versión oficial. Primero guarda una copia de seguridad fuera del directorio de la aplicación. Comprueba que se abre, que la contraseña funciona y que incluye los datos necesarios. Si hace falta, prueba a restaurarla en otro dispositivo de prueba. Solo después de comprobar que es recuperable, desinstala la compilación Debug, instala la versión oficial e importa la copia.

## 9. Pruebas dirigidas y aceptación

En el desarrollo normal, ejecuta solo las clases de prueba afectadas. Por ejemplo:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

Si cambias las etiquetas, las acciones o las pantallas que aparecen en la guía de inicio rápido (Quick start), actualiza a la vez `QuickStartSheet.kt` y `values*/quick_start.xml`. Usa `SettingsLink` para los accesos directos a los ajustes y toma los nombres de las pestañas de la barra de navegación inferior. En la compilación para pruebas automatizadas, ejecuta `QuickStartDeviceTest` con `-e guideLanguage zh` y luego con `-e guideLanguage en`. Incluye una prueba en una pantalla estrecha con texto grande y comprueba el destino de cada enlace.

Consulta la [matriz de aceptación](../../../docs/ACCEPTANCE-MATRIX.md) para conocer los niveles de prueba y los criterios de Release. Las pruebas en dispositivos físicos deben esperar a que la persona mantenedora designe un equipo. No selecciones el destino enumerando dispositivos automáticamente. Mantén pendientes los casos que no se hayan ejecutado realmente.
