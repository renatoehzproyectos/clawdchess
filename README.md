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

## Novedades
- **FF (free fix):** mueve cualquier pieza a cualquier casilla del tablero pequeño (también capturando) para corregir errores. Chip «Turno» para cambiar a quién le toca.
- **Calibraciones guardadas:** cada calibración se guarda sola (chip «Perfiles» y botón «Mis calibraciones» para cargar, renombrar o borrar). Los 4 puntos se pueden deslizar para ajustarlos.
- **Análisis más rápido, mismo resultado:** los dos bandos se calculan a la vez con dos motores, la jugada provisional aparece al instante y se afina, se conserva la memoria del motor entre jugadas, las búsquedas en curso se cortan al instante al mover y las jugadas forzadas no se buscan.

## Comentarios y seguimiento automático
- **Comentarios:** tras cada jugada Clawd explica qué significó (jaques, capturas, horquillas, clavadas, desarrollo, enroque…), si fue buena según Stockfish (pérdida en peones), qué era mejor y por qué recomienda la siguiente, con la línea principal en notación algebraica y el nombre de la apertura. Todo se calcula en el teléfono con datos reales de la posición.
- **Rastreo del rival:** con Shizuku se captura la pantalla (`screencap`), cada casilla tiene 25 puntos de muestra invisibles, y se busca qué jugada legal explica exactamente las casillas que cambiaron. Ignora las flechas y las ventanas de Clawd. Se activa/desactiva con el chip «Rastreo».

## Diagnóstico del rastreo
- Franja 👁 sobre el panel: estado en vivo (preparando, referencia tomada, hay movimiento, vigilando, cambio sin explicar: casillas…, detectada e2e4 ✅) más capturas por segundo y milisegundos por captura.
- «Probar captura de pantalla» (en la app): muestra la captura del tablero con la cuadrícula y los puntos de muestra para comprobar que coincide.
- Mientras se vigila al rival, las flechas del tablero real se ocultan (se ven en el tablero pequeño); vuelven en tu turno.

## Juegos con botones animados (p. ej. Roblox)
El rastreo aprende en los primeros segundos qué casillas cambian solas (monedas, coronas, destellos…) y las ignora; la franja 👁 indica cuántas. La captura lee solo las filas hasta el borde del tablero (más rápida). Si el juego ya iba empezado al abrir Clawd, pon la posición con FF o toca «Nueva» en la próxima partida.

## Detección de todo tipo de toques
- **Táctil y dispositivos virtuales:** se escuchan todos los dispositivos de entrada con coordenadas absolutas (pantalla física y los que creen otras apps por uinput), y cada 3 s se buscan nuevos.
- **Toques inyectados por software** (accesibilidad, `input tap`, cursores/mousepads): no pasan por /dev/input, pero se ven en la pantalla. El rastreo ahora vigila también en tu turno (cada ~0,35 s; más rápido mientras espera una jugada) y registra cualquier jugada que vea hacerse.
- Para no confundir **seleccionar** una pieza con **moverla**, una jugada solo se acepta si su casilla de origen queda vacía y se confirma en dos capturas seguidas.
- Consumo: el vigilado continuo gasta algo más de batería; el chip «Rastreo: no» lo apaga.

## Qué vigila cada cosa (v12)
- **Tus jugadas:** el modo reflejo (Espejo: sí). El rastreo ya no intenta detectarlas; solo en tu turno hace un latido lento (cada ~1,5 s) para comprobar que la pantalla y la partida coinciden.
- **Jugadas del rival:** el rastreo, mientras espera su jugada (captura rápida).
- **Si se pierde alguna jugada** (o varias): se reconstruye. Se lee qué casillas están ocupadas en pantalla (con plantillas de color por tipo de pieza aprendidas al empezar) y se busca la secuencia más corta (hasta 4 jugadas) que lo explica; Stockfish valida cada jugada. Las casillas con botones fijos del juego encima se descartan. La franja 👁 avisa: «reconstruí 2 jugada(s): …».
- Si el espejo está apagado, el rastreo vigila las dos partes como antes.
