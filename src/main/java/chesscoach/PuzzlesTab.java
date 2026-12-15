package chesscoach;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tab 2. Ladder mode: Lichess-format puzzles near your rating (start 500, +50 solved first try, -25 on a miss, saved in
 * config.properties). My-mistakes mode: your own Chess.com blunders found by Stockfish (~/.chesscoach/my_puzzles.json).
 */
final class PuzzlesTab extends JPanel {
    interface ScanObserver {
        void onScanState(boolean running, String status, int newFound);
    }

    private enum Mode { LADDER, MINE }

    private static final int MIN_RATING = 100, MAX_RATING = 3500, SOLVE_DELTA = 50, MISS_DELTA = -25;
    private static final int MAX_SAVED = 300;

    private static final String SYSTEM =
            "You are a calm, direct chess coach explaining a puzzle. Use ONLY the FEN, the solution line and the verified facts "
          + "given. Never invent moves, squares, pieces or tactics that are not in the data, and refer to moves only in the SAN "
          + "notation shown. Explain in 4 to 6 short plain sentences: the key idea, why the first move works, what the opponent's "
          + "best defence is and how the line ends. Do not comment on moves the solver tried unless the data says why they fail. "
          + "No markdown, no bullet lists, no headings.";

    private final AppContext ctx;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "puzzle-io");
        t.setDaemon(true);
        return t;
    });
    private final Random rnd = new Random();

    // data
    private volatile List<Puzzle> ladder;                       // null while loading
    private final ArrayDeque<String> recent = new ArrayDeque<>();
    private final DefaultListModel<Puzzle> mineModel = new DefaultListModel<>();
    private MistakeScanner scanner;
    private ScanObserver scanObserver;
    private int scanNewFound;

    // current puzzle (EDT only)
    private Mode mode = Mode.LADDER;
    private Puzzle cur;
    private Position pos;
    private int idx, token;
    private boolean missed, finished, locked, userWhite;
    private Move lastMove;
    private final List<String> wrongTries = new ArrayList<>();

    // UI
    private final BoardPanel board = new BoardPanel();
    private final JComboBox<String> modeBox = new JComboBox<>(new String[]{"Ladder (rating puzzles)", "My Chess.com mistakes"});
    private final CardLayout cards = new CardLayout();
    /** Sized to the visible card only, so the taller "mistakes" card does not leave a gap under the ladder card. */
    private final JPanel cardPanel = new JPanel(cards) {
        @Override public Dimension getPreferredSize() {
            for (Component c : getComponents()) if (c.isVisible()) return c.getPreferredSize();
            return super.getPreferredSize();
        }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
    };
    private final JLabel ratingLabel = new JLabel();
    private final JLabel sourceLabel = new JLabel(" ");
    private final JTextField userField = new JTextField(14);
    private final JButton btnScan = new JButton("Fetch & scan games"), btnStop = new JButton("Stop");
    private final JLabel scanStatus = new JLabel(" ");
    private final JList<Puzzle> mineList = new JList<>(mineModel);
    private final JLabel infoLabel = new JLabel(" ");
    /** Wraps long messages instead of cutting them off at the panel width. */
    private final JLabel feedback = new JLabel(" ") {
        @Override public void setText(String t) {
            super.setText(t == null || t.isBlank() ? " " : "<html><div style='width:340px'>" + html(t) + "</div></html>");
        }
    };
    private final JButton btnHint = new JButton("Hint"), btnSolution = new JButton("Solution"),
            btnNext = new JButton("Next puzzle"), btnExplain = new JButton("Explain with Gemini");
    private final JTextArea explanation = new JTextArea();

    PuzzlesTab(AppContext ctx) {
        super(new BorderLayout());
        this.ctx = ctx;
        buildUi();
        onConfigChanged();
        io.submit(() -> {
            PuzzleStore.Loaded l = PuzzleStore.loadLadder();
            List<Puzzle> mine = PuzzleStore.loadMine();
            SwingUtilities.invokeLater(() -> {
                ladder = l.puzzles();
                sourceLabel.setText("<html><span style='color:#9e9e9e'>Source: " + html(l.source()) + "</span></html>");
                for (Puzzle p : mine) mineModel.addElement(p);
                if (mode == Mode.LADDER && cur == null) startNextLadder();
                setControls();
            });
        });
        feedback.setText("Loading puzzles...");
        setControls();
    }

    void setScanObserver(ScanObserver observer) {
        this.scanObserver = observer;
    }

    // ================================================================ UI

    private void buildUi() {
        board.setHandler(this::onUserMove);
        board.setInteractive(false);
        JPanel boardWrap = new JPanel(new BorderLayout());
        boardWrap.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 0));
        boardWrap.add(board, BorderLayout.CENTER);
        add(boardWrap, BorderLayout.CENTER);

        JPanel right = new JPanel();
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        right.setPreferredSize(new Dimension(390, 700));

        modeBox.setFocusable(false);
        modeBox.addActionListener(e -> switchMode(modeBox.getSelectedIndex() == 0 ? Mode.LADDER : Mode.MINE));
        row(right, modeBox);

        cardPanel.add(buildLadderCard(), "ladder");
        cardPanel.add(buildMineCard(), "mine");
        cardPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(cardPanel);
        right.add(Box.createVerticalStrut(6));

        infoLabel.setFont(infoLabel.getFont().deriveFont(13f));
        row(right, infoLabel);
        feedback.setFont(feedback.getFont().deriveFont(Font.BOLD, 14f));
        row(right, feedback);

        JPanel btns = new JPanel(new GridLayout(0, 2, 6, 6));
        for (JButton b : new JButton[]{btnHint, btnSolution, btnNext, btnExplain}) {
            b.setFocusable(false);
            btns.add(b);
        }
        btnHint.setToolTipText("Shows the first move as an arrow. Counts as a miss.");
        btnSolution.setToolTipText("Plays out the solution. Counts as a miss.");
        btnHint.addActionListener(e -> hint());
        btnSolution.addActionListener(e -> showSolution());
        btnNext.addActionListener(e -> next());
        btnExplain.addActionListener(e -> explain());
        row(right, btns);

        explanation.setLineWrap(true);
        explanation.setWrapStyleWord(true);
        explanation.setEditable(false);
        explanation.setFocusable(false);
        explanation.setFont(explanation.getFont().deriveFont(14f));
        explanation.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        JScrollPane sp = new JScrollPane(explanation);
        sp.setBorder(BorderFactory.createTitledBorder("Explanation"));
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(sp);
        add(right, BorderLayout.EAST);
    }

    private static void row(JPanel parent, JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (!(c instanceof JLabel)) c.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(c.getPreferredSize().height, 24)));
        parent.add(c);
        parent.add(Box.createVerticalStrut(6));
    }

    private JComponent buildLadderCard() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        ratingLabel.setFont(ratingLabel.getFont().deriveFont(Font.BOLD, 24f));
        JButton reset = new JButton("Reset ladder to 500");
        reset.setFocusable(false);
        reset.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(this, "Reset your puzzle rating to 500?", "Puzzles", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                ctx.config().puzzleRating = 500;
                saveConfigAsync();
                onConfigChanged();
                startNextLadder();
            }
        });
        row(p, ratingLabel);
        row(p, sourceLabel);
        row(p, reset);
        return p;
    }

    private JComponent buildMineCard() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JPanel u = new JPanel(new BorderLayout(6, 0));
        u.add(new JLabel("Chess.com user"), BorderLayout.WEST);
        u.add(userField, BorderLayout.CENTER);
        row(p, u);
        JPanel b = new JPanel(new GridLayout(1, 2, 6, 0));
        btnStop.setEnabled(false);
        btnScan.setFocusable(false);
        btnStop.setFocusable(false);
        btnScan.addActionListener(e -> startScan());
        btnStop.addActionListener(e -> { if (scanner != null) scanner.cancel(); });
        b.add(btnScan);
        b.add(btnStop);
        row(p, b);
        row(p, scanStatus);

        mineList.setFocusable(true);
        mineList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        mineList.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
                JLabel c = (JLabel) super.getListCellRendererComponent(l, v, i, sel, foc);
                if (v instanceof Puzzle pz && !sel) {
                    if (pz.solves > 0 && pz.fails == 0) c.setForeground(new Color(0x66BB6A));
                    else if (pz.fails > 0) c.setForeground(new Color(0xFFB74D));
                }
                return c;
            }
        });
        mineList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2) playSelected();
            }
        });
        JScrollPane sp = new JScrollPane(mineList);
        sp.setBorder(BorderFactory.createTitledBorder("Saved blunders (double-click to play)"));
        sp.setPreferredSize(new Dimension(300, 170));
        row(p, sp);
        sp.setMaximumSize(new Dimension(Integer.MAX_VALUE, 170));

        JPanel b2 = new JPanel(new GridLayout(1, 2, 6, 0));
        JButton play = new JButton("Play selected"), del = new JButton("Delete selected");
        play.setFocusable(false);
        del.setFocusable(false);
        play.addActionListener(e -> playSelected());
        del.addActionListener(e -> {
            int i = mineList.getSelectedIndex();
            if (i >= 0) { mineModel.remove(i); saveMineAsync(); setControls(); }
        });
        b2.add(play);
        b2.add(del);
        row(p, b2);
        return p;
    }

    /** Called when Settings changed the config (or at start): refresh rating + username. */
    void onConfigChanged() {
        Config c = ctx.config();
        ratingLabel.setText("Ladder rating: " + c.puzzleRating);
        if (!userField.getText().equals(c.chessComUser)) userField.setText(c.chessComUser == null ? "" : c.chessComUser);
    }

    void shutdown() {
        if (scanner != null) scanner.cancel();
        io.shutdown();
        try {
            if (!io.awaitTermination(800, TimeUnit.MILLISECONDS)) io.shutdownNow();
        } catch (InterruptedException e) {
            io.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static String html(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    private void saveConfigAsync() { io.submit(ctx::saveConfig); }

    private void saveMineAsync() {
        final List<Puzzle> copy = new ArrayList<>(Collections.list(mineModel.elements()));
        io.submit(() -> {
            try {
                PuzzleStore.saveMine(copy);
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> feedback.setText("Could not save my_puzzles.json: " + e.getMessage()));
            }
        });
    }

    // ================================================================ mode / selection

    private void switchMode(Mode m) {
        mode = m;
        cards.show(cardPanel, m == Mode.LADDER ? "ladder" : "mine");
        cur = null;
        token++;
        board.setArrows(List.of());
        if (m == Mode.LADDER) startNextLadder();
        else {
            infoLabel.setText(" ");
            explanation.setText("");
            finished = true;
            board.setInteractive(false);
            board.setFlipped(false);
            board.setPosition(Position.fromFen(Position.START_FEN), null, null);
            if (mineModel.isEmpty()) feedback.setText("Enter your Chess.com username and press \"Fetch & scan games\".");
            else {
                mineList.setSelectedIndex(0);
                feedback.setText("Pick one of your saved blunders to play it.");
            }
            setControls();
        }
    }

    private void next() {
        if (mode == Mode.LADDER) startNextLadder();
        else {
            int n = mineModel.size();
            if (n == 0) return;
            int from = mineList.getSelectedIndex();
            for (int k = 1; k <= n; k++) {          // next one that has not been solved cleanly yet
                int i = (from + k + n) % n;
                Puzzle p = mineModel.get(i);
                if (n == 1 || p.solves == 0 || p.fails > 0) {
                    mineList.setSelectedIndex(i);
                    startPuzzle(p);
                    return;
                }
            }
            mineList.setSelectedIndex((from + 1 + n) % n);
            startPuzzle(mineList.getSelectedValue());
        }
    }

    private void playSelected() {
        Puzzle p = mineList.getSelectedValue();
        if (p != null) startPuzzle(p);
    }

    // ================================================================ puzzle flow

    private void startNextLadder() {
        List<Puzzle> all = ladder;
        if (all == null) { feedback.setText("Loading puzzles..."); return; }
        for (int tries = 0; tries < 8; tries++) {
            Puzzle p = pickLadder(all);
            if (p == null) break;
            recent.addLast(p.id);
            while (recent.size() > 40) recent.removeFirst();
            if (startPuzzle(p)) return;
        }
        feedback.setText("No playable puzzles found - check puzzles.csv.");
        board.setInteractive(false);
    }

    private Puzzle pickLadder(List<Puzzle> all) {
        if (all.isEmpty()) return null;
        int target = ctx.config().puzzleRating;
        for (int range = 60; range <= 4000; range *= 2) {
            List<Puzzle> pool = new ArrayList<>();
            for (Puzzle p : all) if (Math.abs(p.rating - target) <= range && !recent.contains(p.id)) pool.add(p);
            if (!pool.isEmpty()) return pool.get(rnd.nextInt(pool.size()));
        }
        recent.clear();
        return all.get(rnd.nextInt(all.size()));
    }

    /** Returns false if the puzzle data is unusable (bad FEN / illegal first move). */
    private boolean startPuzzle(Puzzle p) {
        Position start;
        Move first = null;
        try {
            start = Position.fromFen(p.fen);
            if (p.autoFirst) {
                first = start.parseUci(p.moves.get(0));
                if (first == null) return false;
            } else if (start.parseUci(p.moves.get(0)) == null) return false;
        } catch (RuntimeException e) {
            return false;
        }
        token++;
        final int tk = token;
        cur = p;
        idx = 0;
        missed = false;
        finished = false;
        locked = false;
        lastMove = null;
        wrongTries.clear();
        explanation.setText("");
        board.setArrows(List.of());
        userWhite = p.autoFirst ? !start.white : start.white;
        board.setFlipped(!userWhite);
        pos = start;
        board.setPosition(pos, null, null);
        infoLabel.setText("<html>" + (p.rating > 0 ? "Puzzle " + html(p.id) + " - rated " + p.rating : html(p.title))
                + (mode == Mode.MINE && p.url != null && !p.url.isEmpty() ? "<br><span style='color:#9e9e9e'>from " + html(p.url) + "</span>" : "") + "</html>");
        if (p.autoFirst) {
            locked = true;
            feedback.setText("Watch the opponent's move...");
            final Move fm = first;
            later(450, tk, () -> {
                applyMove(fm);
                idx = 1;
                locked = false;
                promptUser();
            });
        } else {
            promptUser();
        }
        setControls();
        return true;
    }

    private void promptUser() {
        feedback.setText((userWhite ? "White" : "Black") + " to move - find the best move");
        board.setInteractive(true);
        setControls();
    }

    private void later(int ms, int tk, Runnable r) {
        javax.swing.Timer t = new javax.swing.Timer(ms, e -> { if (tk == token) r.run(); });
        t.setRepeats(false);
        t.start();
    }

    private void applyMove(Move m) {
        pos = pos.make(m);
        lastMove = m;
        board.setPosition(pos, m, null);
    }

    private void onUserMove(Move m) {
        if (cur == null || finished || locked) return;
        String u = pos.uci(m);
        String expected = cur.moves.get(idx);
        boolean ok = u.equals(expected) || (idx == cur.userStart() && cur.alts.contains(u));
        Position after = pos.make(m);
        boolean mate = after.legalMoves().isEmpty() && after.inCheck(after.white);
        if (!ok && !mate) {
            wrongTries.add(pos.san(m));
            board.setPosition(pos, lastMove, null);     // snap the piece back
            if (!missed) {
                penalize();
                feedback.setText("Not the best move - try again" + (mode == Mode.LADDER ? "  (" + MISS_DELTA + ")" : ""));
            } else feedback.setText("Still not it - try again, or use Hint / Solution");
            return;
        }
        board.setArrows(List.of());
        applyMove(m);
        idx++;
        if (mate || idx >= cur.moves.size()) { solved(); return; }
        locked = true;
        board.setInteractive(false);
        feedback.setText("Correct!");
        final int tk = token;
        later(450, tk, () -> {
            Move r = pos.parseUci(cur.moves.get(idx));
            if (r == null) { solved(); return; }
            applyMove(r);
            idx++;
            locked = false;
            if (idx >= cur.moves.size() || pos.legalMoves().isEmpty()) { solved(); return; }
            promptUser();
        });
    }

    private void penalize() {
        if (missed) return;
        missed = true;
        if (mode == Mode.LADDER) adjustRating(MISS_DELTA);
        else if (cur != null) { cur.fails++; mineList.repaint(); saveMineAsync(); }
    }

    private void adjustRating(int d) {
        Config c = ctx.config();
        c.puzzleRating = Math.max(MIN_RATING, Math.min(MAX_RATING, c.puzzleRating + d));
        saveConfigAsync();
        onConfigChanged();
    }

    private void solved() {
        finished = true;
        locked = false;
        board.setInteractive(false);
        String extra = "";
        if (!missed) {
            if (mode == Mode.LADDER) { adjustRating(SOLVE_DELTA); extra = "  (+" + SOLVE_DELTA + ")"; }
            else if (cur != null) { cur.solves++; mineList.repaint(); saveMineAsync(); }
            feedback.setText("Solved!" + extra);
        } else {
            feedback.setText("Solved after a miss - rating unchanged");
        }
        if (cur != null && !cur.themes.isBlank() && mode == Mode.LADDER) {
            infoLabel.setText("<html>Puzzle " + html(cur.id) + " - rated " + cur.rating
                    + "<br><span style='color:#9e9e9e'>Themes: " + html(cur.themes) + "</span></html>");
        }
        setControls();
    }

    private void hint() {
        if (cur == null || finished || locked) return;
        Move m = pos.parseUci(cur.moves.get(idx));
        if (m == null) return;
        penalize();
        board.setArrows(List.of(new BoardPanel.Arrow(m.from, m.to, 1)));
        feedback.setText("Hint shown" + (mode == Mode.LADDER && missed ? "  (counts as a miss)" : ""));
    }

    private void showSolution() {
        if (cur == null || finished) return;
        penalize();
        final int tk = token;
        List<String> rest = new ArrayList<>(cur.moves.subList(idx, cur.moves.size()));
        feedback.setText("Solution: " + Position.formatLine(pos, rest, 12));
        board.setArrows(List.of());
        locked = true;
        board.setInteractive(false);
        playRest(rest, 0, tk);
    }

    private void playRest(List<String> rest, int i, int tk) {
        later(650, tk, () -> {
            if (i >= rest.size()) { finished = true; locked = false; setControls(); return; }
            Move m = pos.parseUci(rest.get(i));
            if (m == null) { finished = true; locked = false; setControls(); return; }
            applyMove(m);
            idx++;
            playRest(rest, i + 1, tk);
        });
    }

    private void setControls() {
        boolean has = cur != null;
        btnHint.setEnabled(has && !finished && !locked);
        btnSolution.setEnabled(has && !finished);
        btnNext.setEnabled(mode == Mode.LADDER ? ladder != null : !mineModel.isEmpty());
        btnExplain.setEnabled(has);
    }

    // ================================================================ Gemini explanation

    private void explain() {
        final Puzzle p = cur;
        if (p == null) return;
        final GeminiClient g = ctx.gemini();
        if (g == null) {
            explanation.setText("Add a Gemini API key in Settings to enable explanations.");
            return;
        }
        final String prompt;
        try {
            prompt = explainPrompt(p);
        } catch (RuntimeException e) {
            explanation.setText("Could not build the explanation request: " + e.getMessage());
            return;
        }
        explanation.setText("Asking Gemini...");
        btnExplain.setEnabled(false);
        ctx.geminiExec().submit(() -> {
            String out;
            try {
                out = g.generate(SYSTEM, prompt).replace("**", "").trim();
            } catch (Exception e) {
                out = "Gemini error: " + e.getMessage();
            }
            final String text = out;
            SwingUtilities.invokeLater(() -> {
                if (cur == p) explanation.setText(text);
                explanation.setCaretPosition(0);
                setControls();
            });
        });
    }

    private String explainPrompt(Puzzle p) {
        Position start = Position.fromFen(p.fen);
        StringBuilder s = new StringBuilder();
        Position solverStart = start;
        s.append("=== PUZZLE ===\n");
        if (p.autoFirst) {
            Move m0 = start.parseUci(p.moves.get(0));
            s.append("FEN before the opponent's last move: ").append(p.fen).append('\n');
            s.append("Opponent's last move: ").append(start.san(m0)).append('\n');
            solverStart = start.make(m0);
        } else {
            s.append("Source: a position from the player's own Chess.com game where they went wrong.\n");
        }
        boolean solverWhite = solverStart.white;
        s.append("FEN with the solver to move: ").append(solverStart.toFen()).append('\n');
        s.append("Solver plays: ").append(solverWhite ? "White" : "Black").append('\n');
        if (!p.themes.isBlank() && p.rating > 0) s.append("Lichess themes: ").append(p.themes).append('\n');
        List<String> sol = new ArrayList<>(p.moves.subList(p.userStart(), p.moves.size()));
        s.append("Solution line (SAN): ").append(Position.formatLine(solverStart, sol, 12)).append('\n');
        if (!p.alts.isEmpty()) {
            List<String> alts = new ArrayList<>();
            for (String a : p.alts) { Move am = solverStart.parseUci(a); if (am != null) alts.add(solverStart.san(am)); }
            if (!alts.isEmpty()) s.append("Other good first moves: ").append(String.join(", ", alts)).append('\n');
        }
        if (!p.playedSan.isEmpty()) {
            s.append("In the real game the player chose ").append(p.playedSan).append(String.format(java.util.Locale.ROOT,
                    ", which cost about %.1f pawns according to Stockfish.%n", p.loss / 100.0));
            if (!p.pv.isEmpty()) s.append("Engine line from this position (SAN): ").append(Position.formatLine(solverStart, p.pv, 8)).append('\n');
        }
        s.append("\n=== VERIFIED FACTS ===\n");
        Position end = Position.playLine(solverStart, sol, 12);
        s.append(String.format(java.util.Locale.ROOT, "- Material balance for the solver before the line: %+.1f pawns; after the line: %+.1f pawns.%n",
                solverStart.materialDiff(solverWhite) / 100.0, end.materialDiff(solverWhite) / 100.0));
        if (end.legalMoves().isEmpty() && end.inCheck(end.white)) s.append("- The line ends in checkmate.\n");
        Move first = solverStart.parseUci(sol.get(0));
        if (first != null) {
            if (solverStart.b[first.to] != 0) s.append("- The first move captures a ").append(Position.NAMES[Math.abs(solverStart.b[first.to])]).append(".\n");
            if (solverStart.make(first).inCheck(!solverWhite)) s.append("- The first move gives check.\n");
        }
        if (!wrongTries.isEmpty()) s.append("- The solver also tried: ").append(String.join(", ", new java.util.LinkedHashSet<>(wrongTries))).append(".\n");
        s.append("\nTASK: Explain this puzzle's solution to the solver following the rules.");
        return s.toString();
    }

    // ================================================================ Chess.com scan

    private void notifyScan(boolean running, String status) {
        if (scanObserver != null) scanObserver.onScanState(running, status, scanNewFound);
    }

    private void startScan() {
        String user = userField.getText().trim();
        if (!ChessComClient.validUser(user)) {
            scanStatus.setText("Enter a valid Chess.com username.");
            return;
        }
        if (!ctx.engineReady()) {
            scanStatus.setText("Stockfish is still starting - try again in a moment (or check Settings).");
            return;
        }
        ctx.config().chessComUser = user;
        saveConfigAsync();
        btnScan.setEnabled(false);
        btnStop.setEnabled(true);
        scanNewFound = 0;
        scanStatus.setText("Starting...");
        notifyScan(true, "Starting...");
        final MistakeScanner sc = new MistakeScanner(ctx, user, new MistakeScanner.Listener() {
            @Override public void progress(String msg) {
                SwingUtilities.invokeLater(() -> {
                    scanStatus.setText(msg);
                    notifyScan(true, msg);
                });
            }

            @Override public void found(Puzzle p) {
                SwingUtilities.invokeLater(() -> {
                    for (int i = 0; i < mineModel.size(); i++) if (mineModel.get(i).id.equals(p.id)) return;
                    mineModel.add(0, p);
                    while (mineModel.size() > MAX_SAVED) mineModel.remove(mineModel.size() - 1);
                    saveMineAsync();
                    scanNewFound++;
                    scanStatus.setText("Saved new blunder (" + scanNewFound + "): " + p.title);
                    notifyScan(true, "Found " + scanNewFound + " new blunder" + (scanNewFound == 1 ? "" : "s") + "...");
                    if (cur == null && mode == Mode.MINE) {
                        mineList.setSelectedIndex(0);
                        feedback.setText("New blunders found - double-click one to play.");
                    }
                    setControls();
                });
            }

            @Override public void finished(String summary) {
                SwingUtilities.invokeLater(() -> {
                    scanStatus.setText(summary);
                    btnScan.setEnabled(true);
                    btnStop.setEnabled(false);
                    scanner = null;
                    setControls();
                    notifyScan(false, summary);
                });
            }
        });
        scanner = sc;
        Thread t = new Thread(sc, "chesscom-scan");
        t.setDaemon(true);
        t.start();
    }
}