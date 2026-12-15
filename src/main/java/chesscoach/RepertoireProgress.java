package chesscoach;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** Per-node drill statistics, stored in ~/.chesscoach/repertoire_progress.json as { bookId: { pathKey: {ok,bad,streak,last} } }. */
final class RepertoireProgress {
    static final int MASTERED_STREAK = 3;

    static final class Stat {
        int ok, bad, streak;
        long last;                 // epoch day of the last attempt
        boolean mastered() { return streak >= MASTERED_STREAK; }
    }

    private final Map<String, Map<String, Stat>> data = new LinkedHashMap<>();

    static File file() { return new File(PuzzleStore.dir(), "repertoire_progress.json"); }

    static RepertoireProgress load() {
        RepertoireProgress p = new RepertoireProgress();
        File f = file();
        if (!f.isFile()) return p;
        try {
            Map<String, Object> root = Json.map(Json.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8)));
            for (Map.Entry<String, Object> be : root.entrySet()) {
                Map<String, Stat> nodes = new LinkedHashMap<>();
                for (Map.Entry<String, Object> ne : Json.map(be.getValue()).entrySet()) {
                    Map<String, Object> s = Json.map(ne.getValue());
                    Stat st = new Stat();
                    st.ok = (int) Json.lng(s.get("ok"), 0);
                    st.bad = (int) Json.lng(s.get("bad"), 0);
                    st.streak = (int) Json.lng(s.get("streak"), 0);
                    st.last = Json.lng(s.get("last"), 0);
                    nodes.put(ne.getKey(), st);
                }
                p.data.put(be.getKey(), nodes);
            }
        } catch (IOException | RuntimeException e) {
            // unreadable: start fresh, the file is rewritten on the next save
        }
        return p;
    }

    /** Null if the node was never drilled. */
    Stat get(String bookId, String key) {
        Map<String, Stat> m = data.get(bookId);
        return m == null ? null : m.get(key);
    }

    private Stat stat(String bookId, String key) {
        return data.computeIfAbsent(bookId, k -> new LinkedHashMap<>()).computeIfAbsent(key, k -> new Stat());
    }

    void recordOk(String bookId, String key) {
        Stat s = stat(bookId, key);
        s.ok++;
        s.streak++;
        s.last = LocalDate.now().toEpochDay();
    }

    void recordBad(String bookId, String key) {
        Stat s = stat(bookId, key);
        s.bad++;
        s.streak = 0;
        s.last = LocalDate.now().toEpochDay();
    }

    void reset(String bookId) { data.remove(bookId); }

    synchronized void save() throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Stat>> be : data.entrySet()) {
            Map<String, Object> nodes = new LinkedHashMap<>();
            for (Map.Entry<String, Stat> ne : be.getValue().entrySet()) {
                Stat s = ne.getValue();
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("ok", s.ok);
                o.put("bad", s.bad);
                o.put("streak", s.streak);
                o.put("last", s.last);
                nodes.put(ne.getKey(), o);
            }
            root.put(be.getKey(), nodes);
        }
        File f = file();
        File d = f.getParentFile();
        if (d != null) d.mkdirs();
        File tmp = new File(d, f.getName() + ".tmp");
        Files.writeString(tmp.toPath(), Json.write(root), StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
}
