package chesscoach;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One puzzle. Lichess format: FEN is the position BEFORE the opponent's last move and moves[0] is that move
 * (autoFirst = true); the solver then plays moves[1], moves[3], ... "My mistakes" puzzles start with the solver to move
 * (autoFirst = false), so moves[0] is the best move and alts lists other acceptable first moves.
 */
final class Puzzle {
    final String id, fen, themes;
    final List<String> moves;
    final int rating;
    final boolean autoFirst;
    final List<String> alts;

    // "My mistakes" extras (also persisted)
    String title = "", url = "", played = "", playedSan = "";
    int loss;                       // centipawns lost by the move actually played
    long date;                      // epoch seconds of the game
    List<String> pv = List.of();    // engine line from the puzzle position (UCI)
    int solves, fails;

    Puzzle(String id, String fen, List<String> moves, int rating, String themes, boolean autoFirst, List<String> alts) {
        this.id = id;
        this.fen = fen;
        this.moves = List.copyOf(moves);
        this.rating = rating;
        this.themes = themes == null ? "" : themes;
        this.autoFirst = autoFirst;
        this.alts = List.copyOf(alts);
    }

    /** Index in moves of the solver's first move. */
    int userStart() { return autoFirst ? 1 : 0; }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("fen", fen);
        m.put("best", new ArrayList<>(moves));
        m.put("alts", new ArrayList<>(alts));
        m.put("played", played);
        m.put("playedSan", playedSan);
        m.put("loss", loss);
        m.put("title", title);
        m.put("url", url);
        m.put("date", date);
        m.put("pv", new ArrayList<>(pv));
        m.put("solves", solves);
        m.put("fails", fails);
        return m;
    }

    static Puzzle fromJson(Map<String, Object> m) {
        List<String> best = new ArrayList<>();
        for (Object o : Json.list(m.get("best"))) if (o instanceof String s) best.add(s);
        List<String> alts = new ArrayList<>();
        for (Object o : Json.list(m.get("alts"))) if (o instanceof String s) alts.add(s);
        String fen = Json.str(m.get("fen"), "");
        if (fen.isEmpty() || best.isEmpty()) return null;
        Puzzle p = new Puzzle(Json.str(m.get("id"), Integer.toHexString(fen.hashCode())), fen, best, 0, "my mistake", false, alts);
        p.played = Json.str(m.get("played"), "");
        p.playedSan = Json.str(m.get("playedSan"), "");
        p.loss = (int) Json.lng(m.get("loss"), 0);
        p.title = Json.str(m.get("title"), "");
        p.url = Json.str(m.get("url"), "");
        p.date = Json.lng(m.get("date"), 0);
        List<String> pv = new ArrayList<>();
        for (Object o : Json.list(m.get("pv"))) if (o instanceof String s) pv.add(s);
        p.pv = pv;
        p.solves = (int) Json.lng(m.get("solves"), 0);
        p.fails = (int) Json.lng(m.get("fails"), 0);
        return p;
    }

    @Override public String toString() { return title.isEmpty() ? id : title; }
}
