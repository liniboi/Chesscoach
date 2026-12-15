package chesscoach;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable-by-convention chess position with full legal move generation.
 * Squares: index = row * 8 + col, row 0 = rank 8, col 0 = file a. Pieces: +white / -black, 1..6 = P N B R Q K.
 */
final class Position {
    static final int P = 1, N = 2, B = 3, R = 4, Q = 5, K = 6;
    static final int[] VAL = {0, 100, 300, 320, 500, 900, 0};
    static final String[] NAMES = {"", "pawn", "knight", "bishop", "rook", "queen", "king"};
    static final String START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    private static final int[][] KN = {{-2, -1}, {-2, 1}, {-1, -2}, {-1, 2}, {1, -2}, {1, 2}, {2, -1}, {2, 1}};
    private static final int[][] DIAG = {{-1, -1}, {-1, 1}, {1, -1}, {1, 1}};
    private static final int[][] ORTH = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
    private static final int[][] ALL8 = {{-1, -1}, {-1, 1}, {1, -1}, {1, 1}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    final int[] b = new int[64];
    boolean white = true;
    int castle;          // 1 = white O-O, 2 = white O-O-O, 4 = black O-O, 8 = black O-O-O
    int ep = -1;
    int half;
    int full = 1;
    private List<Move> legalCache;

    // ---------------------------------------------------------------- FEN

    static Position fromFen(String fen) {
        String[] t = fen.trim().split("\\s+");
        Position p = new Position();
        int r = 0, c = 0;
        for (char ch : t[0].toCharArray()) {
            if (ch == '/') { r++; c = 0; }
            else if (ch >= '1' && ch <= '8') c += ch - '0';
            else {
                int v = "pnbrqk".indexOf(Character.toLowerCase(ch)) + 1;
                p.b[r * 8 + c++] = Character.isUpperCase(ch) ? v : -v;
            }
        }
        p.white = t.length < 2 || t[1].equals("w");
        String cs = t.length > 2 ? t[2] : "-";
        if (cs.indexOf('K') >= 0) p.castle |= 1;
        if (cs.indexOf('Q') >= 0) p.castle |= 2;
        if (cs.indexOf('k') >= 0) p.castle |= 4;
        if (cs.indexOf('q') >= 0) p.castle |= 8;
        if (t.length > 3 && !t[3].equals("-")) p.ep = sq(t[3]);
        if (t.length > 4) p.half = Integer.parseInt(t[4]);
        if (t.length > 5) p.full = Integer.parseInt(t[5]);
        return p;
    }

    String toFen() {
        StringBuilder s = new StringBuilder();
        for (int r = 0; r < 8; r++) {
            int empty = 0;
            for (int c = 0; c < 8; c++) {
                int v = b[r * 8 + c];
                if (v == 0) { empty++; continue; }
                if (empty > 0) { s.append(empty); empty = 0; }
                char ch = "pnbrqk".charAt(Math.abs(v) - 1);
                s.append(v > 0 ? Character.toUpperCase(ch) : ch);
            }
            if (empty > 0) s.append(empty);
            if (r < 7) s.append('/');
        }
        s.append(white ? " w " : " b ");
        if (castle == 0) s.append('-');
        else {
            if ((castle & 1) != 0) s.append('K');
            if ((castle & 2) != 0) s.append('Q');
            if ((castle & 4) != 0) s.append('k');
            if ((castle & 8) != 0) s.append('q');
        }
        s.append(' ').append(ep < 0 ? "-" : sqName(ep)).append(' ').append(half).append(' ').append(full);
        return s.toString();
    }

    /** Board + side + castling, used for repetition detection. */
    String repKey() {
        String f = toFen();
        int i = f.indexOf(' ');
        i = f.indexOf(' ', i + 1);
        i = f.indexOf(' ', i + 1);
        return f.substring(0, i);
    }

    /**
     * Validates a custom board setup before leaving Edit Position mode.
     * Returns null when valid, or a user-facing error message.
     */
    String validateSetup() {
        int wk = 0, bk = 0;
        for (int s = 0; s < 64; s++) {
            int v = b[s];
            if (v == K) wk++;
            else if (v == -K) bk++;
            else if (Math.abs(v) == P && (s / 8 == 0 || s / 8 == 7)) {
                return "Pawns cannot be placed on the 1st or 8th rank (" + sqName(s) + ").";
            }
        }
        if (wk == 0) return "White king is missing.";
        if (wk > 1) return "Only one White king is allowed.";
        if (bk == 0) return "Black king is missing.";
        if (bk > 1) return "Only one Black king is allowed.";

        if (inCheck(!white)) {
            return (white ? "Black" : "White") + " is not to move and cannot already be in check.";
        }

        if ((castle & 1) != 0 && (b[60] != K || b[63] != R)) {
            return "White O-O castling requires the White king on e1 and a White rook on h1.";
        }
        if ((castle & 2) != 0 && (b[60] != K || b[56] != R)) {
            return "White O-O-O castling requires the White king on e1 and a White rook on a1.";
        }
        if ((castle & 4) != 0 && (b[4] != -K || b[7] != -R)) {
            return "Black O-O castling requires the Black king on e8 and a Black rook on h8.";
        }
        if ((castle & 8) != 0 && (b[4] != -K || b[0] != -R)) {
            return "Black O-O-O castling requires the Black king on e8 and a Black rook on a8.";
        }

        if (ep >= 0) {
            int r = ep / 8;
            if (white) {
                if (r != 2) {
                    return "With White to move, an en passant target square must be on the 6th rank (e.g. e6).";
                }
                if (b[ep] != 0 || b[ep - 8] != 0 || b[ep + 8] != -P) {
                    return "En passant on " + sqName(ep) + " requires a Black pawn on " + sqName(ep + 8)
                            + " with " + sqName(ep) + " and " + sqName(ep - 8) + " empty.";
                }
            } else {
                if (r != 5) {
                    return "With Black to move, an en passant target square must be on the 3rd rank (e.g. e3).";
                }
                if (b[ep] != 0 || b[ep + 8] != 0 || b[ep - 8] != P) {
                    return "En passant on " + sqName(ep) + " requires a White pawn on " + sqName(ep - 8)
                            + " with " + sqName(ep) + " and " + sqName(ep + 8) + " empty.";
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- names

    static int sq(String name) {
        return (8 - (name.charAt(1) - '0')) * 8 + (name.charAt(0) - 'a');
    }

    static String sqName(int s) {
        return "" + (char) ('a' + s % 8) + (8 - s / 8);
    }

    private static boolean validSq(String u, int off) {
        char f = u.charAt(off), r = u.charAt(off + 1);
        return f >= 'a' && f <= 'h' && r >= '1' && r <= '8';
    }

    String uci(Move m) {
        String s = sqName(m.from) + sqName(m.to);
        if (m.promo != 0) s += "pnbrqk".charAt(m.promo - 1);
        return s;
    }

    Move parseUci(String u) {
        if (u == null || u.length() < 4 || !validSq(u, 0) || !validSq(u, 2)) return null;
        int f = sq(u.substring(0, 2)), t = sq(u.substring(2, 4)), pr = 0;
        if (u.length() > 4) pr = "pnbrqk".indexOf(Character.toLowerCase(u.charAt(4))) + 1;
        for (Move m : legalMoves()) if (m.from == f && m.to == t && m.promo == pr) return m;
        return null;
    }

    // ---------------------------------------------------------------- attacks

    /** Lowest piece type (1..6) of colour byWhite that attacks sq, or 0 if none. */
    int leastAttacker(int sq, boolean byWhite) {
        int r = sq / 8, c = sq % 8, side = byWhite ? 1 : -1, best = 99;
        int pr = byWhite ? r + 1 : r - 1;
        if (pr >= 0 && pr < 8) {
            for (int dc = -1; dc <= 1; dc += 2) {
                int pc = c + dc;
                if (pc >= 0 && pc < 8 && b[pr * 8 + pc] == side * P) best = Math.min(best, P);
            }
        }
        for (int[] d : KN) {
            int rr = r + d[0], cc = c + d[1];
            if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && b[rr * 8 + cc] == side * N) best = Math.min(best, N);
        }
        for (int[] d : DIAG) {
            int rr = r + d[0], cc = c + d[1];
            while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                int v = b[rr * 8 + cc];
                if (v != 0) {
                    if (v == side * B) best = Math.min(best, B);
                    else if (v == side * Q) best = Math.min(best, Q);
                    break;
                }
                rr += d[0];
                cc += d[1];
            }
        }
        for (int[] d : ORTH) {
            int rr = r + d[0], cc = c + d[1];
            while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                int v = b[rr * 8 + cc];
                if (v != 0) {
                    if (v == side * R) best = Math.min(best, R);
                    else if (v == side * Q) best = Math.min(best, Q);
                    break;
                }
                rr += d[0];
                cc += d[1];
            }
        }
        for (int[] d : ALL8) {
            int rr = r + d[0], cc = c + d[1];
            if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && b[rr * 8 + cc] == side * K) best = Math.min(best, K);
        }
        return best == 99 ? 0 : best;
    }

    boolean attacked(int sq, boolean byWhite) {
        return leastAttacker(sq, byWhite) != 0;
    }

    int kingSquare(boolean whiteSide) {
        int k = whiteSide ? K : -K;
        for (int i = 0; i < 64; i++) if (b[i] == k) return i;
        return -1;
    }

    boolean inCheck(boolean whiteSide) {
        int k = kingSquare(whiteSide);
        return k >= 0 && attacked(k, !whiteSide);
    }

    // ---------------------------------------------------------------- move generation

    List<Move> legalMoves() {
        if (legalCache != null) return legalCache;
        List<Move> out = new ArrayList<>(40);
        for (Move m : pseudo()) {
            Position n = make(m);
            if (!n.inCheck(white)) out.add(m);
        }
        legalCache = Collections.unmodifiableList(out);
        return legalCache;
    }

    private static void addPawn(List<Move> m, int from, int to, boolean promo) {
        if (promo) {
            m.add(new Move(from, to, Q));
            m.add(new Move(from, to, R));
            m.add(new Move(from, to, B));
            m.add(new Move(from, to, N));
        } else m.add(new Move(from, to, 0));
    }

    private void slide(List<Move> m, int sq, int side, int[][] dirs) {
        int r = sq / 8, c = sq % 8;
        for (int[] d : dirs) {
            int rr = r + d[0], cc = c + d[1];
            while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                int t = rr * 8 + cc;
                int v = b[t] * side;
                if (v > 0) break;
                m.add(new Move(sq, t, 0));
                if (v < 0) break;
                rr += d[0];
                cc += d[1];
            }
        }
    }

