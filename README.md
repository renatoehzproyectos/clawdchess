# Clawd Chess 🦀♟️

Mascota flotante para Android (probado en diseño para Motorola Edge 50 Ultra, Android 14) que:
1. Captura la pantalla (MediaProjection) al pulsar **Analizar pantalla**.
2. **Gemini** lee el tablero (FEN, orientación y posición en pantalla).
3. **Stockfish** (local) calcula la mejor jugada de blancas y de negras.
4. **Gemini** la narra con voz de Clawd en una burbuja, y se dibujan flechas 🔵 blancas / 🔴 negras.

## Compilar

### 1. Obtén el binario de Stockfish (obligatorio)

GitHub no permite subir archivos >100 MB. El motor `libstockfish.so` (~97 MB) **no está incluido** en el repositorio.

1. Descarga un build de Stockfish para Android **arm64-v8a** (el ejecutable, no el .apk).
   - Opciones comunes:
     - Compílalo tú mismo desde [oficial Stockfish](https://github.com/official-stockfish/Stockfish) con Android NDK.
     - Busca builds precompilados de Stockfish Android (busca "stockfish android arm64" o usa releases de proyectos que lo empaqueten).
2. Renombra el binario a exactamente `libstockfish.so`.
3. Colócalo aquí:

```
app/src/main/jniLibs/arm64-v8a/libstockfish.so
```

Crea las carpetas si no existen:

```bash
mkdir -p app/src/main/jniLibs/arm64-v8a
# luego copia el archivo
```

Sin este archivo la app no podrá analizar partidas (falla al iniciar el motor).

### 2. Abre y compila

1. Abre la carpeta en **Android Studio** (Koala o más nuevo) y espera el Gradle Sync.
2. Conecta el teléfono con depuración USB y pulsa Run ▶, o `./gradlew assembleDebug`
   (APK en `app/build/outputs/apk/debug/`).
3. En la app: pega tu API key → Guardar → paso 1 (superposición) → paso 2 (Iniciar) → elige «Toda la pantalla».

## Notas

- Stockfish se ejecuta desde `app/src/main/jniLibs/arm64-v8a/libstockfish.so` (Android lo trata como librería nativa pero se lanza como proceso).
- Modelo de Gemini editable en la app (por defecto `gemini-2.5-flash`). Si tu cuenta usa otro, cámbialo ahí.
- Nunca pongas la API key en el código. Si la compartiste en algún chat, revócala y crea otra en Google AI Studio.
- Se asume enroque/en passant "no disponibles" (FEN `- -`), así que Clawd no sugerirá enrocar.
- Úsalo en partidas contra bots; en partidas contra personas es hacer trampa.

## Por qué se eliminó el .so

GitHub rechaza blobs grandes (error 422 / "input was too large"). El binario de Stockfish supera o se acerca al límite de 100 MB. Por eso se excluye del repo y se documenta cómo añadirlo localmente.
