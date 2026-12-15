# Chess Coach (Stockfish + Gemini)

Java 17+ / Maven / Swing + FlatLaf (dark). Memory-lean: ~Hash 32 MB engine, JVM capped at -Xmx384m with SerialGC.

## Build
    mvn package                -> target/ChessCoach.jar   (double-click; launches via javaw, no console)
    Build_EXE.bat              -> dist\ChessCoach\ChessCoach.exe  (jpackage app-image, -Xmx384m)

First launch shows a setup dialog (stockfish.exe, Gemini API key, model). Settings are saved to
`config.properties` next to the jar/exe (or `%USERPROFILE%\.chesscoach\` if that folder is read-only).
The API key is stored there in plain text. "Settings" in the app reopens the dialog.

## Controls
- Click or drag pieces. Click a move in the move list (or press Left/Right) to review the game.
- Coach buttons `[SIMULATE: ...]` start Simulation Mode: Prev/Next or Left/Right to step, Esc or
  "EXIT SIMULATION" to return to the real game.
- "Retry Last Move" takes back your last move (and Stockfish's reply in Play mode).

## Notes
- Book badge is a heuristic (early moves, balanced eval, in Stockfish's top 3, game still "in theory") - there is no opening database.
- Every SIMULATE line from Gemini is replayed through the Java rules engine; illegal moves are cut off, and engine lines are offered if Gemini omits tags.
