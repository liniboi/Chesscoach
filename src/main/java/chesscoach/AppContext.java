package chesscoach;

import java.util.concurrent.ExecutorService;

/** What the Puzzles and Opening Trainer tabs may use from the main window (engine, Gemini, config, explorer). */
interface AppContext {
    /** Current settings; re-read on every use because Settings replaces the object. */
    Config config();

    /** Persist config.properties (puzzle rating, Chess.com username, ...). Safe from any thread. */
    void saveConfig();

    /** Shared Stockfish process; only touch it from {@link #engineExec()}. May be null / not ready. */
    Engine engine();

    boolean engineReady();

    /** The single engine thread - submit short jobs here so Tab 1 analysis and background scans interleave. */
    ExecutorService engineExec();

    /** Null when no Gemini API key is configured. */
    GeminiClient gemini();

    ExecutorService geminiExec();

    OpeningExplorerClient explorer();
}
