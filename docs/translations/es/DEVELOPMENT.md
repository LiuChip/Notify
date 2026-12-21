# Guía de desarrollo

[README](README.md) · [Contribuir](CONTRIBUTING.md) · [Seguridad](SECURITY.md)

Esta guía describe la cadena de herramientas actual. Los Issues de GitHub definen los requisitos y las prioridades del producto.

## Herramientas

| Componente | Versión |
| --- | --- |
| JDK | 21 |
| Gradle Wrapper | 9.6.0 |
| Android Gradle Plugin | 9.4.1 |
| Android SDK | API 37, minSdk 26 |
| Android NDK | 27.2.12479018 |
| CMake | 3.22.1 |

Clona el repositorio Notify y revisa la rama y el árbol de trabajo antes de editar.

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

`local.properties` es configuración local y Git la ignora. No confirmes rutas del SDK, archivos de firma, claves API ni secretos de endpoints.

## Compilación y pruebas

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease
```

En el desarrollo normal, ejecuta solo las pruebas afectadas por el cambio. Las regresiones amplias se reservan para lotes de Release terminados, integraciones necesarias o solicitudes explícitas. La [matriz de aceptación](../../../docs/ACCEPTANCE-MATRIX.md) define los niveles de prueba y los criterios de Release.

La firma de Release no es necesaria para una compilación local. Guarda el material de firma en configuración local protegida o en secretos de CI.

Cada APK y AAB de Release debe tener como máximo 100.000.000 bytes. El almacenamiento total de la aplicación, modelos, base de datos, adjuntos, runtime y caché no debe superar 300.000.000 bytes. Los paquetes de herramientas del usuario y sus dependencias específicas se miden por separado.

Usa un emulador o dispositivo físico designado por el usuario. No enumeres dispositivos para seleccionar un objetivo. Las pruebas en emulador no demuestran el comportamiento de segundo plano de cada fabricante. Marca como pendientes las comprobaciones físicas no realizadas.

## Migración de la identidad de la aplicación

El nombre visible es `Notify` y el applicationId de Android es `com.github.liuchip.notify`. El namespace de Kotlin sigue siendo `com.example.qqaihelper`. Android no transfiere automáticamente los datos entre los applicationId antiguo y nuevo. Exporta desde la instalación antigua, importa y verifica en la nueva y conserva la antigua hasta completar la revisión. Las claves API, secretos de endpoints y autorizaciones de terceros requieren una configuración o revisión aparte. Consulta el [Issue #35](https://github.com/LiuChip/Notify/issues/35).
