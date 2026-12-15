package chesscoach;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Lichess opening-explorer client (HTTP/1.1, no JSON library). Requests are serialised on one thread - Lichess asks
 * for one request at a time - and answers are cached per position (FEN without move counters).
 * Lichess now requires a free personal access token (no scopes) on every explorer request; it is read from the
 * supplier (config.properties "lichess.token"). Both explorer hosts are tried; the one that answers last is preferred.
 */
final class OpeningExplorerClient implements AutoCloseable {
    /** Tab 1 only looks the opening up for this many half-moves from the start. */
    static final int BOOK_PLIES = 14;

    private static final String[] HOSTS = {"https://explorer.lichess.ovh", "https://explorer.lichess.org"};
    private static final String QUERY = "&ratings=1600,1800,2000&speeds=rapid,classical&moves=8&topGames=0&recentGames=0";
    private static final long MIN_REQUEST_GAP_MS = 150L;

    enum State { OK, NEEDS_TOKEN, RATE_LIMITED, OFFLINE }

    /** Fatal for the current request: do not try the other host. */
    private static final class Stop extends IOException {
        private static final long serialVersionUID = 1L;
        Stop(String m) { super(m); }
    }

    private final Supplier<String> token;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "explorer");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, OpeningInfo> cache = Collections.synchronizedMap(new LinkedHashMap<String, OpeningInfo>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, OpeningInfo> e) { return size() > 300; }
    });

    private volatile int host;
    private volatile State state = State.OK;
    private volatile String lastError = "";
    private volatile long blockedUntil;
    private volatile long lastRequestAt;
    private volatile String failedToken;

    OpeningExplorerClient(Supplier<String> token) { this.token = token; }

    State state() { return state; }

    String lastError() { return lastError; }

    /** FEN without halfmove/fullmove counters: transpositions share one cache entry. */
    private static String key(String fen) {
        String[] t = fen.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(4, t.length); i++) sb.append(i == 0 ? "" : " ").append(t[i]);
        return sb.toString();
    }

    /** Cached answer or null; never touches the network. */
    OpeningInfo peek(String fen) { return cache.get(key(fen)); }

    /** Nearest named opening on the way from the start to this node, using cached answers only. */
    OpeningInfo nameFor(MoveNode n) {
        for (MoveNode q = n; q != null; q = q.parent) {
            OpeningInfo i = peek(q.fenAfter);
            if (i != null && i.named()) return i;
        }
        return null;
    }

    /** Blocking lookup for worker threads (never call from the EDT). */
    OpeningInfo get(String fen) throws IOException, InterruptedException {
        OpeningInfo c = peek(fen);
        if (c != null) return c;
        try {
            return exec.submit(() -> fetch(fen, () -> true)).get();
        } catch (ExecutionException e) {
            Throwable t = e.getCause();
            if (t instanceof IOException io) throw io;
            throw new IOException(String.valueOf(t), t);
        }
    }

    /** Non-blocking lookup; callbacks run on the explorer thread (wrap them in invokeLater for Swing). */
    void fetchAsync(String fen, BooleanSupplier stillWanted, Consumer<OpeningInfo> ok, Consumer<String> fail) {
        OpeningInfo c = peek(fen);
        if (c != null) { ok.accept(c); return; }
        exec.submit(() -> {
            if (!stillWanted.getAsBoolean()) return;
            try {
                OpeningInfo info = fetch(fen, stillWanted);
                if (info != null && stillWanted.getAsBoolean()) ok.accept(info);
            } catch (IOException e) {
                if (stillWanted.getAsBoolean()) fail.accept(e.getMessage());
            }
        });
    }

    private OpeningInfo fetch(String fen, BooleanSupplier stillWanted) throws IOException {
        OpeningInfo c = peek(fen);
        if (c != null) return c;
        String tok = token.get() == null ? "" : token.get().trim();
        if (state == State.NEEDS_TOKEN && tok.equals(failedToken)) throw new IOException(lastError);
        if (System.currentTimeMillis() < blockedUntil) throw new IOException(lastError);

        long waitMs = lastRequestAt + MIN_REQUEST_GAP_MS - System.currentTimeMillis();
        if (waitMs > 0) {
            try {
                Thread.sleep(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            }
            if (!stillWanted.getAsBoolean()) return null;
            c = peek(fen);
            if (c != null) return c;
        }

        IOException last = null;
        for (int n = 0; n < HOSTS.length; n++) {
            if (!stillWanted.getAsBoolean()) return null;
            int idx = (host + n) % HOSTS.length;
            try {
                lastRequestAt = System.currentTimeMillis();
                HttpResponse<String> r = send(HOSTS[idx], fen, tok);
                int sc = r.statusCode();
                if (sc == 200) {
                    OpeningInfo info = parse(r.body());
                    host = idx;
                    state = State.OK;
                    cache.put(key(fen), info);
                    return info;
                }
                if (sc == 401 || sc == 403) {
                    state = State.NEEDS_TOKEN;
                    failedToken = tok;
                    lastError = tok.isEmpty()
                            ? "The Lichess opening explorer needs a free personal access token - add it in Settings."
                            : "Lichess rejected the access token - check it in Settings.";
                    throw new Stop(lastError);
                }
                if (sc == 429) {
                    state = State.RATE_LIMITED;
                    long retryMs = retryAfterMs(r);
                    blockedUntil = System.currentTimeMillis() + retryMs;
                    lastError = "Lichess explorer is rate limiting requests - pausing for " + Math.max(1, retryMs / 1000) + "s.";
                    throw new Stop(lastError);
                }
                last = new IOException("HTTP " + sc);
            } catch (Stop s) {
                throw s;
            } catch (IOException e) {
                last = e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted");
            } catch (RuntimeException e) {
                last = new IOException("bad answer: " + e.getMessage());
            }
        }
        state = State.OFFLINE;
        blockedUntil = System.currentTimeMillis() + 20_000;
        lastError = "Opening explorer unreachable (" + (last == null ? "unknown error"
                : last.getMessage() != null ? last.getMessage() : last.getClass().getSimpleName()) + ").";
        throw new IOException(lastError);
    }

    private static long retryAfterMs(HttpResponse<String> r) {
        String h = r.headers().firstValue("Retry-After").orElse("").trim();
        if (!h.isEmpty()) {
            try {
                return Math.max(60_000L, Math.min(300_000L, Long.parseLong(h) * 1000L));
            } catch (NumberFormatException ignored) { }
        }
        return 60_000L;
    }

    private HttpResponse<String> send(String base, String fen, String tok) throws IOException, InterruptedException {
        String url = base + "/lichess?fen=" + URLEncoder.encode(fen, StandardCharsets.UTF_8).replace("+", "%20") + QUERY;
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", "ChessCoach/1.0 (desktop chess coach)")
                .header("Accept", "application/json")
                .GET();
        if (!tok.isEmpty()) b.header("Authorization", "Bearer " + tok);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    static OpeningInfo parse(String body) {
        Map<String, Object> root = Json.map(Json.parse(body));
        List<OpeningInfo.DbMove> moves = new ArrayList<>();
        for (Object o : Json.list(root.get("moves"))) {
            Map<String, Object> m = Json.map(o);
            String uci = Json.str(m.get("uci"), "");
            if (uci.isEmpty()) continue;
            String san = Json.str(m.get("san"), uci);
            if (san.startsWith("O-O") && uci.length() >= 4) {     // Lichess sends castling as king-takes-rook (e1h1)
                uci = uci.substring(0, 2) + (san.startsWith("O-O-O") ? 'c' : 'g') + uci.charAt(1);
            }
            moves.add(new OpeningInfo.DbMove(uci, san,
                    Json.lng(m.get("white"), 0), Json.lng(m.get("draws"), 0), Json.lng(m.get("black"), 0),
                    (int) Json.lng(m.get("averageRating"), 0)));
        }
        Map<String, Object> op = Json.map(root.get("opening"));
        String eco = op.isEmpty() ? null : Json.str(op.get("eco"), null);
        String name = op.isEmpty() ? null : Json.str(op.get("name"), null);
        return new OpeningInfo(eco, name, Json.lng(root.get("white"), 0), Json.lng(root.get("draws"), 0),
                Json.lng(root.get("black"), 0), moves);
    }

    @Override public void close() { exec.shutdownNow(); }
}