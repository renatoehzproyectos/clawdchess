# Clawd Chess 🦀♟️

Mascota flotante para Android (probado en diseño para Motorola Edge 50 Ultra, Android 14) que:
1. Captura la pantalla (MediaProjection) al pulsar **Analizar pantalla**.
2. **Gemini** lee el tablero (FEN, orientación y posición en pantalla).
3. **Stockfish** (local, el binario que subiste) calcula la mejor jugada de blancas y de negras.
4. **Gemini** la narra con voz de Clawd en una burbuja, y se dibujan flechas 🔵 blancas / 🔴 negras.

## Compilar
1. Abre la carpeta en **Android Studio** (Koala o más nuevo) y espera el Gradle Sync.
2. Conecta el teléfono con depuración USB y pulsa Run ▶, o `./gradlew assembleDebug`
   (APK en `app/build/outputs/apk/debug/`).
3. En la app: pega tu API key → Guardar → paso 1 (superposición) → paso 2 (Iniciar) → elige «Toda la pantalla».

## Notas
- Stockfish está en `app/src/main/jniLibs/arm64-v8a/libstockfish.so` (es el binario renombrado; así Android permite ejecutarlo).
- Modelo de Gemini editable en la app (por defecto `gemini-2.5-flash`). Si tu cuenta usa otro, cámbialo ahí.
- Nunca pongas la API key en el código. Si la compartiste en algún chat, revócala y crea otra en Google AI Studio.
- Se asume enroque/en passant "no disponibles" (FEN `- -`), así que Clawd no sugerirá enrocar.
- Úsalo en partidas contra bots; en partidas contra personas es hacer trampa.

## Sin PC (GitHub Actions)
El binario de Stockfish va partido en `stockfish_parts/` (GitHub rechaza archivos de 100 MB por API).
El workflow `.github/workflows/build.yml` lo reensambla, compila y sube el APK como artefacto
(pestaña **Actions** → último run → **ClawdChess-apk**). En local, reensambla con:
`cat stockfish_parts/sf.gz.part* | gunzip > app/src/main/jniLibs/arm64-v8a/libstockfish.so`
