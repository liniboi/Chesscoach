package chesscoach;

import java.util.ArrayList;
import java.util.List;

/** A validated what-if line (max 5 plies) that can be stepped through on the board. */
final class Sim {
    final String desc;
    final List<Position> positions;   // positions.get(0) = start, get(i) = after move i
    final List<Move> moves;
    final List<String> labels;        // "12. Nf3" style labels, one per move

    Sim(String desc, List<Position> positions, List<Move> moves, List<String> labels) {
        this.desc = desc;
        this.positions = positions;
        this.moves = moves;
        this.labels = labels;
    }

    /** Try the line from either start position; keep whichever plays more legal moves. Returns null if none. */
    static Sim build(String desc, Position a, Position b, List<String> ucis) {
        Sim s1 = tryBuild(desc, a, ucis);
        Sim s2 = tryBuild(desc, b, ucis);
        if (s1 == null) return s2;
        if (s2 == null) return s1;
        return s1.moves.size() >= s2.moves.size() ? s1 : s2;
    }

    private static Sim tryBuild(String desc, Position start, List<String> ucis) {
        List<Position> ps = new ArrayList<>();
        List<Move> ms = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ps.add(start);
        Position p = start;
        for (String u : ucis) {
            if (ms.size() >= 5) break;
            Move m = p.parseUci(u);
            if (m == null) break;
            labels.add((p.white ? p.full + ". " : p.full + "... ") + p.san(m));
            ms.add(m);
            p = p.make(m);
            ps.add(p);
        }
        return ms.isEmpty() ? null : new Sim(desc, ps, ms, labels);
    }
}
