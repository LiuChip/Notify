# Contribuir

[README](README.md) · [Desarrollo](DEVELOPMENT.md) · [Seguridad](SECURITY.md)

Se aceptan informes de errores, propuestas de funciones, mejoras de documentación y contribuciones de código.

## Empieza por un Issue

Busca en los [Issues existentes](https://github.com/LiuChip/Notify/issues) antes de crear uno. Usa las plantillas de errores o funciones. Los cambios grandes deben indicar objetivos, exclusiones, riesgos y criterios de aceptación.

El Issue define los requisitos y la prioridad. No confirmes planes temporales, registros o capturas de dispositivos, rutas locales ni notas privadas de traspaso. Traslada a la documentación principal solo las conclusiones estables y útiles a largo plazo.

## Comprobaciones de desarrollo

Usa las versiones y la configuración de [DEVELOPMENT.md](DEVELOPMENT.md). En el trabajo normal, ejecuta las pruebas relacionadas con el cambio.

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Si un cambio afecta a Python, herramientas, documentos, notificaciones, permisos o modelos locales, indica las opciones de compilación, los resultados de prueba, si se usó un dispositivo físico y qué falta comprobar.

## Código y mantenimiento del repositorio

- Mantén la lógica de negocio comprobable sin construir todo el grafo de la aplicación cuando sea posible.
- La interfaz no debe crear repositorios de base de datos ni ejecutores de herramientas directamente.
- La aplicación vuelve a comprobar permisos, parámetros y efectos antes de ejecutar una herramienta del Agent.
- Establece límites para solicitudes de red, archivos, salida de Python y almacenamiento.
- Considera la migración y la recuperación de errores en cada cambio de esquema persistente.
- No confirmes configuración local, material de firma, claves API, pesos de modelos, SDK, resultados de compilación, registros de dispositivos, datos del usuario ni evidencias temporales de aceptación.

Los pull requests deben indicar el Issue, el alcance, los comandos y resultados de prueba, los efectos sobre datos y permisos, y los casos de aceptación pendientes. No presentes un resultado del emulador como si fuera una prueba física.
