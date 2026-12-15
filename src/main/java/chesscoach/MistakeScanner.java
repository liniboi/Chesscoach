package chesscoach;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * Downloads a player's recent Chess.com games and finds the player's own blunders with the shared Stockfish.
 * Every search is a short job on the main engine thread, so Tab 1 analysis keeps working while this runs.
 * A blunder = the player's move drops the evaluation by >= BLUNDER_CP from a position that was not already lost.
 */
final class MistakeScanner implements Runnable {
    interface Listener {
        void progress(String msg);
        void found(Puzzle p);
        void finished(String summary);
    }

    // ---- tuning ----
    static final int MAX_GAMES = 15;          // most recent games scanned per run
    static final int MAX_MONTHS = 3;          // monthly archives looked at (newest first)
    static final int MIN_PLY = 8;             // ignore the first 8 half-moves (opening theory)
    static final int QUICK_MS = 150;          // first pass per position
    static final int CONFIRM_MS = 500;        // deeper re-check of a suspected blunder
    static final int BLUNDER_CP = 200;        // minimum drop
    static final int LOST_CP = -300;          // already worse than this before the move = lost position, skipped
    static final int STILL_WINNING_CP = 600;  // still this good after the move = not instructive, skipped
    static final int FINE_CP = 60;            // a move within 0.60 pawns of the best is never a mistake
    static final int MAX_PER_GAME = 3;
    private static final int MIN_DEPTH = 6;   // shallower answers (search cut short by "stop") are retried

    private final AppContext ctx;
    private final String user;
    private final Listener listener;
    private volatile boolean cancelled;

    MistakeScanner(AppContext ctx, String user, Listener listener) {
        this.ctx = ctx;
        this.user = user.trim();
        this.listener = listener;
    }

    void cancel() { cancelled = true; }

