package chesscoach;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Chess.com public API (HTTP/1.1, custom User-Agent as the API requires). Blocking: call from a worker thread. */
final class ChessComClient {
    private static final Pattern USER = Pattern.compile("[A-Za-z0-9_-]{2,50}");

    private final String user;
    private final String userAgent;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    ChessComClient(String user) {
        this.user = user.trim().toLowerCase(Locale.ROOT);
        this.userAgent = "ChessCoach/1.0 (Java desktop app; chess.com username: " + this.user + ")";
    }

    static boolean validUser(String u) { return u != null && USER.matcher(u.trim()).matches(); }

    /** Monthly archive URLs, oldest first. */
    List<String> archives() throws IOException, InterruptedException {
        String body = get("https://api.chess.com/pub/player/" + user + "/games/archives");
        List<String> out = new ArrayList<>();
        for (Object o : Json.list(Json.map(Json.parse(body)).get("archives"))) if (o instanceof String s) out.add(s);
        return out;
    }

    /** The "games" array of one monthly archive (https://api.chess.com/pub/player/{u}/games/YYYY/MM), oldest first. */
    List<Map<String, Object>> games(String archiveUrl) throws IOException, InterruptedException {
        if (!archiveUrl.startsWith("https://api.chess.com/")) throw new IOException("Unexpected archive URL");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : Json.list(Json.map(Json.parse(get(archiveUrl))).get("games"))) out.add(Json.map(o));
        return out;
    }

    private String get(String url) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(40))
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/json")
                    .GET().build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int sc = r.statusCode();
            if (sc == 200) return r.body();
            if (sc == 404) throw new IOException("Chess.com user \"" + user + "\" was not found - check the username.");
            if (sc == 429 && attempt < 2) { Thread.sleep(3000L * (attempt + 1)); continue; }
            if (sc == 429) throw new IOException("Chess.com is rate limiting requests - try again in a few minutes.");
            throw new IOException("Chess.com answered HTTP " + sc);
        }
    }
}
