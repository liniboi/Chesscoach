package chesscoach;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Tab 4: Practical Endgames Trainer.
 * Lets the user practice curated pawn, rook, minor piece, and queen endgames against Stockfish,
 * evaluates win/draw goals automatically, provides hints, and persists progress in ~/.chesscoach/endgame_progress.json.
 */
final class EndgameTrainerTab extends JPanel {
    private static final int ENGINE_THINK_MS = 700;
    private static final int HINT_THINK_MS = 600;
    private static final int WIN_CP_THRESHOLD = 400;        // +4.00 pawns
    private static final int WIN_STRONG_THRESHOLD = 600;    // +6.00 pawns when drill starts winning
    private static final int DRAW_HOLD_TOLERANCE = 75;      // within 0.75 pawns
    private static final int DRAW_HOLD_USER_MOVES = 6;      // 6 user moves (12 plies) to prove a draw

    private static final Color OK = new Color(0x66BB6A);
    private static final Color BAD = new Color(0xEF5350);
    private static final Color WARN = new Color(0xFFB74D);
    private static final Color INFO = new Color(0x64B5F6);
    private static final Color DIM = new Color(0x9E9E9E);

    private static final String CAT_ALL = "All Categories";

    private record Step(Position pos, Move lastMove, String label, boolean byUser,
                        Integer whiteCp, Integer whiteMateMoves) { }

    private final AppContext ctx;
    private final List<EndgameDrill> allDrills;
    private final EndgameDrill.Progress progress = EndgameDrill.Progress.load();

    private final List<EndgameDrill> filteredDrills = new ArrayList<>();
    private EndgameDrill drill;
    private final List<Step> steps = new ArrayList<>();
    private int viewIndex = 0;
    private int token = 0;
    private boolean updatingCombos;
    private boolean engineThinking;
    private volatile boolean engineSearching;
    private boolean drillFinished;
    private boolean usedHint;
    private Integer startUserCp;

    // UI
    private final BoardPanel board = new BoardPanel();
    private final EvalBar evalBar = new EvalBar();
    private final JComboBox<String> categoryBox = new JComboBox<>();
    private final JComboBox<EndgameDrill> drillBox = new JComboBox<>();
    private final JLabel titleLabel = new JLabel(" ");
    private final JLabel goalLabel = new JLabel(" ");
    private final JLabel evalLabel = new JLabel(" ");
    private final JTextArea principleArea = new JTextArea();
    private final DefaultListModel<String> historyModel = new DefaultListModel<>();
    private final JList<String> historyList = new JList<>(historyModel);
    private final JLabel masteryLabel = new JLabel(" ");
    private final JButton btnReset = new JButton("Reset Position");
    private final JButton btnUndo = new JButton("Undo Move");
    private final JButton btnHint = new JButton("Hint");
    private final JButton btnNext = new JButton("Next Endgame");
    private final JButton btnResetProgress = new JButton("Reset Progress");
    private final JLabel statusLabel = new JLabel(" ");

    EndgameTrainerTab(AppContext ctx) {
        super(new BorderLayout());
        this.ctx = ctx;
        this.allDrills = EndgameDrill.loadAll();
        buildUi();
        populateCategories();
        if (allDrills.isEmpty()) {
            statusLabel.setText("No endgame drills found (/endgames/endgames.json).");
            btnReset.setEnabled(false);
            btnUndo.setEnabled(false);
            btnHint.setEnabled(false);
            btnNext.setEnabled(false);
            board.setInteractive(false);
        } else {
            applyCategoryFilter(CAT_ALL);
        }
    }

    // ================================================================ UI