    private List<Move> pseudo() {
        List<Move> m = new ArrayList<>(48);
        int side = white ? 1 : -1;
        for (int sq = 0; sq < 64; sq++) {
            int v = b[sq] * side;
            if (v <= 0) continue;
            int r = sq / 8, c = sq % 8;
            if (v == P) {
                int dir = white ? -1 : 1, startRow = white ? 6 : 1, promoRow = white ? 0 : 7;
                int r1 = r + dir;
                if (r1 >= 0 && r1 <= 7) {
                    int t = r1 * 8 + c;
                    if (b[t] == 0) {
                        addPawn(m, sq, t, r1 == promoRow);
                        if (r == startRow && b[(r + 2 * dir) * 8 + c] == 0) m.add(new Move(sq, (r + 2 * dir) * 8 + c, 0));
                    }
                    for (int dc = -1; dc <= 1; dc += 2) {
                        int c1 = c + dc;
                        if (c1 < 0 || c1 > 7) continue;
                        int t2 = r1 * 8 + c1;
                        if (b[t2] * side < 0) addPawn(m, sq, t2, r1 == promoRow);
                        else if (t2 == ep && b[t2] == 0) m.add(new Move(sq, t2, 0));
                    }
                }
            } else if (v == N) {
                for (int[] d : KN) {
                    int rr = r + d[0], cc = c + d[1];
                    if (rr < 0 || rr > 7 || cc < 0 || cc > 7) continue;
                    int t = rr * 8 + cc;
                    if (b[t] * side <= 0) m.add(new Move(sq, t, 0));
                }
            } else if (v == B) slide(m, sq, side, DIAG);
            else if (v == R) slide(m, sq, side, ORTH);
            else if (v == Q) slide(m, sq, side, ALL8);
            else if (v == K) {
                for (int[] d : ALL8) {
                    int rr = r + d[0], cc = c + d[1];
                    if (rr < 0 || rr > 7 || cc < 0 || cc > 7) continue;
                    int t = rr * 8 + cc;
                    if (b[t] * side <= 0) m.add(new Move(sq, t, 0));
                }
                if (white && sq == 60) {
                    if ((castle & 1) != 0 && b[61] == 0 && b[62] == 0 && b[63] == R
                            && !attacked(60, false) && !attacked(61, false) && !attacked(62, false))
                        m.add(new Move(60, 62, 0));
                    if ((castle & 2) != 0 && b[59] == 0 && b[58] == 0 && b[57] == 0 && b[56] == R
                            && !attacked(60, false) && !attacked(59, false) && !attacked(58, false))
                        m.add(new Move(60, 58, 0));
                } else if (!white && sq == 4) {
                    if ((castle & 4) != 0 && b[5] == 0 && b[6] == 0 && b[7] == -R
                            && !attacked(4, true) && !attacked(5, true) && !attacked(6, true))
                        m.add(new Move(4, 6, 0));
                    if ((castle & 8) != 0 && b[3] == 0 && b[2] == 0 && b[1] == 0 && b[0] == -R
                            && !attacked(4, true) && !attacked(3, true) && !attacked(2, true))
                        m.add(new Move(4, 2, 0));
                }
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- make move

    Position copy() {
        Position p = new Position();
        System.arraycopy(b, 0, p.b, 0, 64);
        p.white = white;
        p.castle = castle;
        p.ep = ep;
        p.half = half;
        p.full = full;
        return p;
    }

    private static int castleMask(int sq) {
        switch (sq) {
            case 60: return ~3;
            case 63: return ~1;
            case 56: return ~2;
            case 4: return ~12;
            case 7: return ~4;
            case 0: return ~8;
            default: return -1;
        }
    }

    Position make(Move m) {
        Position p = copy();
        int pc = b[m.from], abs = Math.abs(pc), cap = b[m.to];
        boolean resetHalf = abs == P || cap != 0;
        p.b[m.to] = pc;
        p.b[m.from] = 0;
        if (abs == P && m.to == ep && cap == 0 && m.from % 8 != m.to % 8) {
            p.b[(m.from / 8) * 8 + m.to % 8] = 0;   // en passant capture
            resetHalf = true;
        }
        if (m.promo != 0) p.b[m.to] = white ? m.promo : -m.promo;
        if (abs == K && Math.abs(m.to - m.from) == 2) {
            if (m.to > m.from) { p.b[m.from + 1] = p.b[m.from + 3]; p.b[m.from + 3] = 0; }
            else { p.b[m.from - 1] = p.b[m.from - 4]; p.b[m.from - 4] = 0; }
        }
        p.castle = castle & castleMask(m.from) & castleMask(m.to);
        p.ep = (abs == P && Math.abs(m.to - m.from) == 16) ? (m.from + m.to) / 2 : -1;
        p.half = resetHalf ? 0 : half + 1;
        p.full = white ? full : full + 1;
        p.white = !white;
        return p;
    }

    // ---------------------------------------------------------------- SAN & lines

    String san(Move m) {
        int pc = Math.abs(b[m.from]);
        StringBuilder s = new StringBuilder();
        boolean cap = b[m.to] != 0 || (pc == P && m.from % 8 != m.to % 8);
        if (pc == K && Math.abs(m.to - m.from) == 2) {
            s.append(m.to > m.from ? "O-O" : "O-O-O");
        } else {
            if (pc != P) {
                s.append("PNBRQK".charAt(pc - 1));
                boolean amb = false, sameFile = false, sameRank = false;
                for (Move o : legalMoves()) {
                    if (o.to == m.to && o.from != m.from && Math.abs(b[o.from]) == pc) {
                        amb = true;
                        if (o.from % 8 == m.from % 8) sameFile = true;
                        if (o.from / 8 == m.from / 8) sameRank = true;
                    }
                }
                if (amb) {
                    if (!sameFile) s.append((char) ('a' + m.from % 8));
                    else if (!sameRank) s.append(8 - m.from / 8);
                    else s.append(sqName(m.from));
                }
            } else if (cap) s.append((char) ('a' + m.from % 8));
            if (cap) s.append('x');
            s.append(sqName(m.to));
            if (m.promo != 0) s.append('=').append("PNBRQK".charAt(m.promo - 1));
        }
        Position n = make(m);
        if (n.inCheck(n.white)) s.append(n.legalMoves().isEmpty() ? '#' : '+');
        return s.toString();
    }

    /** "12. Nf3 Nc6 13. Bb5" for the first maxPlies legal moves of a UCI line. */
    static String formatLine(Position start, List<String> uci, int maxPlies) {
        StringBuilder sb = new StringBuilder();
        Position p = start;
        int n = 0;
        for (String u : uci) {
            if (n >= maxPlies) break;
            Move m = p.parseUci(u);
            if (m == null) break;
            if (p.white) sb.append(p.full).append(". ");
            else if (n == 0) sb.append(p.full).append("... ");
            sb.append(p.san(m)).append(' ');
            p = p.make(m);
            n++;
        }
        return sb.toString().trim();
    }

    /** The valid UCI prefix (max maxPlies) of a line. */
    static List<String> validPrefix(Position start, List<String> uci, int maxPlies) {
        List<String> out = new ArrayList<>();
        Position p = start;
        for (String u : uci) {
            if (out.size() >= maxPlies) break;
            Move m = p.parseUci(u);
            if (m == null) break;
            out.add(u);
            p = p.make(m);
        }
        return out;
    }

    /** Play a (valid prefix of a) UCI line and return the resulting position. */
    static Position playLine(Position start, List<String> uci, int maxPlies) {
        Position p = start;
        int n = 0;
        for (String u : uci) {
            if (n++ >= maxPlies) break;
            Move m = p.parseUci(u);
            if (m == null) break;
            p = p.make(m);
        }
        return p;
    }

    // ---------------------------------------------------------------- material / facts / result

    int material(boolean forWhite) {
        int s = 0;
        for (int v : b) {
            if (v == 0) continue;
            if ((v > 0) == forWhite) s += VAL[Math.abs(v)];
        }
        return s;
    }

    /** Material balance from the given side's point of view (centipawns). */
    int materialDiff(boolean forWhite) {
        int d = material(true) - material(false);
        return forWhite ? d : -d;
    }

    /** Human-readable list of attacked-and-undefended or attacked-by-lower-value pieces (both colours). */
    List<String> looseDescriptions() {
        List<String> out = new ArrayList<>();
        for (int sq = 0; sq < 64; sq++) {
            int v = b[sq], a = Math.abs(v);
            if (v == 0 || a == K) continue;
            boolean pw = v > 0;
            int att = leastAttacker(sq, !pw);
            if (att == 0) continue;
            boolean defended = leastAttacker(sq, pw) != 0;
            String name = (pw ? "White " : "Black ") + NAMES[a] + " on " + sqName(sq);
            if (!defended) out.add(name + " is attacked and undefended");
            else if (VAL[att] < VAL[a]) out.add(name + " is attacked by a lower-value " + NAMES[att]);
        }
        return out;
    }

    private boolean insufficient() {
        int minors = 0;
        for (int v : b) {
            int a = Math.abs(v);
            if (a == P || a == R || a == Q) return false;
            if (a == N || a == B) minors++;
        }
        return minors <= 1;
    }

    /** null while the game is going; otherwise a description of the result. */
    String gameOverReason() {
        if (legalMoves().isEmpty()) {
            if (inCheck(white)) return white ? "Checkmate - Black wins" : "Checkmate - White wins";
            return "Stalemate - draw";
        }
        if (half >= 100) return "Draw by the fifty-move rule";
        if (insufficient()) return "Draw - insufficient material";
        return null;
    }
}