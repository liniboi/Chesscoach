package chesscoach;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Loads the ladder puzzles (/puzzles.csv) and reads/writes ~/.chesscoach/my_puzzles.json. */
final class PuzzleStore {
    private PuzzleStore() { }

    record Loaded(List<Puzzle> puzzles, String source) { }

    /** Keeps memory small even if somebody drops the 4-million-row Lichess dump in as puzzles.csv. */
    private static final int BUCKET_CAP = 300;     // per 25-point rating bucket
    private static final int TOTAL_CAP = 60_000;

    static File dir() { return new File(System.getProperty("user.home"), ".chesscoach"); }

    static File mineFile() { return new File(dir(), "my_puzzles.json"); }

    // ---------------------------------------------------------------- ladder puzzles

    /** Classpath /puzzles.csv, else ~/.chesscoach/puzzles.csv, else the built-in sample list. */
    static Loaded loadLadder() {
        try (InputStream in = PuzzleStore.class.getResourceAsStream("/puzzles.csv")) {
            if (in != null) {
                List<Puzzle> l = parseCsv(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
                if (!l.isEmpty()) return new Loaded(l, "puzzles.csv (" + l.size() + " puzzles)");
            }
        } catch (IOException | RuntimeException ignored) { }
        File f = new File(dir(), "puzzles.csv");
        if (f.isFile()) {
            try (BufferedReader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                List<Puzzle> l = parseCsv(r);
                if (!l.isEmpty()) return new Loaded(l, f.getName() + " (" + l.size() + " puzzles)");
            } catch (IOException | RuntimeException ignored) { }
        }
        List<Puzzle> fb = fallback();
        return new Loaded(fb, "built-in sample list (" + fb.size() + " puzzles) - add /puzzles.csv for more");
    }

    static List<Puzzle> fallback() {
        try {
            return parseCsv(new BufferedReader(new java.io.StringReader(String.join("\n", FALLBACK_CSV))));
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Header-driven CSV (id,fen,moves,rating,themes - extra Lichess columns are ignored). */
    static List<Puzzle> parseCsv(BufferedReader r) throws IOException {
        List<Puzzle> out = new ArrayList<>();
        Map<Integer, Integer> perBucket = new HashMap<>();
        int cId = 0, cFen = 1, cMoves = 2, cRating = 3, cThemes = 4;
        String line = r.readLine();
        if (line == null) return out;
        List<String> head = splitCsv(line);
        boolean hasHeader = false;
        for (int i = 0; i < head.size(); i++) {
            String h = head.get(i).trim().toLowerCase(Locale.ROOT);
            if (h.equals("fen")) { hasHeader = true; cFen = i; }
            else if (h.equals("id") || h.equals("puzzleid")) cId = i;
            else if (h.equals("moves")) cMoves = i;
            else if (h.equals("rating")) cRating = i;
            else if (h.equals("themes")) cThemes = i;
        }
        if (!hasHeader) { cId = 0; cFen = 1; cMoves = 2; cRating = 3; cThemes = 4; }
        int need = Math.max(Math.max(cId, cFen), Math.max(cMoves, Math.max(cRating, cThemes)));
        for (String ln = hasHeader ? r.readLine() : line; ln != null; ln = r.readLine()) {
            if (ln.isBlank()) continue;
            List<String> f = splitCsv(ln);
            if (f.size() <= Math.min(need, 3)) continue;
            try {
                String fen = f.get(cFen).trim();
                List<String> moves = new ArrayList<>();
                for (String m : f.get(cMoves).trim().split("\\s+")) if (!m.isEmpty()) moves.add(m);
                if (moves.size() < 2 || fen.isEmpty()) continue;
                int rating = Integer.parseInt(f.get(cRating).trim());
                int bucket = rating / 25;
                int c = perBucket.merge(bucket, 1, Integer::sum);
                if (c > BUCKET_CAP) continue;
                String themes = cThemes < f.size() ? f.get(cThemes).trim() : "";
                out.add(new Puzzle(f.get(cId).trim(), fen, moves, rating, themes, true, List.of()));
                if (out.size() >= TOTAL_CAP) break;
            } catch (RuntimeException e) {
                // skip malformed row
            }
        }
        return out;
    }

    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                    else q = false;
                } else sb.append(c);
            } else if (c == '"') q = true;
            else if (c == ',') { out.add(sb.toString()); sb.setLength(0); }
            else sb.append(c);
        }
        out.add(sb.toString());
        return out;
    }

    // ---------------------------------------------------------------- my mistakes

    static List<Puzzle> loadMine() {
        File f = mineFile();
        List<Puzzle> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            Object root = Json.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8));
            for (Object o : Json.list(Json.map(root).get("puzzles"))) {
                Puzzle p = Puzzle.fromJson(Json.map(o));
                if (p != null) out.add(p);
            }
        } catch (IOException | RuntimeException e) {
            // unreadable file: start empty (the old file is overwritten on the next save)
        }
        return out;
    }

    static synchronized void saveMine(List<Puzzle> list) throws IOException {
        File f = mineFile();
        File d = f.getParentFile();
        if (d != null) d.mkdirs();
        List<Object> arr = new ArrayList<>();
        for (Puzzle p : list) arr.add(p.toJson());
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("puzzles", arr);
        File tmp = new File(d, f.getName() + ".tmp");
        Files.writeString(tmp.toPath(), Json.write(root), StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    // ---------------------------------------------------------------- built-in sample puzzles (id,fen,moves,rating,themes)

    private static final String[] FALLBACK_CSV = {
        "id,fen,moves,rating,themes",
        "s01,6k1/p4ppp/8/8/8/8/5PPP/3R2K1 b - - 0 1,a7a6 d1d8,500,mateIn1 backRankMate short",
        "s02,rnbqkbnr/pppp1ppp/8/4p3/8/5P2/PPPPP1PP/RNBQKBNR w KQkq - 0 2,g2g4 d8h4,520,mateIn1 opening short",
        "s03,r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5Q2/PPPP1PPP/RNB1K1NR b KQkq - 5 3,a7a6 f3f7,560,mateIn1 opening short",
        "s04,6rk/p5pp/8/4N3/8/8/8/6K1 b - - 0 1,a7a6 e5f7,600,mateIn1 smotheredMate short",
        "s05,rn1qkbnr/ppp2ppp/3p4/4p3/2B1P1b1/2N2N2/PPPP1PPP/R1BQK2R b KQkq - 4 4,g7g6 f3e5 g4d1 c4f7 e8e7 c3d5,900,mateIn3 sacrifice opening",
        "s06,r1b1kbnr/pppp1ppp/8/4N1q1/2BnP3/8/PPPP1PPP/RNBQK2R w KQkq - 1 5,e5f7 g5g2 h1f1 g2e4 c4e2 d4f3,1000,mateIn3 opening",
        "s07,r1bqkb1r/pppn1ppp/5n2/3p2B1/3P4/2N5/PP2PPPP/R2QKBNR w KQkq - 0 6,c3d5 f6d5 g5d8 f8b4,1100,advantage opening",
        "s08,r1bqkb1r/ppp2ppp/2n2n2/3Pp1N1/2B5/8/PPPP1PPP/RNBQK2R b KQkq - 0 5,f6d5 g5f7 e8f7 d1f3 f7e6 b1c3,1250,advantage sacrifice opening",
    };
}
