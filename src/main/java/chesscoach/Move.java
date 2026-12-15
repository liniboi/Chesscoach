package chesscoach;

/** A chess move. Squares are 0..63 with 0 = a8, 7 = h8, 56 = a1, 63 = h1. promo = piece type (2..5) or 0. */
final class Move {
    final int from, to, promo;

    Move(int from, int to, int promo) {
        this.from = from;
        this.to = to;
        this.promo = promo;
    }

    @Override public boolean equals(Object o) {
        return o instanceof Move m && m.from == from && m.to == to && m.promo == promo;
    }

    @Override public int hashCode() {
        return from * 4096 + to * 8 + promo;
    }
}
