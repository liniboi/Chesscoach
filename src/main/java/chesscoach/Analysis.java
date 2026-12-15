package chesscoach;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Result of one Stockfish multi-PV search. Scores are from the side to move's point of view. */
final class Analysis {
    static final class Line {
        int multipv, depth, cp, mateIn;
        boolean mate;
        final List<String> pv = new ArrayList<>();

        /** Centipawn-like score; mates map to +/-(10000 - distance). */
        int score() {
            if (!mate) return cp;
            return mateIn > 0 ? 10000 - mateIn : -10000 - mateIn;
        }
    }

    final boolean whiteToMove;
    final List<Line> lines;

    Analysis(boolean whiteToMove, List<Line> lines) {
        this.whiteToMove = whiteToMove;
        this.lines = lines;
    }

    Line top() { return lines.get(0); }

    int whiteScore() { return whiteToMove ? top().score() : -top().score(); }

    int whiteScore(Line l) { return whiteToMove ? l.score() : -l.score(); }

    /** Format a White-perspective score: +0.35, -1.20, +M3. */
    static String fmt(int s) {
        if (Math.abs(s) >= 9000) return (s > 0 ? "+M" : "-M") + (10000 - Math.abs(s));
        return String.format(Locale.ROOT, "%+.2f", s / 100.0);
    }
}