    @Override public void run() {
        int games = 0, found = 0;
        try {
            ChessComClient cc = new ChessComClient(user);
            listener.progress("Contacting Chess.com...");
            List<String> archives = cc.archives();
            if (archives.isEmpty()) {
                listener.finished("No games found for " + user + ".");
                return;
            }
            outer:
            for (int a = archives.size() - 1, months = 0; a >= 0 && months < MAX_MONTHS; a--, months++) {
                if (cancelled) break;
                String url = archives.get(a);
                listener.progress("Downloading games " + url.substring(url.length() - 7) + "...");
                List<Map<String, Object>> list = cc.games(url);
                for (int g = list.size() - 1; g >= 0; g--) {
                    if (cancelled || games >= MAX_GAMES) break outer;
                    int r = scanGame(list.get(g), games + 1, found);
                    if (r >= 0) { games++; found += r; }
                }
            }
            listener.finished((cancelled ? "Stopped. " : "Done. ") + "Scanned " + games + " game" + (games == 1 ? "" : "s")
                    + ", found " + found + " blunder" + (found == 1 ? "" : "s") + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            listener.finished("Stopped. Scanned " + games + " games, found " + found + " blunders.");
        } catch (Exception e) {
            listener.finished("Scan failed: " + e.getMessage() + (games > 0 ? "  (" + games + " games scanned, " + found + " blunders found)" : ""));
        }
    }

    private record Eval(int best, int after, Analysis a0) { int loss() { return best - after; } }

    private record Candidate(Puzzle puzzle, int loss) { }

    /** Returns the number of puzzles saved, or -1 if the game was skipped (not standard chess / unreadable PGN). */
    private int scanGame(Map<String, Object> game, int number, int totalFoundBefore) throws Exception {
        if (!"chess".equals(Json.str(game.get("rules"), "chess"))) return -1;
        String w = Json.str(Json.map(game.get("white")).get("username"), "");
        String b = Json.str(Json.map(game.get("black")).get("username"), "");
        boolean userWhite;
        if (w.equalsIgnoreCase(user)) userWhite = true;
        else if (b.equalsIgnoreCase(user)) userWhite = false;
        else return -1;
        Pgn.Game pg = Pgn.parseGame(Json.str(game.get("pgn"), ""));
        if (pg == null) return -1;

        List<Candidate> cands = new ArrayList<>();
        try {
            for (int i = MIN_PLY; i < pg.moves().size(); i++) {
                if (cancelled) break;
                Position before = pg.positions().get(i);
                if (before.white != userWhite || before.legalMoves().size() <= 1) continue;
                listener.progress("Game " + number + "/" + MAX_GAMES + " - move " + before.full + " ("
                        + cands.size() + " in game, " + totalFoundBefore + " saved)");
                Move played = pg.moves().get(i);
                Position after = pg.positions().get(i + 1);

                Eval q = evaluate(before, after, played, QUICK_MS);
                if (!isBlunder(q)) continue;
                Eval c = evaluate(before, after, played, CONFIRM_MS);
                if (!isBlunder(c)) continue;
                cands.add(new Candidate(makePuzzle(before, played, c, game, userWhite), c.loss()));
            }
        } catch (InterruptedException e) {
            emitCandidates(cands);
            throw e;
        }
        return emitCandidates(cands);
    }

    private int emitCandidates(List<Candidate> cands) {
        cands.sort(Comparator.comparingInt(Candidate::loss).reversed());
        int n = 0;
        for (Candidate c : cands) {
            if (n >= MAX_PER_GAME) break;
            listener.found(c.puzzle());
            n++;
        }
        return n;
    }

    private static boolean isBlunder(Eval e) {
        return e.best() > LOST_CP && e.loss() >= BLUNDER_CP && e.after() < STILL_WINNING_CP;
    }

    /** Scores are from the side to move's (= the player's) point of view. */
    private Eval evaluate(Position before, Position after, Move played, int ms) throws Exception {
        Analysis a0 = analyse(before, ms);
        int best = a0.top().score();
        String u = before.uci(played);
        for (Analysis.Line l : a0.lines) {
            if (!l.pv.isEmpty() && l.pv.get(0).equals(u) && best - l.score() < FINE_CP) return new Eval(best, l.score(), a0);
        }
        int afterCp;
        if (after.legalMoves().isEmpty()) afterCp = after.inCheck(after.white) ? 10000 : 0;
        else afterCp = -analyse(after, ms).top().score();
        return new Eval(best, afterCp, a0);
    }

    private Analysis analyse(Position p, int ms) throws Exception {
        for (int attempt = 0; ; attempt++) {
            if (cancelled) throw new InterruptedException();
            Future<Analysis> f = ctx.engineExec().submit(() -> {
                Engine e = ctx.engine();
                if (e == null || !ctx.engineReady()) throw new IOException("Stockfish is not running - check Settings.");
                return e.analyze(p, ms);
            });
            Analysis a;
            try {
                a = f.get();
            } catch (ExecutionException ex) {
                Throwable t = ex.getCause();
                throw t instanceof Exception e ? e : ex;
            }
            if (a.top().depth >= MIN_DEPTH || attempt >= 2) return a;
        }
    }

    private Puzzle makePuzzle(Position before, Move played, Eval e, Map<String, Object> game, boolean userWhite) {
        Analysis.Line top = e.a0().top();
        String bestUci = top.pv.get(0);
        Move bestMove = before.parseUci(bestUci);
        String bestSan = bestMove == null ? bestUci : before.san(bestMove);
        List<String> alts = new ArrayList<>();
        for (Analysis.Line l : e.a0().lines) {
            if (l == top || l.pv.isEmpty() || l.pv.get(0).equals(before.uci(played))) continue;
            if (top.score() - l.score() <= 40) alts.add(l.pv.get(0));
        }
        String fen = before.toFen();
        String id = "cc-" + Integer.toHexString((fen + before.uci(played)).hashCode());
        Puzzle p = new Puzzle(id, fen, List.of(bestUci), 0, "my mistake", false, alts);
        p.played = before.uci(played);
        p.playedSan = before.san(played);
        p.loss = e.loss();
        p.pv = new ArrayList<>(Position.validPrefix(before, top.pv, 6));
        p.url = Json.str(game.get("url"), "");
        p.date = Json.lng(game.get("end_time"), 0);
        String num = before.full + (userWhite ? "." : "...");
        String drop = e.loss() >= 1000 ? "decisive" : String.format(Locale.ROOT, "-%.1f", e.loss() / 100.0);
        p.title = num + " " + p.playedSan + "?? (" + drop + ") - best was " + bestSan;
        return p;
    }
}