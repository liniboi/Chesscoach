package chesscoach;

import java.util.List;

/** Chess.com-style move classification from Stockfish centipawn loss (mover's point of view). */
final class Classifier {
    record Result(MoveClass cls, int lossCp, int afterCp, int bestCp) { }

    /**
     * @param a0 analysis of the position before the move (null never)
     * @param a1 analysis of the position after the move (null if the game ended)
     */
    static Result classify(Ply ply, Analysis a0, Analysis a1, MoveClass prevCls, Move prevMove, boolean inBook) {
        Position p0 = ply.before;
        String uci = p0.uci(ply.move);
        int bestCp = a0.top().score();
        int afterCp = (a1 == null) ? (ply.after.inCheck(ply.after.white) ? 10000 : 0) : -a1.top().score();
        int loss = Math.max(0, bestCp - afterCp);

        // Don't punish tiny differences inside already-decided positions.
        if (bestCp >= 9000 && afterCp < 9000 && afterCp >= 300) loss = Math.min(loss, 250);
        else if (bestCp >= 600 && afterCp >= 500) loss = Math.min(loss, 60);
        else if (bestCp <= -600 && afterCp <= -500) loss = Math.min(loss, 60);

        return new Result(decide(ply, a0, a1, prevCls, prevMove, inBook, uci, bestCp, afterCp, loss), loss, afterCp, bestCp);
    }

    private static MoveClass decide(Ply ply, Analysis a0, Analysis a1, MoveClass prevCls, Move prevMove,
                                    boolean inBook, String uci, int bestCp, int afterCp, int loss) {
        Position p0 = ply.before;

        if (loss >= 300 || (afterCp <= -9000 && bestCp > -9000)) return MoveClass.BLUNDER;
        if (loss >= 75) {
            boolean prevBad = prevCls == MoveClass.MISTAKE || prevCls == MoveClass.BLUNDER;
            if (prevBad && bestCp >= 150 && loss >= 100) return MoveClass.MISS;
            return loss >= 150 ? MoveClass.MISTAKE : MoveClass.INACCURACY;
        }

        boolean isCapture = p0.b[ply.move.to] != 0;
        boolean recapture = isCapture && prevMove != null && prevMove.to == ply.move.to;
        boolean inTop = a0.lines.stream().anyMatch(l -> !l.pv.isEmpty() && l.pv.get(0).equals(uci));

        if (!recapture && loss <= 20 && afterCp >= -50 && bestCp < 600 && isSacrifice(ply, a1)) return MoveClass.BRILLIANT;

        if (!recapture && loss <= 10 && a0.lines.size() >= 2 && bestCp < 900) {
            int gap = bestCp - a0.lines.get(1).score();
            int legal = p0.legalMoves().size();
            boolean forcedEvasion = p0.inCheck(p0.white) && legal <= 2;
            if (gap >= 150 && !forcedEvasion && legal > 1) return MoveClass.GREAT;
        }

        if (inBook && p0.full <= 10 && loss <= 35 && Math.abs(afterCp) <= 70 && inTop) return MoveClass.BOOK;
        if (loss <= 15) return MoveClass.BEST;
        if (loss <= 35) return MoveClass.EXCELLENT;
        return MoveClass.GOOD;
    }

    /** True if the mover gives up at least ~a minor piece that is not regained within the engine's next 3 plies. */
    private static boolean isSacrifice(Ply ply, Analysis a1) {
        if (a1 == null || a1.top().pv.isEmpty()) return false;
        boolean mover = ply.whiteMoved;
        int base = ply.before.materialDiff(mover);
        Position q = ply.after;
        List<String> pv = a1.top().pv;
        int deficit1 = 0, deficit3 = 0;
        for (int i = 0; i < Math.min(3, pv.size()); i++) {
            Move m = q.parseUci(pv.get(i));
            if (m == null) break;
            q = q.make(m);
            int d = base - q.materialDiff(mover);
            if (i == 0) deficit1 = d;
            deficit3 = d;
        }
        return deficit1 >= 250 && deficit3 >= 150;
    }
}
