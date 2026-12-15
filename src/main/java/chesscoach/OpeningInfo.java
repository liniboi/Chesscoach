package chesscoach;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lichess opening-explorer answer for one position: ECO/name (may be null) and the most played continuations. */
final class OpeningInfo {
    /** One database move. white/black are WHITE wins / BLACK wins (not mover-relative). */
    record DbMove(String uci, String san, long white, long draws, long black, int avgRating) {
        long total() { return white + draws + black; }
    }

    final String eco, name;                 // null when the position is not a named opening
    final long white, draws, black;
    final List<DbMove> moves;               // sorted by popularity (as returned by Lichess)

    OpeningInfo(String eco, String name, long white, long draws, long black, List<DbMove> moves) {
        this.eco = eco;
        this.name = name;
        this.white = white;
        this.draws = draws;
        this.black = black;
        this.moves = List.copyOf(moves);
    }

    long total() { return white + draws + black; }

    boolean named() { return name != null && !name.isBlank(); }

    /** "C30  King's Gambit" or "" when unnamed. */
    String label() {
        if (!named()) return "";
        return (eco == null || eco.isBlank() ? "" : eco + "  ") + name;
    }

    DbMove find(String uci) {
        for (DbMove m : moves) if (m.uci().equals(uci)) return m;
        return null;
    }

    List<DbMove> top(int n) {
        return new ArrayList<>(moves.subList(0, Math.min(n, moves.size())));
    }

    static String pct(long part, long total) {
        if (total <= 0) return "0%";
        return Math.round(part * 100.0 / total) + "%";
    }

    /** 1234 -> "1.2k", 2500000 -> "2.5M". */
    static String compact(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.1fk", n / 1_000.0);
        return Long.toString(n);
    }

    /** "e5   W 45% D 7% B 48%   (12.3k)". */
    static String statLine(DbMove m) {
        long t = m.total();
        return m.san() + "   W " + pct(m.white(), t) + "  D " + pct(m.draws(), t) + "  B " + pct(m.black(), t) + "   (" + compact(t) + ")";
    }
}
