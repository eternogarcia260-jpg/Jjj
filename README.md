# GestoCam

**GestoCam** es una aplicación multiplataforma de control por visión artificial sin contacto (**Android nativo con Kotlin + Jetpack Compose + MediaPipe + AccessibilityService** y **Web SPA con React 19 + TypeScript + Web Worker MediaPipe**). Permite controlar el dispositivo o la interfaz web mediante la cámara frontal en tiempo real, con interfaz LiquidGlass y paridad matemática verificada entre plataformas.

---

## Arquitectura general

### 1. Android nativo (`/app`)
- **UI y tema (`ui/`)**: Jetpack Compose con sistema visual LiquidGlass (`LiquidGlassComponents.kt`, `DetectorScreen.kt`, `DetectorSheets.kt`, `ui/screens/sheets/*`, `CameraHudView.kt`) y vista de diagnóstico en `ControlsSheetContent.kt` (`EngineDiagnosticsCard` con backend/delegate activo, percentiles `p50`/`p95`/`p99`, FPS y frames descartados).
- **Visión artificial (`vision/`)**:
  - `MediaPipeHandEngine.kt`: inferencia de 21 landmarks de mano (`LIVE_STREAM`), soporte dinámico de 1 o 2 manos (`setNumHands`), timeouts adaptativos según delegate (`GPU`/`CPU`), warmup inicial y latencia EWMA, con recuperación controlada al hilo CPU ante fallos de delegate.
  - `HybridGestureAnalyzer.kt`: análisis en tiempo real con seguimiento predictivo de ROI/velocidad por filtro de Kalman para el HUD (`KalmanRoiTracker.kt`, operando sobre fotogramas completos orientados), muestreo de luminancia YUV (`YuvLuminanceSampler.kt`), compensación por baja luz (`LowLightController.kt`), cadencia adaptativa (`hasRecentHandPresence`) y fusión de sensores (`SensorFusionMonitor.kt`).
  - `LatencyMetricsTracker.kt`: buffer circular de capacidad fija que calcula percentiles `p50`, `p95` y `p99` por cada inferencia completada.
  - `HandLandmarkerClassifier.kt`: clasificación geométrica de poses estáticas, separación/proximidad de 2 dedos y modo puntero índice.
  - `HandInteractionProcessor.kt`, `PoseDwellTracker.kt`, `GestureKinematicsFsm.kt`, `WandPointerFsm.kt` y `OneEuroFilter.kt`: suavizado adaptativo 1€ Filter, antirrebote en transiciones, aislamiento estricto del puntero y ciclo bimanual opcional.
  - `HandModelManager.kt` y `TaskArchiveValidator.kt`: descarga priorizada desde URL versionada (`float16/1`) antes que `/latest/`, verificación fail-closed de integridad (`MD5` / `SHA-256` / estructura `.task`), reanudación segura con `ETag`/`Last-Modified` y política `wifiOnlyModelDownload`.
- **Servicios, preferencias y recuperación (`service/`, `data/`)**:
  - `DetectorCoordinator.kt` + `CameraBindingHelper.kt` + `DetectorCameraStatePolicy.kt` + `CameraAvailabilityMonitor.kt`: coordinación CameraX sincronizada por generaciones monotónicas (`bindGeneration` y contadores de versión en preferencias) para cancelar recuperaciones obsoletas tras rebind o `unbind`.
  - `GesturePreferencesRepository.kt`: almacenamiento DataStore con espejo rápido sincronizado mediante generaciones monotónicas (`mirrorGeneration`) que impide sobrescribir flags recientes con lecturas antiguas.
  - `GestureDetectorService.kt` y `GestureTileService.kt`: servicio en primer plano (`camera`), Tile de Ajustes Rápidos y manejo seguro de intents (`ACTION_CYCLE_WAND_MODE`) evitando notificaciones huérfanas si el servicio no está activo.
  - `GestureControlAccessibilityService.kt`, `AccessibilityGestureDispatcher.kt`, `DisplayBoundsCalculator.kt`, `DetectorOverlayBridge.kt` y `DeviceActionExecutor.kt`: ejecución trazable (`ActionLifecycleState`), overlay del puntero y fallback in-app interpolado a 60 Hz alineado con márgenes seguros (`MainActivity.kt`).

