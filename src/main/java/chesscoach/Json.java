package chesscoach;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader/writer (no external dependency). Objects -> LinkedHashMap, arrays -> ArrayList, numbers -> Long/Double. */
final class Json {
    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    // ---------------------------------------------------------------- reading

    /** Parses a JSON document; throws IllegalArgumentException on malformed input. */
    static Object parse(String text) {
        Json j = new Json(text == null ? "" : text);
        j.ws();
        Object v = j.value();
        j.ws();
        if (j.i != j.s.length()) throw j.err("Unexpected trailing data");
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) { return o instanceof Map ? (Map<String, Object>) o : Map.of(); }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) { return o instanceof List ? (List<Object>) o : List.of(); }

    static String str(Object o, String def) { return o instanceof String x ? x : def; }

    static long lng(Object o, long def) { return o instanceof Number n ? n.longValue() : def; }

    static boolean bool(Object o, boolean def) { return o instanceof Boolean b ? b : def; }

    private IllegalArgumentException err(String m) { return new IllegalArgumentException("JSON: " + m + " at " + i); }

    private void ws() { while (i < s.length() && s.charAt(i) <= ' ') i++; }

    private Object value() {
        if (i >= s.length()) throw err("Unexpected end");
        char c = s.charAt(i);
        switch (c) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't': expect("true"); return Boolean.TRUE;
            case 'f': expect("false"); return Boolean.FALSE;
            case 'n': expect("null"); return null;
            default: return number();
        }
    }

    private void expect(String w) {
        if (!s.startsWith(w, i)) throw err("Expected " + w);
        i += w.length();
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw err("Expected key");
            String k = string();
            ws();
            if (i >= s.length() || s.charAt(i++) != ':') throw err("Expected ':'");
            ws();
            m.put(k, value());
            ws();
            if (i >= s.length()) throw err("Unterminated object");
            char c = s.charAt(i++);
            if (c == '}') return m;
            if (c != ',') throw err("Expected ',' or '}'");
        }
    }

    private List<Object> array() {
        List<Object> a = new ArrayList<>();
        i++;
        ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return a; }
        while (true) {
            ws();
            a.add(value());
            ws();
            if (i >= s.length()) throw err("Unterminated array");
            char c = s.charAt(i++);
            if (c == ']') return a;
            if (c != ',') throw err("Expected ',' or ']'");
        }
    }

    private String string() {
        StringBuilder sb = new StringBuilder();
        i++;
        while (true) {
            if (i >= s.length()) throw err("Unterminated string");
            char c = s.charAt(i++);
            if (c == '"') return sb.toString();
            if (c != '\\') { sb.append(c); continue; }
            if (i >= s.length()) throw err("Bad escape");
            char e = s.charAt(i++);
            switch (e) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'u':
                    if (i + 4 > s.length()) throw err("Bad unicode escape");
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    } catch (NumberFormatException ex) {
                        throw err("Bad unicode escape");
                    }
                    i += 4;
                    break;
                default: sb.append(e);
            }
        }
    }

    private Object number() {
        int st = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (st == i) throw err("Unexpected character '" + s.charAt(i) + "'");
        String t = s.substring(st, i);
        try {
            if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) return Long.parseLong(t);
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            throw err("Bad number " + t);
        }
    }

    // ---------------------------------------------------------------- writing

    /** Pretty-prints Map / List / String / Number / Boolean / null. */
    static String write(Object o) {
        StringBuilder sb = new StringBuilder();
        w(o, sb, 0);
        sb.append('\n');
        return sb.toString();
    }

    private static void indent(StringBuilder sb, int n) { for (int k = 0; k < n; k++) sb.append("  "); }

    private static boolean scalar(Object o) { return !(o instanceof Map) && !(o instanceof List); }

    private static void w(Object o, StringBuilder sb, int ind) {
        if (o == null) sb.append("null");
        else if (o instanceof String x) quote(x, sb);
        else if (o instanceof Number || o instanceof Boolean) sb.append(o);
        else if (o instanceof Map<?, ?> m) {
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append("{\n");
            int n = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                indent(sb, ind + 1);
                quote(String.valueOf(e.getKey()), sb);
                sb.append(": ");
                w(e.getValue(), sb, ind + 1);
                if (++n < m.size()) sb.append(',');
                sb.append('\n');
            }
            indent(sb, ind);
            sb.append('}');
        } else if (o instanceof List<?> l) {
            boolean flat = true;
            for (Object x : l) if (!scalar(x)) { flat = false; break; }
            if (l.isEmpty()) { sb.append("[]"); return; }
            if (flat) {
                sb.append('[');
                for (int k = 0; k < l.size(); k++) {
                    if (k > 0) sb.append(", ");
                    w(l.get(k), sb, ind);
                }
                sb.append(']');
                return;
            }
            sb.append("[\n");
            for (int k = 0; k < l.size(); k++) {
                indent(sb, ind + 1);
                w(l.get(k), sb, ind + 1);
                if (k + 1 < l.size()) sb.append(',');
                sb.append('\n');
            }
            indent(sb, ind);
            sb.append(']');
        } else quote(String.valueOf(o), sb);
    }

    private static void quote(String x, StringBuilder sb) {
        sb.append('"');
        for (int k = 0; k < x.length(); k++) {
            char c = x.charAt(k);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }
}
