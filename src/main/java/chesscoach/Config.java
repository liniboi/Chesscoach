package chesscoach;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/** Settings persisted in ${user.home}/.chesscoach/config.properties. */
final class Config {
    static final String[] MODELS = {"gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-4-hydrogen"};

    String stockfishPath = "";
    String apiKey = "";
    String model = MODELS[0];
    String lichessToken = "";       // personal access token for the Lichess opening explorer (no scopes needed)
    String chessComUser = "";       // Chess.com username for "My mistakes" puzzles
    int puzzleRating = 500;         // puzzle ladder rating

    boolean hasKey() { return apiKey != null && !apiKey.isBlank(); }

    static File file() {
        return new File(new File(System.getProperty("user.home"), ".chesscoach"), "config.properties");
    }

    /** Folder of the jar/exe; only used to read a config.properties written by an older version. */
    static File appDir() {
        try {
            File f = new File(Config.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File dir = f.isFile() ? f.getParentFile() : new File(System.getProperty("user.dir"));
            return dir != null ? dir : new File(".");
        } catch (Exception e) {
            return new File(System.getProperty("user.dir"));
        }
    }

    /** Returns null when nothing has been saved yet (first launch). */
    static Config load() {
        File f = file();
        if (!f.isFile()) f = new File(appDir(), "config.properties");   // legacy location
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            Properties p = new Properties();
            p.load(in);
            Config c = new Config();
            c.stockfishPath = p.getProperty("stockfish.path", "");
            c.apiKey = p.getProperty("gemini.api.key", "");
            c.model = p.getProperty("gemini.model", MODELS[0]);
            c.lichessToken = p.getProperty("lichess.token", "");
            c.chessComUser = p.getProperty("chesscom.username", "");
            try {
                c.puzzleRating = Integer.parseInt(p.getProperty("puzzle.rating", "500").trim());
            } catch (NumberFormatException e) {
                c.puzzleRating = 500;
            }
            return c;
        } catch (IOException e) {
            return null;
        }
    }

    void save() throws IOException {
        File f = file();
        File dir = f.getParentFile();
        if (dir != null) dir.mkdirs();
        Properties p = new Properties();
        p.setProperty("stockfish.path", stockfishPath);
        p.setProperty("gemini.api.key", apiKey);
        p.setProperty("gemini.model", model);
        p.setProperty("lichess.token", lichessToken == null ? "" : lichessToken);
        p.setProperty("chesscom.username", chessComUser == null ? "" : chessComUser);
        p.setProperty("puzzle.rating", Integer.toString(puzzleRating));
        try (OutputStream out = new FileOutputStream(f)) {
            p.store(out, "Chess Coach settings");
        }
    }
}
