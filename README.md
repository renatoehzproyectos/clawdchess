# Clawd Chess 🦀♟️ (Shizuku · sin Gemini · sin internet)

Mascota flotante para Android que sigue tu partida de ajedrez en otra app (Duolingo Chess, etc.) y te dice la mejor jugada con **Stockfish** local.

## Cómo funciona
1. **Shizuku** (ya configurado): concede por shell la superposición y las notificaciones, y deja leer el táctil.
2. **Calibración:** tocas las 4 esquinas del tablero (una vez; se guarda).
3. **Toques reales:** Clawd lee `/dev/input/eventN` (pantalla táctil) con permisos de shell. Es pasivo: el juego recibe tus toques normal.
4. **Tablero flotante:** empieza en la posición inicial y copia tus jugadas. El rival lo mueves tú en el tablero pequeño.
5. **Stockfish** valida las reglas y calcula la mejor jugada de blancas y negras → texto + flechas 🔵/🔴.

## Compilar
Android Studio o GitHub Actions (`.github/workflows/build.yml`). Stockfish va partido en `stockfish_parts/`.

## Límites
- Solo ve toques físicos del táctil (no los que inyecte otra app, p. ej. un cursor/mousepad). Para eso, usa el tablero pequeño.
- Pensado para pantalla en vertical. Coronación: siempre dama.
