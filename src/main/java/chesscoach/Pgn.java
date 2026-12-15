package chesscoach;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** SAN / PGN helpers built on {@link Position} (which can print SAN but not read it). */
final class Pgn {
    private Pgn() { }

    /** A parsed game: positions.get(0) is the start, positions.get(i+1) follows moves.get(i). */
    record Game(List<Position> positions, List<Move> moves) { }

    private static final Pattern COMMENT = Pattern.compile("\\{[^}]*\\}");
    private static final Pattern LINE_COMMENT = Pattern.compile(";[^\\n]*");
    private static final Pattern VARIATION = Pattern.compile("\\([^()]*\\)");
    private static final Pattern NAG = Pattern.compile("\\$\\d+");
    private static final Pattern MOVE_NUMBER = Pattern.compile("^\\d+\\.+");

    private static String clean(String s) {
        return s.replace("0-0-0", "O-O-O").replace("0-0", "O-O").replaceAll("[+#!?=]", "");
    }

    /** Finds the legal move whose SAN matches the token (check marks / annotations are ignored), or null. */
    static Move parseSan(Position p, String token) {
        String t = clean(token.trim());
        if (t.isEmpty()) return null;
        String dest = null;
        if (!t.startsWith("O-O")) {
            String core = t;
            char last = core.charAt(core.length() - 1);
            if ("QRBNqrbn".indexOf(last) >= 0 && core.length() >= 3 && Character.isDigit(core.charAt(core.length() - 2))) {
                core = core.substring(0, core.length() - 1);
            }
            if (core.length() < 2) return null;
            dest = core.substring(core.length() - 2);
        }
        for (Move m : p.legalMoves()) {
            if (dest != null && !Position.sqName(m.to).equals(dest)) continue;
            if (clean(p.san(m)).equals(t)) return m;
        }
        return null;
    }

    /** SAN tokens of a movetext (move numbers, comments, variations, NAGs and results removed). */
    static List<String> tokens(String movetext) {
        String t = COMMENT.matcher(movetext).replaceAll(" ");
        t = LINE_COMMENT.matcher(t).replaceAll(" ");
        String prev;
        do {
            prev = t;
            t = VARIATION.matcher(t).replaceAll(" ");
        } while (!t.equals(prev));
        t = NAG.matcher(t).replaceAll(" ");
        List<String> out = new ArrayList<>();
        for (String tok : t.trim().split("\\s+")) {
            tok = MOVE_NUMBER.matcher(tok).replaceFirst("");
            if (tok.isEmpty() || tok.equals("*") || tok.equals("1-0") || tok.equals("0-1") || tok.equals("1/2-1/2")) continue;
            out.add(tok);
        }
        return out;
    }

    /** Parses a full PGN (headers + movetext) from the standard start position; null if non-standard or illegal. */
    static Game parseGame(String pgn) {
        if (pgn == null || pgn.isBlank()) return null;
        StringBuilder body = new StringBuilder();
        for (String line : pgn.split("\\R")) {
            String l = line.trim();
            if (l.startsWith("[")) {
                String u = l.toUpperCase();
                if (u.startsWith("[FEN ") || u.startsWith("[SETUP ")) return null;   // chess960 / custom start
                continue;
            }
            body.append(l).append(' ');
        }
        return parseMoves(Position.fromFen(Position.START_FEN), body.toString());
    }

    /** Plays SAN movetext from a start position; null as soon as a token is not a legal move. */
    static Game parseMoves(Position start, String movetext) {
        List<Position> ps = new ArrayList<>();
        List<Move> ms = new ArrayList<>();
        Position cur = start;
        ps.add(cur);
        for (String tok : tokens(movetext)) {
            Move m = parseSan(cur, tok);
            if (m == null) return null;
            ms.add(m);
            cur = cur.make(m);
            ps.add(cur);
        }
        return new Game(ps, ms);
    }
}
