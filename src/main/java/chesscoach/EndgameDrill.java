package chesscoach;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Curated endgame drill definition, bundled resource loader (/endgames/endgames.json),
 * and persistent completion/mastery store (~/.chesscoach/endgame_progress.json).
 */
final class EndgameDrill {
    enum Goal {
        WIN("Win"),
        DRAW("Draw");

        final String label;

        Goal(String label) { this.label = label; }
    }

    static final String CAT_PAWN = "Pawn Endgames";
    static final String CAT_ROOK = "Rook Endgames";
    static final String CAT_MINOR_QUEEN = "Minor Piece & Queen Endgames";

    final String id;
    final String category;
    final String title;
    final String fen;
    final boolean userWhite;
    final Goal goal;
    final String principle;
    final String hintText;
    final List<String> keySquares;

    EndgameDrill(String id, String category, String title, String fen, boolean userWhite,
                 Goal goal, String principle, String hintText, List<String> keySquares) {
        this.id = id;
        this.category = category;
        this.title = title;
        this.fen = fen;
        this.userWhite = userWhite;
        this.goal = goal;
        this.principle = principle;
        this.hintText = hintText;
        this.keySquares = keySquares == null ? List.of() : List.copyOf(keySquares);
    }

    Position startPosition() {
        return Position.fromFen(fen);
    }

    @Override
    public String toString() {
        return title;
    }

    // ================================================================ Resource Loader