    private void buildUi() {
        board.setHandler(this::onBoardMove);
        JPanel boardWrap = new JPanel(new BorderLayout(8, 0));
        boardWrap.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 0));
        boardWrap.add(evalBar, BorderLayout.WEST);
        boardWrap.add(board, BorderLayout.CENTER);
        add(boardWrap, BorderLayout.CENTER);

        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        right.setPreferredSize(new Dimension(390, 700));

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        categoryBox.setFocusable(false);
        categoryBox.setRenderer(new CategoryCell());
        categoryBox.addActionListener(e -> {
            if (updatingCombos) return;
            if (categoryBox.getSelectedItem() instanceof String cat) applyCategoryFilter(cat);
        });
        addBoxRow(top, categoryBox);

        drillBox.setFocusable(false);
        drillBox.setRenderer(new DrillCell());
        drillBox.addActionListener(e -> {
            if (updatingCombos) return;
            if (drillBox.getSelectedItem() instanceof EndgameDrill d && d != drill) loadDrill(d);
        });
        addBoxRow(top, drillBox);

        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 15f));
        addBoxRow(top, titleLabel);

        JPanel metaRow = new JPanel(new BorderLayout(8, 0));
        goalLabel.setFont(goalLabel.getFont().deriveFont(Font.BOLD, 13f));
        evalLabel.setFont(evalLabel.getFont().deriveFont(Font.BOLD, 13f));
        evalLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        metaRow.add(goalLabel, BorderLayout.WEST);
        metaRow.add(evalLabel, BorderLayout.EAST);
        addBoxRow(top, metaRow);

        right.add(top, BorderLayout.NORTH);

        // Center: Principle & Plan + Moves + Mastery + Controls
        principleArea.setLineWrap(true);
        principleArea.setWrapStyleWord(true);
        principleArea.setEditable(false);
        principleArea.setFocusable(false);
        principleArea.setFont(principleArea.getFont().deriveFont(13.5f));
        principleArea.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        JScrollPane principleScroll = new JScrollPane(principleArea);
        principleScroll.setFocusable(false);
        principleScroll.setBorder(BorderFactory.createTitledBorder("Principle & Hint"));
        principleScroll.setPreferredSize(new Dimension(300, 150));

        historyList.setFocusable(false);
        historyList.setFixedCellHeight(24);
        historyList.setCellRenderer(new HistoryCell());
        historyList.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                int i = historyList.locationToIndex(e.getPoint());
                if (i < 0) return;
                Rectangle r = historyList.getCellBounds(i, i);
                if (r != null && r.contains(e.getPoint())) goToStep(i);
            }
        });
        JScrollPane historyScroll = new JScrollPane(historyList);
        historyScroll.setFocusable(false);
        historyScroll.setBorder(BorderFactory.createTitledBorder("Moves (click or Left/Right to review)"));
        historyScroll.setPreferredSize(new Dimension(300, 175));

        JSplitPane centerSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, principleScroll, historyScroll);
        centerSplit.setResizeWeight(0.45);
        centerSplit.setBorder(null);
        right.add(centerSplit, BorderLayout.CENTER);

        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));

        masteryLabel.setFont(masteryLabel.getFont().deriveFont(12.5f));
        addBoxRow(bottom, masteryLabel);

        JPanel btnGrid = new JPanel(new GridLayout(2, 2, 6, 6));
        for (JButton b : new JButton[]{btnReset, btnUndo, btnHint, btnNext}) {
            b.setFocusable(false);
            btnGrid.add(b);
        }
        btnReset.addActionListener(e -> resetDrill());
        btnUndo.addActionListener(e -> undoMove());
        btnHint.addActionListener(e -> onHint());
        btnNext.addActionListener(e -> nextEndgame());
        addBoxRow(bottom, btnGrid);

        btnResetProgress.setFocusable(false);
        btnResetProgress.addActionListener(e -> onResetProgress());
        addBoxRow(bottom, btnResetProgress);

        right.add(bottom, BorderLayout.SOUTH);
        add(right, BorderLayout.EAST);

        statusLabel.setBorder(BorderFactory.createEmptyBorder(4, 10, 6, 10));
        add(statusLabel, BorderLayout.SOUTH);
    }

    private static void addBoxRow(JPanel parent, JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        parent.add(c);
        parent.add(Box.createVerticalStrut(6));
    }

    private final class CategoryCell extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
            super.getListCellRendererComponent(l, v, i, sel, foc);
            if (v instanceof String cat) {
                int count = countInCategory(cat);
                setText(cat + " (" + count + ")");
            }
            return this;
        }
    }

    private final class DrillCell extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
            super.getListCellRendererComponent(l, v, i, sel, foc);
            if (v instanceof EndgameDrill d) {
                EndgameDrill.Stat st = progress.get(d.id);
                String mark;
                if (st != null && st.mastered) mark = "<span style='color:" + hex(OK) + "'>&#10003;</span> ";
                else if (st != null && st.completions > 0) mark = "<span style='color:" + hex(INFO) + "'>&#9679;</span> ";
                else mark = "<span style='color:" + hex(DIM) + "'>&#9675;</span> ";
                String goalTag = d.goal == EndgameDrill.Goal.WIN ? "WIN" : "DRAW";
                String sideTag = d.userWhite ? "W" : "B";
                setText("<html>" + mark + "[" + sideTag + " &bull; " + goalTag + "] " + esc(d.title) + "</html>");
            }
            return this;
        }
    }

    private final class HistoryCell extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
            super.getListCellRendererComponent(l, v, i, i == viewIndex, false);
            if (v instanceof String s) setText(s);
            return this;
        }
    }

    // ================================================================ Lifecycle hooks

    void onShown() {
        if (drill == null) return;
        updateControlsEnabled();
    }

    void onConfigChanged() {
        if (drill != null && startUserCp == null && !engineThinking) {
            startInitialAnalysis();
        }
        updateStatusForState();
    }

    void shutdown() {
        token++;
        stopEngineIfSearching();
    }

    /** Left/Right step through played moves; Up/Down cycle drills when still at the starting position. */
    void navigate(int kind) {
        if (drill == null) return;
        switch (kind) {
            case 0 -> { if (viewIndex > 0) goToStep(viewIndex - 1); }
            case 1 -> { if (viewIndex + 1 < steps.size()) goToStep(viewIndex + 1); }
            case 2 -> { if (steps.size() <= 1 && !engineThinking) stepDrill(-1); }
            default -> { if (steps.size() <= 1 && !engineThinking) stepDrill(1); }
        }
    }

    // ================================================================ Filtering & selection

    private void populateCategories() {
        updatingCombos = true;
        try {
            categoryBox.removeAllItems();
            categoryBox.addItem(CAT_ALL);
            categoryBox.addItem(EndgameDrill.CAT_PAWN);
            categoryBox.addItem(EndgameDrill.CAT_ROOK);
            categoryBox.addItem(EndgameDrill.CAT_MINOR_QUEEN);
        } finally {
            updatingCombos = false;
        }
    }

    private int countInCategory(String cat) {
        if (CAT_ALL.equals(cat)) return allDrills.size();
        int n = 0;
        for (EndgameDrill d : allDrills) if (cat.equals(d.category)) n++;
        return n;
    }

    private void applyCategoryFilter(String cat) {
        filteredDrills.clear();
        for (EndgameDrill d : allDrills) {
            if (CAT_ALL.equals(cat) || cat.equals(d.category)) filteredDrills.add(d);
        }
        updatingCombos = true;
        try {
            drillBox.removeAllItems();
            for (EndgameDrill d : filteredDrills) drillBox.addItem(d);
            if (drill != null && filteredDrills.contains(drill)) {
                drillBox.setSelectedItem(drill);
                updateMasteryLabel();
                return;
            }
        } finally {
            updatingCombos = false;
        }
        if (!filteredDrills.isEmpty()) loadDrill(filteredDrills.get(0));
    }

    private void stepDrill(int delta) {
        if (filteredDrills.isEmpty() || drill == null) return;
        int idx = filteredDrills.indexOf(drill);
        int next = (idx + delta + filteredDrills.size()) % filteredDrills.size();
        loadDrill(filteredDrills.get(next));
    }

    private void nextEndgame() {
        if (filteredDrills.isEmpty()) return;
        int start = drill == null ? 0 : (filteredDrills.indexOf(drill) + 1) % filteredDrills.size();
        for (int offset = 0; offset < filteredDrills.size(); offset++) {
            EndgameDrill cand = filteredDrills.get((start + offset) % filteredDrills.size());
            EndgameDrill.Stat st = progress.get(cand.id);
            if (st == null || !st.mastered) {
                loadDrill(cand);
                return;
            }
        }
        stepDrill(1);
    }

    // ================================================================ Drill setup / reset

    private void loadDrill(EndgameDrill d) {
        drill = d;
        updatingCombos = true;
        try {
            if (drillBox.getSelectedItem() != d) drillBox.setSelectedItem(d);
        } finally {
            updatingCombos = false;
        }
        resetDrill();
    }

    private void resetDrill() {
        if (drill == null) return;
        token++;
        stopEngineIfSearching();
        engineThinking = false;
        drillFinished = false;
        usedHint = false;
        startUserCp = null;

        steps.clear();
        Position start = drill.startPosition();
        steps.add(new Step(start, null, "Start position", false, null, null));
        viewIndex = 0;

        board.setFlipped(!drill.userWhite);
        evalBar.setFlipped(!drill.userWhite);
        evalBar.setEval(0);
        board.setArrows(List.of());
        board.setPosition(start, null, null);
        board.setInteractive(start.white == drill.userWhite);

        titleLabel.setText(drill.title);
        String goalCol = hex(drill.goal == EndgameDrill.Goal.WIN ? OK : INFO);
        String side = drill.userWhite ? "White" : "Black";
        goalLabel.setText("<html>Play as <b>" + side + "</b> &bull; Goal: <span style='color:" + goalCol + "'>"
                + drill.goal.label.toUpperCase(Locale.ROOT) + "</span></html>");
        evalLabel.setText("Eval: ...");
        evalLabel.setForeground(DIM);

        StringBuilder note = new StringBuilder(drill.principle);
        if (!drill.keySquares.isEmpty()) {
            note.append("\n\nKey squares: ").append(String.join(", ", drill.keySquares));
        }
        principleArea.setText(note.toString());
        principleArea.setCaretPosition(0);

        refreshHistoryList();
        updateMasteryLabel();
        updateControlsEnabled();
        updateStatusForState();

        startInitialAnalysis();
    }

    private void startInitialAnalysis() {
        if (drill == null || steps.isEmpty()) return;
        final EndgameDrill d = drill;
        final Position start = steps.get(0).pos;
        final int tk = token;
        ctx.engineExec().submit(() -> {
            if (tk != token) return;
            Engine e = ctx.engine();
            if (e == null || !ctx.engineReady()) {
                SwingUtilities.invokeLater(() -> {
                    if (tk == token) {
                        evalLabel.setText("Engine offline");
                        evalLabel.setForeground(WARN);
                    }
                });
                return;
            }
            try {
                e.newGame();
                if (tk != token) return;
                engineSearching = true;
                Analysis a;
                try {
                    a = e.analyze(start, 500);
                } finally {
                    engineSearching = false;
                }
                if (tk != token || a == null) return;
                int whiteCp = a.whiteScore();
                Integer whiteMateMoves = extractWhiteMateMoves(a, start.white);
                SwingUtilities.invokeLater(() -> {
                    if (tk != token || drill != d || steps.isEmpty()) return;
                    Step s0 = steps.get(0);
                    if (s0.whiteCp == null) {
                        steps.set(0, new Step(s0.pos, null, s0.label, false, whiteCp, whiteMateMoves));
                    }
                    startUserCp = d.userWhite ? whiteCp : -whiteCp;
                    if (viewIndex == 0) updateEvalDisplay(whiteCp, whiteMateMoves);
                    // If the drill starts with the opponent to move (rare), let Stockfish play first
                    if (!drillFinished && steps.size() == 1 && start.white != d.userWhite) {
                        playOpponentFromAnalysis(a, start, tk);
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (tk == token) statusLabel.setText("Engine error: " + ex.getMessage());
                });
            }
        });
    }

    // ================================================================ Move handling & Stockfish response

    private void onBoardMove(Move m) {
        if (drill == null || drillFinished || engineThinking || viewIndex != steps.size() - 1) return;
        Step cur = steps.get(viewIndex);
        if (cur.pos.white != drill.userWhite) return;

        board.setArrows(List.of());
        Ply ply = new Ply(cur.pos, m);
        Position afterUser = ply.after;
        steps.add(new Step(afterUser, m, ply.numberedSan(), true, null, null));
        viewIndex = steps.size() - 1;
        board.setPosition(afterUser, m, null);
        board.setInteractive(false);
        refreshHistoryList();

        // 1. Check immediate terminal position on board after user's move
        String terminal = checkTerminal(afterUser);
        if (terminal != null) {
            resolveTerminal(afterUser, terminal);
            return;
        }

        // 2. Ask Stockfish to evaluate and respond
        engineThinking = true;
        updateControlsEnabled();
        statusLabel.setText("Stockfish is thinking...");
        final int tk = token;
        final EndgameDrill activeDrill = drill;
        ctx.engineExec().submit(() -> {
            if (tk != token) return;
            Engine e = ctx.engine();
            if (e == null || !ctx.engineReady()) {
                SwingUtilities.invokeLater(() -> {
                    if (tk != token) return;
                    engineThinking = false;
                    // Revert the move so user isn't stuck without an engine
                    if (steps.size() > 1) {
                        steps.remove(steps.size() - 1);
                        viewIndex = steps.size() - 1;
                        Step prev = steps.get(viewIndex);
                        board.setPosition(prev.pos, prev.lastMove, null);
                        refreshHistoryList();
                    }
                    updateControlsEnabled();
                    statusLabel.setText("Stockfish is not running - check Settings.");
                });
                return;
            }
            try {
                engineSearching = true;
                Analysis a;
                try {
                    a = e.analyze(afterUser, ENGINE_THINK_MS);
                } finally {
                    engineSearching = false;
                }
                if (tk != token || drill != activeDrill) return;
                SwingUtilities.invokeLater(() -> onEngineAnalyzedUserMove(a, afterUser, tk));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (tk != token) return;
                    engineThinking = false;
                    updateControlsEnabled();
                    statusLabel.setText("Engine error: " + ex.getMessage());
                });
            }
        });
    }

    private void onEngineAnalyzedUserMove(Analysis a, Position afterUser, int tk) {
        if (tk != token || drill == null) return;
        engineThinking = false;

        int whiteCp = a != null ? a.whiteScore() : 0;
        Integer whiteMateMoves = extractWhiteMateMoves(a, afterUser.white);
        int idx = steps.size() - 1;
        if (idx >= 0 && steps.get(idx).pos == afterUser) {
            Step old = steps.get(idx);
            steps.set(idx, new Step(old.pos, old.lastMove, old.label, old.byUser, whiteCp, whiteMateMoves));
        }
        updateEvalDisplay(whiteCp, whiteMateMoves);

        // Play Stockfish's best reply
        Move oppMove = pickBestMove(a, afterUser);
        if (oppMove == null) {
            List<Move> legals = afterUser.legalMoves();
            if (!legals.isEmpty()) oppMove = legals.get(0);
        }
        if (oppMove == null) {
            resolveTerminal(afterUser, "Game over");
            return;
        }

        Ply oppPly = new Ply(afterUser, oppMove);
        Position afterOpp = oppPly.after;
        steps.add(new Step(afterOpp, oppMove, oppPly.numberedSan(), false, whiteCp, whiteMateMoves));
        viewIndex = steps.size() - 1;
        board.setPosition(afterOpp, oppMove, null);
        refreshHistoryList();

        // Check terminal state after Stockfish's reply
        String oppTerminal = checkTerminal(afterOpp);
        if (oppTerminal != null) {
            resolveTerminal(afterOpp, oppTerminal);
            return;
        }

        // Check non-terminal goal evaluation thresholds
        evaluateOngoingGoal(afterOpp, whiteCp, whiteMateMoves);
        updateControlsEnabled();
    }

    private void playOpponentFromAnalysis(Analysis a, Position curPos, int tk) {
        if (tk != token || drill == null || drillFinished) return;
        Move oppMove = pickBestMove(a, curPos);
        if (oppMove == null) return;
        Ply oppPly = new Ply(curPos, oppMove);
        int whiteCp = a.whiteScore();
        Integer whiteMateMoves = extractWhiteMateMoves(a, curPos.white);
        steps.add(new Step(oppPly.after, oppMove, oppPly.numberedSan(), false, whiteCp, whiteMateMoves));
        viewIndex = steps.size() - 1;
        board.setPosition(oppPly.after, oppMove, null);
        refreshHistoryList();
        updateEvalDisplay(whiteCp, whiteMateMoves);
        board.setInteractive(true);
        updateControlsEnabled();
        updateStatusForState();
    }

    private void evaluateOngoingGoal(Position pos, int whiteCp, Integer whiteMateMoves) {
        int userCp = drill.userWhite ? whiteCp : -whiteCp;
        Integer userMateMoves = toUserMateMoves(whiteMateMoves);
        int userMoves = countUserMoves();

        if (drill.goal == EndgameDrill.Goal.WIN) {
            boolean bareMateOnly = isBareCheckmateDrill(steps.get(0).pos, drill.userWhite);
            boolean promoted = hasPromotedQueen(steps.get(0).pos, pos, drill.userWhite);

            if (!bareMateOnly) {
                boolean startedBelow = startUserCp == null || startUserCp < WIN_CP_THRESHOLD;
                boolean forcedMate = userMateMoves != null && userMateMoves > 0 && userMoves >= 4;
                boolean reachedWin = startedBelow
                        ? (userMoves >= 3 && (userCp >= WIN_CP_THRESHOLD || (userMateMoves != null && userMateMoves > 0)))
                        : ((userMoves >= 5 && (userCp >= WIN_STRONG_THRESHOLD || promoted || (userMateMoves != null && userMateMoves > 0)))
                           || (userMoves >= 6 && (userCp >= WIN_CP_THRESHOLD || (userMateMoves != null && userMateMoves > 0))));
                if (forcedMate || reachedWin) {
                    completeDrill(true, "Winning advantage achieved (" + formatUserEval(userCp, userMateMoves) + ")!");
                    return;
                }
            }

            board.setInteractive(true);
            boolean slipping = (userMateMoves != null && userMateMoves < 0)
                    || (userMateMoves == null && userCp < 100);
            if (slipping) {
                statusLabel.setText("Careful \u2014 winning advantage slipped (" + formatUserEval(userCp, userMateMoves) + "). Try Undo Move or Reset Position.");
            } else {
                updateStatusForState();
            }
        } else {
            // Goal.DRAW
            boolean holding = (userMateMoves != null && userMateMoves > 0)
                    || (userMateMoves == null && userCp >= -DRAW_HOLD_TOLERANCE);
            if (userMoves >= DRAW_HOLD_USER_MOVES && holding) {
                completeDrill(true, "Draw held! Evaluation " + formatUserEval(userCp, userMateMoves) + " after " + userMoves + " moves.");
                return;
            }
            board.setInteractive(true);
            boolean inDanger = (userMateMoves != null && userMateMoves < 0)
                    || (userMateMoves == null && userCp < -175);
            if (inDanger) {
                statusLabel.setText("Danger \u2014 position is slipping (" + formatUserEval(userCp, userMateMoves) + "). Try Undo Move or Reset Position.");
            } else {
                updateStatusForState();
            }
        }
    }

    private void resolveTerminal(Position pos, String reason) {
        boolean isMate = pos.inCheck(pos.white);
        if (isMate) {
            boolean whiteDelivered = !pos.white;
            boolean userWon = (whiteDelivered == drill.userWhite);
            if (userWon) completeDrill(true, "Checkmate! Drill completed.");
            else completeDrill(false, "Opponent delivered checkmate. Try Reset Position.");
            return;
        }
        // Stalemate, insufficient material, 50-move rule, or threefold repetition
        if (drill.goal == EndgameDrill.Goal.DRAW) {
            completeDrill(true, reason + " \u2014 Goal achieved!");
        } else {
            completeDrill(false, reason + " \u2014 you needed to win this endgame. Try Reset Position.");
        }
    }

    private void completeDrill(boolean success, String message) {
        drillFinished = true;
        engineThinking = false;
        board.setInteractive(false);
        if (success) {
            progress.recordSuccess(drill.id, !usedHint, drill.goal == EndgameDrill.Goal.WIN ? "WIN" : "DRAW");
        } else {
            progress.recordFailure(drill.id, "LOSS");
        }
        saveProgress();
        drillBox.repaint();
        updateMasteryLabel();
        updateControlsEnabled();
        statusLabel.setText(message);
    }

    // ================================================================ Controls: Undo, Hint, Reset Progress

    private void undoMove() {
        if (drill == null || steps.size() <= 1) return;
        token++;
        stopEngineIfSearching();
        engineThinking = false;
        drillFinished = false;
        board.setArrows(List.of());

        // Roll back to the most recent state where it is the user's turn
        steps.remove(steps.size() - 1);
        while (steps.size() > 1 && steps.get(steps.size() - 1).pos.white != drill.userWhite) {
            steps.remove(steps.size() - 1);
        }
        viewIndex = steps.size() - 1;
        Step cur = steps.get(viewIndex);
        board.setPosition(cur.pos, cur.lastMove, null);
        board.setInteractive(cur.pos.white == drill.userWhite);
        if (cur.whiteCp != null) updateEvalDisplay(cur.whiteCp, cur.whiteMateMoves);
        refreshHistoryList();
        updateControlsEnabled();
        updateStatusForState();
    }

    private void onHint() {
        if (drill == null || steps.isEmpty()) return;
        usedHint = true;

        StringBuilder sb = new StringBuilder(drill.principle);
        if (!drill.hintText.isBlank()) sb.append("\n\nHint: ").append(drill.hintText);
        if (!drill.keySquares.isEmpty()) sb.append("\nKey squares: ").append(String.join(", ", drill.keySquares));
        principleArea.setText(sb.toString());
        principleArea.setCaretPosition(0);

        if (drillFinished || engineThinking || viewIndex != steps.size() - 1) return;
        final Position curPos = steps.get(viewIndex).pos;
        if (curPos.white != drill.userWhite) return;

        statusLabel.setText("Calculating best move hint...");
        final int tk = token;
        ctx.engineExec().submit(() -> {
            if (tk != token) return;
            Engine e = ctx.engine();
            if (e == null || !ctx.engineReady()) {
                SwingUtilities.invokeLater(() -> {
                    if (tk == token) statusLabel.setText("Hint shown in the principle box (Stockfish offline).");
                });
                return;
            }
            try {
                engineSearching = true;
                Analysis a;
                try {
                    a = e.analyze(curPos, HINT_THINK_MS);
                } finally {
                    engineSearching = false;
                }
                if (tk != token || a == null) return;
                Move best = pickBestMove(a, curPos);
                if (best == null) return;
                String san = curPos.san(best);
                SwingUtilities.invokeLater(() -> {
                    if (tk != token || viewIndex != steps.size() - 1) return;
                    board.setArrows(List.of(new BoardPanel.Arrow(best.from, best.to, 1)));
                    statusLabel.setText("Hint: try " + san + " (shown with an arrow on the board).");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (tk == token) statusLabel.setText("Hint shown above (" + ex.getMessage() + ").");
                });
            }
        });
    }

    private void onResetProgress() {
        if (JOptionPane.showConfirmDialog(this,
                "Clear all saved endgame progress (~/.chesscoach/endgame_progress.json)?",
                "Endgame Trainer",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            progress.resetAll();
            saveProgress();
            drillBox.repaint();
            updateMasteryLabel();
            statusLabel.setText("Endgame progress reset.");
        }
    }

    // ================================================================ History review & UI helpers

    private void goToStep(int idx) {
        if (idx < 0 || idx >= steps.size()) return;
        viewIndex = idx;
        Step st = steps.get(idx);
        board.setArrows(List.of());
        board.setPosition(st.pos, st.lastMove, null);
        boolean atLiveTurn = (idx == steps.size() - 1) && !drillFinished && !engineThinking && st.pos.white == drill.userWhite;
        board.setInteractive(atLiveTurn);
        if (st.whiteCp != null) updateEvalDisplay(st.whiteCp, st.whiteMateMoves);
        historyList.repaint();
        updateControlsEnabled();
        if (idx < steps.size() - 1) {
            statusLabel.setText("Reviewing move " + idx + " of " + (steps.size() - 1) + " \u2014 click the last move or press Right to resume.");
        } else {
            updateStatusForState();
        }
    }

    private void refreshHistoryList() {
        historyModel.clear();
        for (int i = 0; i < steps.size(); i++) {
            Step st = steps.get(i);
            if (i == 0) {
                historyModel.addElement("<html><span style='color:#9e9e9e'>0. Start position</span></html>");
            } else if (st.byUser) {
                historyModel.addElement("<html><span style='color:#66bb6a'><b>" + esc(st.label) + "</b></span></html>");
            } else {
                historyModel.addElement("<html><span style='color:#9e9e9e'>" + esc(st.label) + "</span></html>");
            }
        }
        if (!historyModel.isEmpty()) historyList.ensureIndexIsVisible(historyModel.size() - 1);
    }

    private void updateEvalDisplay(int whiteCp, Integer whiteMateMoves) {
        evalBar.setEval(whiteCp);
        int userCp = drill != null && !drill.userWhite ? -whiteCp : whiteCp;
        Integer userMateMoves = toUserMateMoves(whiteMateMoves);
        evalLabel.setText("Eval: " + formatUserEval(userCp, userMateMoves));
        if ((userMateMoves != null && userMateMoves > 0) || (userMateMoves == null && userCp >= 200)) {
            evalLabel.setForeground(OK);
        } else if ((userMateMoves != null && userMateMoves < 0) || (userMateMoves == null && userCp <= -150)) {
            evalLabel.setForeground(BAD);
        } else {
            evalLabel.setForeground(INFO);
        }
    }

    private Integer toUserMateMoves(Integer whiteMateMoves) {
        if (whiteMateMoves == null || whiteMateMoves == 0) return null;
        return (drill != null && !drill.userWhite) ? -whiteMateMoves : whiteMateMoves;
    }

    private static Integer extractWhiteMateMoves(Analysis a, boolean sideToMoveIsWhite) {
        if (a == null || a.lines == null || a.lines.isEmpty()) return null;
        Analysis.Line top = a.lines.get(0);
        if (top == null || !top.mate || top.mateIn == 0) return null;
        return sideToMoveIsWhite ? top.mateIn : -top.mateIn;
    }

    private String formatUserEval(int userCp, Integer userMateMoves) {
        if (userMateMoves != null && userMateMoves != 0) {
            return (userMateMoves > 0 ? "+M" : "-M") + Math.abs(userMateMoves);
        }
        return String.format(Locale.ROOT, "%+.2f", userCp / 100.0);
    }

    private void updateMasteryLabel() {
        int masteredAll = 0;
        for (EndgameDrill d : allDrills) {
            EndgameDrill.Stat st = progress.get(d.id);
            if (st != null && st.mastered) masteredAll++;
        }
        int masteredCat = 0;
        for (EndgameDrill d : filteredDrills) {
            EndgameDrill.Stat st = progress.get(d.id);
            if (st != null && st.mastered) masteredCat++;
        }
        masteryLabel.setText("<html>Mastered: <b>" + masteredCat + "/" + filteredDrills.size()
                + "</b> in view &bull; <b>" + masteredAll + "/" + allDrills.size() + "</b> total</html>");
    }

    private void updateControlsEnabled() {
        boolean hasDrill = drill != null;
        btnReset.setEnabled(hasDrill);
        btnUndo.setEnabled(hasDrill && !engineThinking && steps.size() > 1);
        btnHint.setEnabled(hasDrill && !engineThinking && !drillFinished && viewIndex == steps.size() - 1);
        btnNext.setEnabled(!filteredDrills.isEmpty());
    }

    private void updateStatusForState() {
        if (drill == null) return;
        if (drillFinished) return;
        if (engineThinking) {
            statusLabel.setText("Stockfish is thinking...");
            return;
        }
        String side = drill.userWhite ? "White" : "Black";
        String goalText = drill.goal == EndgameDrill.Goal.WIN
                ? "convert this winning endgame"
                : "hold the draw against Stockfish";
        statusLabel.setText("Your move (" + side + ") \u2014 " + goalText + ".");
    }

    private void stopEngineIfSearching() {
        if (!engineSearching) return;
        Engine e = ctx.engine();
        if (e != null) {
            try { e.stop(); } catch (Exception ignored) { }
        }
    }

    private void saveProgress() {
        try {
            progress.save();
        } catch (IOException e) {
            statusLabel.setText("Could not save endgame_progress.json: " + e.getMessage());
        }
    }

    // ================================================================ Chess helpers

    private int countUserMoves() {
        int n = 0;
        for (Step st : steps) if (st.byUser) n++;
        return n;
    }

    private static Move pickBestMove(Analysis a, Position pos) {
        if (a == null || a.lines == null || a.lines.isEmpty()) return null;
        Analysis.Line top = a.lines.get(0);
        if (top.pv == null || top.pv.isEmpty()) return null;
        return pos.parseUci(top.pv.get(0));
    }

    private String checkTerminal(Position pos) {
        String reason = pos.gameOverReason();
        if (reason != null) return reason;
        String key = pos.repKey();
        int reps = 0;
        for (Step st : steps) {
            if (st.pos.repKey().equals(key)) reps++;
        }
        if (reps >= 3) return "Draw by threefold repetition";
        return null;
    }

    /** True if the user has only a King and Rook/Bishops/Queen with zero pawns on either side (must deliver mate). */
    private static boolean isBareCheckmateDrill(Position start, boolean userWhite) {
        for (int sq = 0; sq < 64; sq++) {
            int pc = start.b[sq];
            if (pc == Position.P || pc == -Position.P) return false;
        }
        int oppPieces = 0;
        for (int sq = 0; sq < 64; sq++) {
            int pc = start.b[sq];
            if (pc == 0) continue;
            boolean isWhitePiece = pc > 0;
            if (isWhitePiece != userWhite) oppPieces++;
        }
        return oppPieces == 1;
    }

    private static boolean hasPromotedQueen(Position start, Position cur, boolean userWhite) {
        int qCode = userWhite ? Position.Q : -Position.Q;
        int startQ = 0, curQ = 0;
        for (int sq = 0; sq < 64; sq++) {
            if (start.b[sq] == qCode) startQ++;
            if (cur.b[sq] == qCode) curQ++;
        }
        return curQ > startQ;
    }

    private static String hex(Color c) {
        return String.format("#%06x", c.getRGB() & 0xFFFFFF);
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}