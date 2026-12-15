package chesscoach;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Minimal UCI wrapper around a Stockfish process. Search methods are blocking; call them from one worker thread. */
final class Engine implements AutoCloseable {
    private Process proc;
    private BufferedWriter out;
    private final BlockingQueue<String> q = new LinkedBlockingQueue<>();
    private final Object writeLock = new Object();
    private volatile boolean alive;

    void start(String path) throws IOException, InterruptedException {
        File f = new File(path);
        ProcessBuilder pb = new ProcessBuilder(f.getAbsolutePath());
        pb.redirectErrorStream(true);
        if (f.getParentFile() != null) pb.directory(f.getParentFile());
        proc = pb.start();
        out = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
        alive = true;
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) q.offer(l);
            } catch (IOException ignored) { }
            alive = false;
        }, "engine-reader");
        t.setDaemon(true);
        t.start();

        send("uci");
        waitFor("uciok", 15000);
        send("setoption name Hash value 32");
        send("setoption name Threads value 2");
        send("isready");
        waitFor("readyok", 15000);
        send("ucinewgame");
    }

    void send(String cmd) throws IOException {
        synchronized (writeLock) {
            if (out == null) throw new IOException("Engine not started");
            out.write(cmd);
            out.write('\n');
            out.flush();
        }
    }

    /** Ask a running search to stop early (safe to call from any thread). */
    void stop() {
        try { if (alive) send("stop"); } catch (IOException ignored) { }
    }

    synchronized void newGame() throws IOException, InterruptedException {
        q.clear();
        send("ucinewgame");
        send("isready");
        waitFor("readyok", 10000);
    }

    private void waitFor(String prefix, long ms) throws IOException, InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            long left = end - System.currentTimeMillis();
            String l = q.poll(Math.max(left, 1), TimeUnit.MILLISECONDS);
            if (l == null) throw new IOException("Stockfish did not answer (" + prefix + "). Is this a valid stockfish.exe?");
            if (l.startsWith(prefix)) return;
        }
    }

    /** Multi-PV analysis (full strength). Scores are from the side to move's point of view. */
    synchronized Analysis analyze(Position p, int ms) throws IOException, InterruptedException {
        q.clear();
        send("setoption name UCI_LimitStrength value false");
        send("setoption name MultiPV value 3");
        send("position fen " + p.toFen());
        send("go movetime " + ms);
        Map<Integer, Analysis.Line> best = new TreeMap<>();
        long deadline = System.currentTimeMillis() + ms + 10000L;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            String l = q.poll(Math.max(left, 1), TimeUnit.MILLISECONDS);
            if (l == null) {
                send("stop");
                throw new IOException(alive ? "Engine timed out" : "Stockfish process has exited");
            }
            if (l.startsWith("bestmove")) break;
            if (l.startsWith("info ")) {
                Analysis.Line ln = parseInfo(l);
                if (ln != null) {
                    Analysis.Line old = best.get(ln.multipv);
                    if (old == null || ln.depth >= old.depth) best.put(ln.multipv, ln);
                }
            }
        }
        if (best.isEmpty()) throw new IOException("Stockfish returned no analysis");
        return new Analysis(p.white, new ArrayList<>(best.values()));
    }

    /** Pick a move at the given Elo (1320..3190; 3190 = full strength). Returns UCI or null. */
    synchronized String play(Position p, int elo, int ms) throws IOException, InterruptedException {
        q.clear();
        boolean limit = elo < 3190;
        send("setoption name UCI_LimitStrength value " + limit);
        if (limit) send("setoption name UCI_Elo value " + elo);
        send("setoption name MultiPV value 1");
        send("position fen " + p.toFen());
        send("go movetime " + ms);
        long deadline = System.currentTimeMillis() + ms + 10000L;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            String l = q.poll(Math.max(left, 1), TimeUnit.MILLISECONDS);
            if (l == null) {
                send("stop");
                throw new IOException(alive ? "Engine timed out" : "Stockfish process has exited");
            }
            if (l.startsWith("bestmove")) {
                String[] t = l.split("\\s+");
                return t.length > 1 && !t[1].equals("(none)") ? t[1] : null;
            }
        }
    }

    private static Analysis.Line parseInfo(String l) {
        if (l.contains("lowerbound") || l.contains("upperbound")) return null;
        String[] t = l.split(" ");
        Analysis.Line ln = new Analysis.Line();
        ln.multipv = 1;
        boolean score = false;
        try {
            for (int i = 1; i < t.length; i++) {
                switch (t[i]) {
                    case "depth": ln.depth = Integer.parseInt(t[++i]); break;
                    case "multipv": ln.multipv = Integer.parseInt(t[++i]); break;
                    case "score": {
                        String kind = t[++i];
                        int v = Integer.parseInt(t[++i]);
                        if (kind.equals("cp")) ln.cp = v;
                        else if (kind.equals("mate")) { ln.mate = true; ln.mateIn = v; }
                        score = true;
                        break;
                    }
                    case "pv":
                        for (int j = i + 1; j < t.length; j++) ln.pv.add(t[j]);
                        i = t.length;
                        break;
                    default:
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return score && !ln.pv.isEmpty() ? ln : null;
    }

    @Override public void close() {
        try { send("quit"); } catch (IOException ignored) { }
        if (proc != null) proc.destroy();
        alive = false;
    }
}