    static List<EndgameDrill> loadAll() {
        List<EndgameDrill> out = new ArrayList<>();
        try (InputStream in = EndgameDrill.class.getResourceAsStream("/endgames/endgames.json")) {
            if (in == null) return out;
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Object parsed = new MiniJson(text).parseValue();
            if (!(parsed instanceof List<?> list)) return out;
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                EndgameDrill d = fromMap(m);
                if (d != null) out.add(d);
            }
        } catch (Exception ignored) {
        }
        return Collections.unmodifiableList(out);
    }

    private static EndgameDrill fromMap(Map<?, ?> m) {
        String id = str(m.get("id"));
        String category = str(m.get("category"));
        String title = str(m.get("title"));
        String fen = str(m.get("fen"));
        if (id.isEmpty() || category.isEmpty() || title.isEmpty() || fen.isEmpty()) return null;

        try {
            Position p = Position.fromFen(fen);
            if (p.validateSetup() != null) return null;
        } catch (Exception e) {
            return null;
        }

        boolean userWhite = bool(m.get("userWhite"), true);
        String goalStr = str(m.get("goal"));
        Goal goal = "DRAW".equalsIgnoreCase(goalStr) ? Goal.DRAW : Goal.WIN;
        String principle = str(m.get("principle"));
        String hintText = str(m.get("hintText"));

        List<String> squares = new ArrayList<>();
        Object ks = m.get("keySquares");
        if (ks instanceof List<?> klist) {
            for (Object sq : klist) {
                if (sq instanceof String s && !s.isBlank()) squares.add(s.trim());
            }
        }
        return new EndgameDrill(id, category, title, fen, userWhite, goal, principle, hintText, squares);
    }

    private static String str(Object o) {
        return o instanceof String s ? s.trim() : "";
    }

    private static boolean bool(Object o, boolean def) {
        return o instanceof Boolean b ? b : def;
    }

    // ================================================================ Persistent Progress

    static final class Stat {
        int attempts;
        int completions;
        boolean mastered;
        String lastResult = "";
    }

    static final class Progress {
        private static final Path FILE = Path.of(System.getProperty("user.home"), ".chesscoach", "endgame_progress.json");
        private final Map<String, Stat> stats = new LinkedHashMap<>();

        static Progress load() {
            Progress p = new Progress();
            if (!Files.isRegularFile(FILE)) return p;
            try {
                String text = Files.readString(FILE, StandardCharsets.UTF_8);
                Object parsed = new MiniJson(text).parseValue();
                if (parsed instanceof Map<?, ?> root) {
                    Object entriesObj = root.containsKey("drills") ? root.get("drills") : root;
                    if (entriesObj instanceof Map<?, ?> entries) {
                        for (Map.Entry<?, ?> e : entries.entrySet()) {
                            if (!(e.getKey() instanceof String id) || !(e.getValue() instanceof Map<?, ?> vm)) continue;
                            Stat st = new Stat();
                            st.attempts = intVal(vm.get("attempts"));
                            st.completions = intVal(vm.get("completions"));
                            st.mastered = bool(vm.get("mastered"), st.completions > 0);
                            st.lastResult = str(vm.get("lastResult"));
                            p.stats.put(id, st);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return p;
        }

        Stat get(String id) {
            return stats.get(id);
        }

        void recordSuccess(String id, boolean withoutHint, String resultLabel) {
            Stat st = stats.computeIfAbsent(id, k -> new Stat());
            st.attempts++;
            st.completions++;
            if (withoutHint || st.completions >= 2) st.mastered = true;
            st.lastResult = resultLabel;
        }

        void recordFailure(String id, String resultLabel) {
            Stat st = stats.computeIfAbsent(id, k -> new Stat());
            st.attempts++;
            st.lastResult = resultLabel;
        }

        void resetAll() {
            stats.clear();
        }

        void save() throws IOException {
            Files.createDirectories(FILE.getParent());
            StringBuilder sb = new StringBuilder();
            sb.append("{\n  \"drills\": {\n");
            int idx = 0;
            int n = stats.size();
            for (Map.Entry<String, Stat> e : stats.entrySet()) {
                Stat st = e.getValue();
                sb.append("    \"").append(escape(e.getKey())).append("\": { ");
                sb.append("\"attempts\": ").append(st.attempts).append(", ");
                sb.append("\"completions\": ").append(st.completions).append(", ");
                sb.append("\"mastered\": ").append(st.mastered).append(", ");
                sb.append("\"lastResult\": \"").append(escape(st.lastResult)).append("\" }");
                if (++idx < n) sb.append(',');
                sb.append('\n');
            }
            sb.append("  }\n}\n");
            Files.writeString(FILE, sb.toString(), StandardCharsets.UTF_8);
        }

        private static int intVal(Object o) {
            return o instanceof Number num ? num.intValue() : 0;
        }

        private static String escape(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder(s.length() + 8);
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '\\' -> sb.append("\\\\");
                    case '"' -> sb.append("\\\"");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> sb.append(c);
                }
            }
            return sb.toString();
        }
    }

    // ================================================================ Minimal Self-Contained JSON Parser

    private static final class MiniJson {
        private final String s;
        private int i;

        MiniJson(String s) {
            this.s = s == null ? "" : s;
        }

        Object parseValue() {
            skipWs();
            if (i >= s.length()) return null;
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; // '{'
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (i < s.length()) {
                skipWs();
                if (i >= s.length() || s.charAt(i) != '"') break;
                String k = parseString();
                skipWs();
                if (i < s.length() && s.charAt(i) == ':') i++;
                Object v = parseValue();
                m.put(k, v);
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                if (i < s.length() && s.charAt(i) == '}') { i++; break; }
                break;
            }
            return m;
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            i++; // '['
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
            while (i < s.length()) {
                list.add(parseValue());
                skipWs();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                if (i < s.length() && s.charAt(i) == ']') { i++; break; }
                break;
            }
            return list;
        }

        private String parseString() {
            i++; // '"'
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\' && i < s.length()) {
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (i + 4 <= s.length()) {
                                try {
                                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                                    i += 4;
                                } catch (NumberFormatException ignored) { }
                            }
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Boolean parseBoolean() {
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            return Boolean.FALSE;
        }

        private Object parseNull() {
            if (s.startsWith("null", i)) i += 4;
            return null;
        }

        private Number parseNumber() {
            int start = i;
            while (i < s.length()) {
                char c = s.charAt(i);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') i++;
                else break;
            }
            String num = s.substring(start, i);
            try {
                if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
                return Long.parseLong(num);
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        private void skipWs() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }
    }
}
