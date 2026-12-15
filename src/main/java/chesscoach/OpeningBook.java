package chesscoach;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * A repertoire opening as a tree of the app's own {@link MoveNode}s. JSON format:
 * { "id", "name", "eco", "color": "white"|"black", "intro",
 *   "lines": [ { "name": "...", "pgn": "1. e4 e5 2. f4 ...", "notes": { "2.f4": "text", "2...exf4": "text" } } ] }
 * Lines are merged on shared prefixes; the first line listed is the main line. Every move is validated by the rules engine.
 */
final class OpeningBook {
    record Result(List<OpeningBook> books, List<String> errors) { }

    private static final String[] BUILT_IN = {
            // White openings
            "/openings/kings_gambit.json",
            "/openings/ruy_lopez.json",
            "/openings/italian_game.json",
            "/openings/scotch_game.json",
            "/openings/queens_gambit.json",
            "/openings/english_opening.json",
            "/openings/london_system.json",
            "/openings/vienna_game.json",
            "/openings/four_knights_game.json",
            "/openings/reti_opening.json",
            "/openings/bird_opening.json",
            // Black openings
            "/openings/sicilian_defense.json",
            "/openings/french_defense.json",
            "/openings/caro_kann_defense.json",
            "/openings/kings_indian_defense.json",
            "/openings/nimzo_indian_defense.json",
            "/openings/grunfeld_defense.json",
            "/openings/slav_defense.json",
            "/openings/pirc_defense.json",
            "/openings/scandinavian_defense.json",
            "/openings/dutch_defense.json"
    };

    final String id, name, eco, intro;
    final boolean userWhite;
    final MoveNode root = new MoveNode(Position.fromFen(Position.START_FEN));
    private final Map<MoveNode, String> notes = new IdentityHashMap<>();
    private final Map<MoveNode, String> lineNames = new IdentityHashMap<>();

    private OpeningBook(String id, String name, String eco, String intro, boolean userWhite) {
        this.id = id;
        this.name = name;
        this.eco = eco;
        this.intro = intro;
        this.userWhite = userWhite;
    }

    String note(MoveNode n) { return notes.get(n); }

    String lineName(MoveNode n) { return lineNames.get(n); }

    /** Name of this node's own line, or of the first named line found below it. */
    String lineNameBelow(MoveNode n) {
        MoveNode c = n;
        while (c != null) {
            String s = lineNames.get(c);
            if (s != null) return s;
            if (c.children.isEmpty()) break;
            c = c.children.get(Math.min(c.activeIdx, c.children.size() - 1));
        }
        return null;
    }

    /** True if the move leading into n was played by the trained side. */
    boolean isUserMove(MoveNode n) { return n.parent != null && n.parent.pos.white == userWhite; }

    /** Stable id of a node: the UCI moves from the start position. */
    static String pathKey(MoveNode n) {
        List<String> u = new ArrayList<>();
        for (MoveNode q = n; q != null && q.ply != null; q = q.parent) u.add(0, q.ply.before.uci(q.move));
        return String.join(" ", u);
    }

    List<MoveNode> leaves() {
        List<MoveNode> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static void collect(MoveNode n, List<MoveNode> out) {
        if (n.children.isEmpty()) { if (!n.isRoot()) out.add(n); return; }
        for (MoveNode c : n.children) collect(c, out);
    }

    static List<MoveNode> pathTo(MoveNode n) {
        List<MoveNode> p = new ArrayList<>();
        for (MoveNode q = n; q != null; q = q.parent) p.add(0, q);
        return p;
    }

    @Override public String toString() { return name; }

    // ---------------------------------------------------------------- loading

    static Result loadAll() {
        List<OpeningBook> books = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (String res : BUILT_IN) {
            try (InputStream in = OpeningBook.class.getResourceAsStream(res)) {
                if (in == null) { errors.add("Missing resource " + res); continue; }
                books.add(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            } catch (IOException | RuntimeException e) {
                errors.add(res + ": " + e.getMessage());
            }
        }
        File[] extra = new File(PuzzleStore.dir(), "openings").listFiles((d, n) -> n.toLowerCase().endsWith(".json"));
        if (extra != null) {
            java.util.Arrays.sort(extra);
            for (File f : extra) {
                try {
                    books.add(parse(Files.readString(f.toPath(), StandardCharsets.UTF_8)));
                } catch (IOException | RuntimeException e) {
                    errors.add(f.getName() + ": " + e.getMessage());
                }
            }
        }
        return new Result(books, errors);
    }

    static OpeningBook parse(String json) {
        Map<String, Object> m = Json.map(Json.parse(json));
        String name = Json.str(m.get("name"), "");
        if (name.isEmpty()) throw new IllegalArgumentException("missing \"name\"");
        OpeningBook b = new OpeningBook(Json.str(m.get("id"), name.toLowerCase().replaceAll("[^a-z0-9]+", "-")), name,
                Json.str(m.get("eco"), ""), Json.str(m.get("intro"), ""), !"black".equalsIgnoreCase(Json.str(m.get("color"), "white")));
        int li = 0;
        for (Object lo : Json.list(m.get("lines"))) {
            li++;
            Map<String, Object> line = Json.map(lo);
            Map<String, Object> notes = Json.map(line.get("notes"));
            MoveNode cur = b.root;
            int ply = 0;
            for (String tok : Pgn.tokens(Json.str(line.get("pgn"), ""))) {
                ply++;
                Move mv = Pgn.parseSan(cur.pos, tok);
                if (mv == null) throw new IllegalArgumentException("line " + li + " (" + Json.str(line.get("name"), "?") + "): illegal move \"" + tok + "\" at half-move " + ply);
                MoveNode child = cur.findChild(mv);
                if (child == null) child = cur.addChild(new Ply(cur.pos, mv), false);
                String key = child.ply.numberedSan().replace(" ", "");
                Object note = notes.get(key);
                if (note instanceof String s && !s.isBlank()) b.notes.putIfAbsent(child, s);
                cur = child;
            }
            String ln = Json.str(line.get("name"), "");
            if (!ln.isEmpty() && !cur.isRoot()) b.lineNames.putIfAbsent(cur, ln);
        }
        if (b.root.children.isEmpty()) throw new IllegalArgumentException("no lines");
        return b;
    }
}