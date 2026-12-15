package chesscoach;

import java.util.ArrayList;
import java.util.List;

/**
 * One node of the game/variation tree. The root represents the start position (ply == null).
 * children.get(0) is the main line; indices 1..n are sidelines. "sim" nodes are hypothetical lines
 * inserted from coach suggestions (they never become the main line while a real move exists).
 */
final class MoveNode {
    final Ply ply;              // null for the root
    final Move move;
    final String fenAfter;
    final Position pos;         // position after this node's move
    final MoveNode parent;
    final List<MoveNode> children = new ArrayList<>();
    volatile Integer evalCp;    // White's view, set once Stockfish has analysed the position after this move
    volatile String coachNote;
    int activeIdx;              // child that Right-arrow follows
    boolean sim;

    /** Root node. */
    MoveNode(Position start) {
        this.ply = null;
        this.move = null;
        this.pos = start;
        this.fenAfter = start.toFen();
        this.parent = null;
    }

    private MoveNode(MoveNode parent, Ply ply, boolean sim) {
        this.ply = ply;
        this.move = ply.move;
        this.pos = ply.after;
        this.fenAfter = ply.after.toFen();
        this.parent = parent;
        this.sim = sim;
    }

    boolean isRoot() { return parent == null; }

    MoveNode addChild(Ply p, boolean sim) {
        MoveNode n = new MoveNode(this, p, sim);
        if (sim) children.add(n);
        else {   // real moves go ahead of hypothetical ones so the main line stays real
            int at = children.size();
            for (int i = 0; i < children.size(); i++) if (children.get(i).sim) { at = i; break; }
            children.add(at, n);
        }
        return n;
    }

    MoveNode findChild(Move m) {
        for (MoveNode c : children) if (c.move.equals(m)) return c;
        return null;
    }

    boolean hasRealChild() {
        for (MoveNode c : children) if (!c.sim) return true;
        return false;
    }
}
