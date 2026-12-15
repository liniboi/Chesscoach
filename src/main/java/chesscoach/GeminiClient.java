package chesscoach;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tiny Gemini REST client (generateContent) with no external JSON dependency. */
final class GeminiClient {
    record Turn(String role, String text) { }

    private static final Pattern TEXT = Pattern.compile("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern MESSAGE = Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private final String key;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    GeminiClient(String key, String model) {
        this.key = key == null ? "" : key.trim();
        this.model = (model == null || model.isBlank()) ? "gemini-3.5-flash-lite" : model.trim();
    }

    String generate(String system, String user) throws IOException, InterruptedException {
        return generate(system, List.of(new Turn("user", user)));
    }

    String generate(String system, List<Turn> contents) throws IOException, InterruptedException {
        if (key.isEmpty()) {
            throw new IOException("Gemini API key is missing.");
        }
        if (contents == null || contents.isEmpty()) {
            throw new IOException("Conversation contents are empty.");
        }

        StringBuilder body = new StringBuilder();
        body.append("{\"systemInstruction\":{\"parts\":[{\"text\":\"").append(esc(system)).append("\"}]},\"contents\":[");
        for (int i = 0; i < contents.size(); i++) {
            Turn t = contents.get(i);
            if (i > 0) body.append(',');
            String role = "model".equalsIgnoreCase(t.role()) ? "model" : "user";
            body.append("{\"role\":\"").append(role).append("\",\"parts\":[{\"text\":\"").append(esc(t.text())).append("\"}]}");
        }
        body.append("],\"generationConfig\":{\"temperature\":0.4,\"maxOutputTokens\":4096}}");

        URI endpoint = URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent");

        HttpRequest req = HttpRequest.newBuilder()
                .uri(endpoint)
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String responseBody = resp.body() == null ? "" : resp.body();

        if (resp.statusCode() != 200) {
            Matcher m = MESSAGE.matcher(responseBody);
            throw new IOException("Gemini HTTP " + resp.statusCode() + (m.find() ? ": " + unesc(m.group(1)) : ""));
        }

        StringBuilder sb = new StringBuilder();
        Matcher m = TEXT.matcher(responseBody);
        while (m.find()) {
            sb.append(unesc(m.group(1)));
        }
        if (sb.length() == 0) {
            throw new IOException("Gemini returned an empty answer");
        }
        return sb.toString();
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (char c : s.toCharArray()) {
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
        return sb.toString();
    }

    private static String unesc(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                sb.append(c);
                continue;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                            break;
                        } catch (NumberFormatException ignored) { }
                    }
                    sb.append('u');
                    break;
                default: sb.append(n);
            }
        }
        return sb.toString();
    }
}