### 2. Web SPA (`/src`)
- **Controlador e inferencia off-thread (`vision/`, `hooks/`)**:
  - `handLandmarker.worker.ts` y `workerHandLandmarkerClient.ts`: inferencia de MediaPipe Tasks Vision ejecutada en Web Worker con timeouts adaptativos por delegate/warmup/EWMA, watchdog de reinicialización y limpieza limpia de recursos.
  - `workerFallbackCoordinator.ts`: recuperación hacia el motor en hilo principal con token de generación cancelable (`reset()`) para abortar recuperaciones obsoletas al reiniciar o detener la cámara.
  - `latencyMetrics.ts`: cálculo de percentiles móviles (`p50`, `p95`, `p99`) en cada inferencia completada.
  - `webHandLandmarker.ts`: verificación SHA-256 fail-closed cuando el entorno no expone SubtleCrypto y prioridad a URL versionada (`float16/1`) antes de `/latest/`.
  - `handResultPostProcessor.ts`, `handPoseAnalyzer.ts`, `gestureKinematics.ts`, `wandPointerFsm.ts`, `handInteractionProcessor.ts` y `oneEuroFilter.ts`: máquina de estados equivalente al motor Kotlin con reducción automática de polling cuando no hay presencia reciente de mano en `AUTO_WAND`.
- **Ejecución, persistencia e interfaz (`control/`, `data/`, `screens/`, `components/sheets/`)**:
  - `webActionExecutor.ts`, `backgroundMode.ts` y `webPreferences.ts`: acciones en pantalla, PiP / fallback flotante y persistencia validada.
  - `DetectorScreen.tsx`, `CameraActionButtonsRow.tsx`, `ControlsSheetContent.tsx` (`EngineDiagnosticsCard`), `GuideSheetContent.tsx` y `AuthorizationSheetContent.tsx`.

### 3. Paridad multiplataforma (`/shared`)
- `shared/vision-golden-vectors.json` (versión 3) define vectores de prueba compartidos ejecutados tanto por `DetectorKinematicsTest.kt` (Kotlin/JUnit) como por `src/vision/vision.test.ts` (TypeScript/`node:test`), verificando filtros `OneEuroFilter` (incluidos casos límite y entradas no finitas), clasificación de poses, barridos (`SWIPE_RIGHT`, `SWIPE_LEFT`), aislamiento del puntero y orden de eventos.

---

## Gestos y modos de control (Plan A)

| Gesto | Acción por defecto |
| --- | --- |
| **Deslizar derecha** (2 dedos juntos) | Pasar página |
| **Deslizar izquierda** (2 dedos juntos) | Atrás |
| **2 dedos en V** (mantener breve) | Inicio |
| **3 dedos arriba** (mantener breve) | Apps recientes |
| **Puño cerrado** (mantener breve) | Reproducir / Pausar |
| **Palma abierta** | Reposo seguro (o arrastre/scroll cuando el puntero está activo) |

### Modos de puntero con el índice
- **Automático (`AUTO_WAND`)**: usa los 5 gestos y activa el puntero al apuntar con el índice.
- **Solo puntero (`ALWAYS_ON`)**: mantiene activo el puntero mientras detecta la mano y pausa los gestos rápidos.
- **Solo gestos (`OFF`)**: desactiva el puntero y deja activos únicamente los 5 gestos.

---

## Comandos de desarrollo, pruebas y compilación

### Web
```bash
bun install --frozen-lockfile
bun run dev        # Servidor local en http://localhost:3000
bun run lint       # Verificación de tipos TypeScript (tsc --noEmit)
bun test           # Suite unitaria, Worker, métricas, fallback y golden vectors
bun run build      # Compilación de producción en dist/
```

### Android
```bash
chmod +x gradlew
./gradlew testDebugUnitTest          # Pruebas unitarias y Robolectric
./gradlew lintDebug                  # Análisis estático Android Lint
./gradlew assembleDebug              # Compilación APK Debug
./gradlew connectedDebugAndroidTest  # Pruebas instrumentadas Compose/DataStore en emulador/dispositivo
```

---

## Integración continua, firma de lanzamiento y privacidad

- **CI (`.github/workflows/ci.yml`)**:
  - Job **Web**: `bun install --frozen-lockfile`, `npm run lint`, `npm test` y `npm run build`.
  - Job **Android**: `./gradlew testDebugUnitTest`, `./gradlew lintDebug`, `./gradlew assembleDebug` y verificación de build Release con R8 (`./gradlew assembleRelease`).
  - Job **Android Instrumented**: ejecuta `./gradlew connectedDebugAndroidTest` en emulador Android API 34 (`google_apis`, `x86_64`) y publica el informe en artefactos.
- **Firma Release en entorno seguro**: configurada mediante secretos CI (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`, `KEY_ALIAS`), con fallback efímero de verificación para PRs sin credenciales expuestas.
- **Versionado**: sincronizado en `1.1.0` (`package.json` y `app/build.gradle.kts` con `versionCode = 2`).
- **Privacidad, backups y permisos**: exclusión de modelos descargados (`models/`) y caché rápida transitoria (`gestocam_prefs_fast_cache.xml`) en `backup_rules.xml` y `data_extraction_rules.xml`, cámara en primer plano (`FOREGROUND_SERVICE_CAMERA`), accesibilidad opcional y descarga verificada de `hand_landmarker.task` con opción **Solo con Wi-Fi**.
