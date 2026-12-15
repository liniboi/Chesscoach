package chesscoach;

import java.util.List;

/** One half-move of the game plus everything learned about it. */
final class Ply {
    final Position before, after;
    final Move move;
    final String san;
    final boolean whiteMoved;

    volatile MoveClass cls;
    volatile double lossPawns;
    volatile Analysis aBefore, aAfter;
    volatile String coachText;
    volatile List<Sim> variations = List.of();
    volatile boolean coachPending;

    Ply(Position before, Move move) {
        this.before = before;
        this.move = move;
        this.san = before.san(move);
        this.after = before.make(move);
        this.whiteMoved = before.white;
    }

    String numberedSan() {
        return (whiteMoved ? before.full + ". " : before.full + "... ") + san;
    }
}
