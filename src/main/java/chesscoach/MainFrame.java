package chesscoach;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Main window. The game is a tree of MoveNodes (main line + unlimited sidelines) tracked by currentNode.
 * Arrow keys: Left/Right = back / forward along the active continuation, Up/Down = cycle sibling variations.
 */
final class MainFrame extends JFrame {
    private static final int ANALYSIS_MS = 1500;
    private static final int PLAY_MS = 1000;

    private static final class NodeChat {
        String system;
        final List<GeminiClient.Turn> turns = new ArrayList<>();
        boolean followUpPending;
        String pendingQuestion;
        String followUpError;
    }

    private Config cfg;
    private volatile Engine engine;
    private volatile boolean engineReady;
    private volatile GeminiClient gemini;
    private volatile int elo = 1800;
    private volatile int generation;      // bumps when a game is reset / a move is retried
    private volatile int botGen;          // bumps on every navigation or move; stale bot replies are dropped
    private volatile boolean botThinking;

    private final ExecutorService engineExec = Executors.newSingleThreadExecutor(daemon("engine-worker"));
    private final ExecutorService geminiExec = Executors.newFixedThreadPool(2, daemon("gemini"));
    private final Map<String, Analysis> cache = Collections.synchronizedMap(new LinkedHashMap<String, Analysis>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Analysis> e) { return size() > 120; }
    });
    private final Map<MoveNode, NodeChat> coachChats = new IdentityHashMap<>();

    // game tree (EDT only, except parent-chain reads from the engine thread)
    private final Position startPos = Position.fromFen(Position.START_FEN);
    private MoveNode rootNode = new MoveNode(startPos);
    private volatile MoveNode currentNode = rootNode;
    private boolean playMode = true, userWhite = true;
    private String gameOver;

    // edit position state (EDT only)
    private boolean editingPosition;
    private boolean syncingEditUi;
    private Position editPos = Position.fromFen(Position.START_FEN);

    // UI
    private final BoardPanel board = new BoardPanel();
    private final EvalBar evalBar = new EvalBar();
    private final CardLayout rightCards = new CardLayout();
    private final JPanel rightPanel = new JPanel(rightCards);
    private final JComboBox<String> modeBox = new JComboBox<>(new String[]{"Play vs Stockfish", "Two-Player / Analysis"});
    private final JComboBox<String> sideBox = new JComboBox<>(new String[]{"Play as White", "Play as Black"});
    private final JSlider eloSlider = new JSlider(1320, 3190, 1800);
    private final JLabel eloLabel = new JLabel("Elo: 1800");
    private final JButton btnNew = new JButton("New Game"), btnRetry = new JButton("Retry Last Move"),
            btnAsk = new JButton("Ask Coach"), btnFlip = new JButton("Flip Board"),
            btnEdit = new JButton("Edit Position"), btnSettings = new JButton("Settings");
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel coachHeader = new JLabel(" ");
    private final JTextArea coachArea = new JTextArea();
    private final JPanel variationPanel = new JPanel();
    private final JTextField followUpField = new JTextField();
    private final JButton btnFollowUp = new JButton("Send");
    private final DefaultListModel<Row> historyModel = new DefaultListModel<>();
    private final JList<Row> historyList = new JList<>(historyModel);

    // edit position UI
    private final JToggleButton btnToolMove = new JToggleButton("Select / Move", true);
    private final JToggleButton btnToolRemove = new JToggleButton("Remove");
    private final JToggleButton btnTurnWhite = new JToggleButton("White to move", true);
    private final JToggleButton btnTurnBlack = new JToggleButton("Black to move");
    private final JCheckBox chkWk = new JCheckBox("White O-O (WK)"), chkWq = new JCheckBox("White O-O-O (WQ)"),
            chkBk = new JCheckBox("Black O-O (BK)"), chkBq = new JCheckBox("Black O-O-O (BQ)");
    private final JComboBox<String> epBox = new JComboBox<>();
    private final JLabel editValidationLabel = new JLabel(" ");
    private final JTextField editFenField = new JTextField();

    // opening explorer (Tab 1 label + Gemini context) and the extra tabs
    private final OpeningExplorerClient explorer = new OpeningExplorerClient(() -> cfg == null ? "" : cfg.lichessToken);
    private final JLabel openingLabel = new JLabel(" ");
    private final JTabbedPane tabs = new JTabbedPane();
    private PuzzlesTab puzzlesTab;
    private OpeningTrainerTab trainerTab;
    private EndgameTrainerTab endgameTab;
    private boolean scanRunning;
    private String scanSummary = "";
    private int unseenBlunders;

    private record Row(MoveNode node, int depth) { }

    MainFrame(Config cfg) {
        super("Chess Coach");
        this.cfg = cfg;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { shutdown(); }
        });
        buildUi();
        applyConfig();
        newGame();
        setMinimumSize(new Dimension(940, 660));
        setSize(1120, 800);
        setLocationRelativeTo(null);
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    // ================================================================ UI construction

    private void buildUi() {
        setLayout(new BorderLayout());
        final JPanel play = new JPanel(new BorderLayout());
        board.setHandler(this::playMove);
        board.setEditHandler(this::onBoardEdited);

        JPanel boardWrap = new JPanel(new BorderLayout(8, 0));
        boardWrap.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 0));
        boardWrap.add(evalBar, BorderLayout.WEST);
        boardWrap.add(board, BorderLayout.CENTER);
        play.add(boardWrap, BorderLayout.CENTER);

        rightPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        rightPanel.setPreferredSize(new Dimension(390, 700));

        JPanel playSidebar = new JPanel(new BorderLayout(0, 8));
        JPanel north = new JPanel(new BorderLayout(0, 4));
        north.add(buildControls(), BorderLayout.NORTH);
        openingLabel.setVerticalAlignment(SwingConstants.TOP);
        openingLabel.setPreferredSize(new Dimension(370, 82));
        openingLabel.setBorder(BorderFactory.createTitledBorder("Opening"));
        north.add(openingLabel, BorderLayout.CENTER);
        playSidebar.add(north, BorderLayout.NORTH);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, buildHistory(), buildCoachPanel());
        split.setResizeWeight(0.4);
        split.setBorder(null);
        playSidebar.add(split, BorderLayout.CENTER);

        rightPanel.add(playSidebar, "play");
        rightPanel.add(buildEditPanel(), "edit");
        play.add(rightPanel, BorderLayout.EAST);

        statusLabel.setBorder(BorderFactory.createEmptyBorder(4, 10, 6, 10));
        play.add(statusLabel, BorderLayout.SOUTH);

        puzzlesTab = new PuzzlesTab(context());
        puzzlesTab.setScanObserver(this::onScanState);
        trainerTab = new OpeningTrainerTab(context());
        endgameTab = new EndgameTrainerTab(context());
        tabs.addTab("Play & Analyze", play);
        tabs.addTab("Puzzles", puzzlesTab);
        tabs.addTab("Opening Trainer", trainerTab);
        tabs.addTab("Endgames", endgameTab);
        tabs.setFocusable(false);
        tabs.addChangeListener(e -> {
            Component sel = tabs.getSelectedComponent();
            if (sel == trainerTab) trainerTab.onShown();
            else if (sel == endgameTab) endgameTab.onShown();
            else if (sel == puzzlesTab) {
                unseenBlunders = 0;
                if (!scanRunning) {
                    tabs.setTitleAt(1, "Puzzles");
                    scanSummary = "";
                    updateStatus();
                }
            }
        });
        add(tabs, BorderLayout.CENTER);

        // Arrow-key navigation, independent of which component has focus.
        JRootPane rp = getRootPane();
        InputMap im = rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = rp.getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "nav.back");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "nav.forward");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "nav.prevSibling");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "nav.nextSibling");
        am.put("nav.back", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { navKey(0); } });
        am.put("nav.forward", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { navKey(1); } });
        am.put("nav.prevSibling", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { navKey(2); } });
        am.put("nav.nextSibling", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { navKey(3); } });
    }

    private void onScanState(boolean running, String status, int newFound) {
        scanRunning = running;
        scanSummary = status == null ? "" : status;
        boolean onPuzzles = tabs.getSelectedComponent() == puzzlesTab;
        if (running) {
            tabs.setTitleAt(1, "Puzzles (scanning" + (newFound > 0 ? ": " + newFound : "...") + ")");
        } else {
            if (!onPuzzles && newFound > 0) unseenBlunders = newFound;
            tabs.setTitleAt(1, !onPuzzles && unseenBlunders > 0 ? "Puzzles (+" + unseenBlunders + " new)" : "Puzzles");
        }
        updateStatus();
    }

    /** Arrow keys: Tab 1 keeps its original navigation (unless editing), Opening Trainer & Endgames browse their moves, Puzzles ignores them. */
    private void navKey(int kind) {
        int t = tabs.getSelectedIndex();
        if (t == 0) {
            if (editingPosition) return;
            switch (kind) {
                case 0 -> stepBack();
                case 1 -> stepForward();
                case 2 -> cycleSibling(-1);
                default -> cycleSibling(1);
            }
        } else if (t == 2) trainerTab.navigate(kind);
        else if (t == 3) endgameTab.navigate(kind);
    }

    private AppContext context() {
        return new AppContext() {
            @Override public Config config() { return cfg; }
            @Override public void saveConfig() {
                try {
                    cfg.save();
                } catch (IOException e) {
                    setStatus("Could not save settings: " + e.getMessage());
                }
            }
            @Override public Engine engine() { return engine; }
            @Override public boolean engineReady() { return engineReady; }
            @Override public ExecutorService engineExec() { return engineExec; }
            @Override public GeminiClient gemini() { return gemini; }
            @Override public ExecutorService geminiExec() { return geminiExec; }
            @Override public OpeningExplorerClient explorer() { return explorer; }
        };
    }

    private void addRow(JPanel parent, JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        parent.add(c);
        parent.add(Box.createVerticalStrut(6));
    }

    private JComponent buildControls() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{modeBox, sideBox, eloSlider, btnNew, btnRetry, btnAsk, btnFlip, btnEdit, btnSettings}) c.setFocusable(false);

        addRow(p, modeBox);
        JPanel r2 = new JPanel(new GridLayout(1, 2, 8, 0));
        r2.add(sideBox);
        r2.add(eloLabel);
        addRow(p, r2);
        addRow(p, eloSlider);
        JPanel btns = new JPanel(new GridLayout(0, 2, 6, 6));
        btns.add(btnNew);
        btns.add(btnRetry);
        btns.add(btnAsk);
        btns.add(btnFlip);
        btns.add(btnEdit);
        btns.add(btnSettings);
        addRow(p, btns);

        modeBox.addActionListener(e -> {
            playMode = modeBox.getSelectedIndex() == 0;
            sideBox.setEnabled(playMode);
            eloSlider.setEnabled(playMode);
            eloLabel.setEnabled(playMode);
            newGame();
        });
        sideBox.addActionListener(e -> {
            userWhite = sideBox.getSelectedIndex() == 0;
            newGame();
        });
        eloSlider.addChangeListener(e -> {
            elo = eloSlider.getValue();
            eloLabel.setText("Elo: " + elo + (elo >= 3190 ? " (max)" : ""));
        });
        btnNew.addActionListener(e -> newGame());
        btnRetry.addActionListener(e -> retryLastMove());
        btnAsk.addActionListener(e -> onAskCoach());
        btnFlip.addActionListener(e -> {
            board.setFlipped(!board.isFlipped());
            evalBar.setFlipped(board.isFlipped());
        });
        btnEdit.addActionListener(e -> enterEditMode());
        btnSettings.addActionListener(e -> openSettings());
        return p;
    }

    private JComponent buildEditPanel() {
        JPanel outer = new JPanel(new BorderLayout(0, 8));

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JLabel title = new JLabel("Edit Position");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        addRow(top, title);

        JButton btnDone = new JButton("Done (Apply Position)");
        JButton btnCancel = new JButton("Cancel");
        JButton btnEditFlip = new JButton("Flip Board");
        for (JButton b : new JButton[]{btnDone, btnCancel, btnEditFlip}) b.setFocusable(false);
        btnDone.addActionListener(e -> exitEditModeApply());
        btnCancel.addActionListener(e -> exitEditModeCancel());
        btnEditFlip.addActionListener(e -> {
            board.setFlipped(!board.isFlipped());
            evalBar.setFlipped(board.isFlipped());
        });

        JPanel topBtns = new JPanel(new GridLayout(1, 2, 6, 0));
        topBtns.add(btnDone);
        topBtns.add(btnCancel);
        addRow(top, topBtns);

        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

        // Tools + piece palette
        JPanel palettePanel = new JPanel();
        palettePanel.setLayout(new BoxLayout(palettePanel, BoxLayout.Y_AXIS));
        palettePanel.setBorder(BorderFactory.createTitledBorder("Piece Palette & Tools"));

        ButtonGroup toolGroup = new ButtonGroup();
        JPanel toolRow = new JPanel(new GridLayout(1, 2, 6, 0));
        btnToolMove.setFocusable(false);
        btnToolRemove.setFocusable(false);
        toolGroup.add(btnToolMove);
        toolGroup.add(btnToolRemove);
        toolRow.add(btnToolMove);
        toolRow.add(btnToolRemove);
        btnToolMove.addActionListener(e -> board.setEditTool(BoardPanel.TOOL_MOVE));
        btnToolRemove.addActionListener(e -> board.setEditTool(BoardPanel.TOOL_REMOVE));
        addRow(palettePanel, toolRow);

        JPanel piecesGrid = new JPanel(new GridLayout(2, 6, 4, 4));
        int[] whiteOrder = {Position.K, Position.Q, Position.R, Position.B, Position.N, Position.P};
        int[] blackOrder = {-Position.K, -Position.Q, -Position.R, -Position.B, -Position.N, -Position.P};
        for (int p : whiteOrder) piecesGrid.add(paletteButton(p, toolGroup));
        for (int p : blackOrder) piecesGrid.add(paletteButton(p, toolGroup));
        addRow(palettePanel, piecesGrid);

        JLabel hint = new JLabel("<html><span style='color:#9e9e9e'>Left-click/drag: place or move &bull; Right-click: clear square</span></html>");
        hint.setFont(hint.getFont().deriveFont(11.5f));
        addRow(palettePanel, hint);

        JPanel quickRow = new JPanel(new GridLayout(1, 3, 6, 0));
        JButton btnStartPos = new JButton("Starting Pos");
        JButton btnClearPos = new JButton("Clear Board");
        btnStartPos.setFocusable(false);
        btnClearPos.setFocusable(false);
        btnStartPos.addActionListener(e -> setEditPosition(Position.fromFen(Position.START_FEN)));
        btnClearPos.addActionListener(e -> {
            Position empty = new Position();
            empty.white = true;
            empty.castle = 0;
            empty.ep = -1;
            setEditPosition(empty);
        });
        quickRow.add(btnStartPos);
        quickRow.add(btnClearPos);
        quickRow.add(btnEditFlip);
        addRow(palettePanel, quickRow);
        addRow(body, palettePanel);

        // Side to move
        JPanel sidePanel = new JPanel(new GridLayout(1, 2, 6, 0));
        sidePanel.setBorder(BorderFactory.createTitledBorder("Side to Move"));
        ButtonGroup turnGroup = new ButtonGroup();
        btnTurnWhite.setFocusable(false);
        btnTurnBlack.setFocusable(false);
        turnGroup.add(btnTurnWhite);
        turnGroup.add(btnTurnBlack);
        btnTurnWhite.addActionListener(e -> updateEditMetadata());
        btnTurnBlack.addActionListener(e -> updateEditMetadata());
        sidePanel.add(btnTurnWhite);
        sidePanel.add(btnTurnBlack);
        addRow(body, sidePanel);

        // Castling rights
        JPanel castlePanel = new JPanel(new GridLayout(2, 2, 6, 2));
        castlePanel.setBorder(BorderFactory.createTitledBorder("Castling Rights"));
        for (JCheckBox cb : new JCheckBox[]{chkWk, chkWq, chkBk, chkBq}) {
            cb.setFocusable(false);
            cb.addActionListener(e -> updateEditMetadata());
            castlePanel.add(cb);
        }
        addRow(body, castlePanel);

        // En passant
        JPanel epPanel = new JPanel(new BorderLayout(8, 0));
        epPanel.setBorder(BorderFactory.createTitledBorder("En Passant Target Square"));
        epBox.setFocusable(false);
        epBox.addItem("None (-)");
        for (int c = 0; c < 8; c++) epBox.addItem(Position.sqName(2 * 8 + c)); // a6..h6
        for (int c = 0; c < 8; c++) epBox.addItem(Position.sqName(5 * 8 + c)); // a3..h3
        epBox.addActionListener(e -> updateEditMetadata());
        epPanel.add(new JLabel("Square:"), BorderLayout.WEST);
        epPanel.add(epBox, BorderLayout.CENTER);
        addRow(body, epPanel);

        // Live FEN + validation status
        editFenField.setEditable(false);
        editFenField.setFocusable(false);
        editFenField.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        JPanel fenPanel = new JPanel(new BorderLayout());
        fenPanel.setBorder(BorderFactory.createTitledBorder("FEN"));
        fenPanel.add(editFenField, BorderLayout.CENTER);
        addRow(body, fenPanel);

        editValidationLabel.setVerticalAlignment(SwingConstants.TOP);
        JPanel valPanel = new JPanel(new BorderLayout());
        valPanel.setBorder(BorderFactory.createTitledBorder("Validation"));
        valPanel.add(editValidationLabel, BorderLayout.CENTER);
        valPanel.setPreferredSize(new Dimension(350, 68));
        addRow(body, valPanel);

        outer.add(top, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(body);
        scroll.setBorder(null);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        outer.add(scroll, BorderLayout.CENTER);
        return outer;
    }

    private JToggleButton paletteButton(int piece, ButtonGroup group) {
        String side = piece > 0 ? "White" : "Black";
        String name = Position.NAMES[Math.abs(piece)];
        JToggleButton b = new JToggleButton(pieceIcon(piece, 26));
        b.setFocusable(false);
        b.setToolTipText(side + " " + name);
        b.setMargin(new Insets(3, 3, 3, 3));
        b.addActionListener(e -> board.setEditTool(piece));
        group.add(b);
        return b;
    }

    private static Icon pieceIcon(int piece, int size) {
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g0, int x, int y) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                PiecePainter.draw(g, piece, x + 1, y + 1, size - 2);
                g.dispose();
            }
        };
    }

    private JComponent buildHistory() {
        historyList.setFixedCellHeight(26);
        historyList.setFocusable(false);
        historyList.setCellRenderer(new HistoryCell());
        historyList.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                int i = historyList.locationToIndex(e.getPoint());
                if (i < 0) return;
                Rectangle r = historyList.getCellBounds(i, i);
                if (r != null && r.contains(e.getPoint())) goTo(historyModel.get(i).node());
            }
        });
        JScrollPane sp = new JScrollPane(historyList);
        sp.setFocusable(false);
        sp.setBorder(BorderFactory.createTitledBorder("Moves & variations"));
        sp.setMinimumSize(new Dimension(100, 120));
        return sp;
    }

    /** Panel that always matches the viewport width so wrapped text lays out correctly. */
    private static final class WidthPanel extends JPanel implements Scrollable {
        WidthPanel(LayoutManager lm) { super(lm); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return 64; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private JComponent buildCoachPanel() {
        coachArea.setLineWrap(true);
        coachArea.setWrapStyleWord(true);
        coachArea.setEditable(false);
        coachArea.setFocusable(false);        // so Left/Right/Up/Down never get eaten by the text area
        coachArea.setFont(coachArea.getFont().deriveFont(14f));
        coachArea.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        coachHeader.setFont(coachHeader.getFont().deriveFont(Font.BOLD, 14f));
        variationPanel.setLayout(new BoxLayout(variationPanel, BoxLayout.Y_AXIS));

        JPanel body = new WidthPanel(new BorderLayout(0, 8));
        body.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JPanel mid = new JPanel(new BorderLayout(0, 8));
        mid.add(coachArea, BorderLayout.NORTH);
        mid.add(variationPanel, BorderLayout.CENTER);
        body.add(coachHeader, BorderLayout.NORTH);
        body.add(mid, BorderLayout.CENTER);

        JScrollPane sp = new JScrollPane(body);
        sp.setFocusable(false);
        sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(null);

        followUpField.setToolTipText("Ask a follow-up question about this move (Enter to send, Esc to return to board)");
        followUpField.addActionListener(e -> onFollowUp());
        followUpField.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "blur");
        followUpField.getActionMap().put("blur", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { getRootPane().requestFocusInWindow(); }
        });
        btnFollowUp.setFocusable(false);
        btnFollowUp.addActionListener(e -> onFollowUp());

        JPanel followRow = new JPanel(new BorderLayout(6, 0));
        followRow.setBorder(BorderFactory.createEmptyBorder(4, 6, 6, 6));
        followRow.add(followUpField, BorderLayout.CENTER);
        followRow.add(btnFollowUp, BorderLayout.EAST);

        JPanel outer = new JPanel(new BorderLayout(0, 0));
        outer.setBorder(BorderFactory.createTitledBorder("Coach"));
        outer.setMinimumSize(new Dimension(100, 140));
        outer.add(sp, BorderLayout.CENTER);
        outer.add(followRow, BorderLayout.SOUTH);
        return outer;
    }

    /** History row: indentation shows sideline depth; badge shows move quality. */
    private final class HistoryCell extends JComponent implements ListCellRenderer<Row> {
        private Row row;
        private boolean current;

        @Override public Component getListCellRendererComponent(JList<? extends Row> l, Row v, int i, boolean s, boolean f) {
            row = v;
            current = v.node() == currentNode;
            return this;
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            Color bg = UIManager.getColor("List.background");
            g.setColor(current ? new Color(0x3D5A80) : (bg != null ? bg : Color.DARK_GRAY));
            g.fillRect(0, 0, w, h);
            int indent = 10 + row.depth() * 18;
            if (row.depth() > 0) {
                g.setColor(new Color(0x666666));
                g.fillRect(indent - 8, 0, 2, h);
            }
            MoveNode n = row.node();
            g.setFont(getFont().deriveFont(14f));
            FontMetrics fm = g.getFontMetrics();
            int base = (h + fm.getAscent() - fm.getDescent()) / 2;
            Color fg = UIManager.getColor("Label.foreground");
            if (n.isRoot()) {
                g.setColor(Color.GRAY);
                String rootText = n.pos.toFen().equals(Position.START_FEN) ? "Start position" : "Custom position";
                g.drawString(rootText, indent, base);
            } else {
                g.setColor(n.sim ? new Color(0xFFB74D) : (fg != null ? fg : Color.WHITE));
                g.drawString(n.ply.numberedSan(), indent, base);
                if (n.ply.cls != null) BadgePainter.paint(g, w - 16, h / 2.0, 8, n.ply.cls);
            }
            g.dispose();
        }
    }

    // ================================================================ Edit Position flow

    private void enterEditMode() {
        if (editingPosition) return;
        generation++;
        botGen++;
        stopEngine();
        editingPosition = true;
        btnToolMove.setSelected(true);
        board.setEditTool(BoardPanel.TOOL_MOVE);
        board.setEditMode(true);
        board.setArrows(List.of());
        evalBar.setEval(0);
        setEditPosition(currentNode.pos.copy());
        rightCards.show(rightPanel, "edit");
        updateStatus();
    }

    private void setEditPosition(Position p) {
        editPos = p.copy();
        editPos.half = 0;
        editPos.full = Math.max(1, editPos.full);
        board.setPosition(editPos, null, null);
        syncEditControlsFromPos();
    }

    private void onBoardEdited(Position newPos) {
        if (!editingPosition) return;
        editPos = newPos.copy();
        editPos.white = btnTurnWhite.isSelected();
        editPos.castle = readCastlingMask();
        editPos.ep = readEpSquare();
        editPos.half = 0;
        editPos.full = Math.max(1, editPos.full);
        refreshEditStatus();
    }

    private void syncEditControlsFromPos() {
        syncingEditUi = true;
        try {
            btnTurnWhite.setSelected(editPos.white);
            btnTurnBlack.setSelected(!editPos.white);
            chkWk.setSelected((editPos.castle & 1) != 0);
            chkWq.setSelected((editPos.castle & 2) != 0);
            chkBk.setSelected((editPos.castle & 4) != 0);
            chkBq.setSelected((editPos.castle & 8) != 0);
            if (editPos.ep >= 0) {
                String sqName = Position.sqName(editPos.ep);
                epBox.setSelectedItem(sqName);
                if (!sqName.equals(epBox.getSelectedItem())) epBox.setSelectedIndex(0);
            } else {
                epBox.setSelectedIndex(0);
            }
        } finally {
            syncingEditUi = false;
        }
        refreshEditStatus();
    }

    private void updateEditMetadata() {
        if (!editingPosition || syncingEditUi) return;
        editPos = editPos.copy();
        editPos.white = btnTurnWhite.isSelected();
        editPos.castle = readCastlingMask();
        editPos.ep = readEpSquare();
        editPos.half = 0;
        editPos.full = Math.max(1, editPos.full);
        board.setPosition(editPos, null, null);
        refreshEditStatus();
    }

    private int readCastlingMask() {
        int m = 0;
        if (chkWk.isSelected()) m |= 1;
        if (chkWq.isSelected()) m |= 2;
        if (chkBk.isSelected()) m |= 4;
        if (chkBq.isSelected()) m |= 8;
        return m;
    }

    private int readEpSquare() {
        Object sel = epBox.getSelectedItem();
        if (!(sel instanceof String s) || s.startsWith("None")) return -1;
        return Position.sq(s);
    }

    private void refreshEditStatus() {
        editFenField.setText(editPos.toFen());
        editFenField.setCaretPosition(0);
        String err = editPos.validateSetup();
        if (err == null) {
            editValidationLabel.setText("<html><div style='width:330px;color:#66bb6a'>Position is valid and ready to play or analyze.</div></html>");
        } else {
            editValidationLabel.setText("<html><div style='width:330px;color:#ef5350'>" + html(err) + "</div></html>");
        }
    }

    private void exitEditModeCancel() {
        if (!editingPosition) return;
        exitEditVisualOnly();
        refreshAll();
        maybeBotMove();
    }

    private void exitEditModeApply() {
        if (!editingPosition) return;
        Position candidate = editPos.copy();
        candidate.white = btnTurnWhite.isSelected();
        candidate.castle = readCastlingMask();
        candidate.ep = readEpSquare();
        candidate.half = 0;
        candidate.full = 1;

        String err = candidate.validateSetup();
        if (err != null) {
            refreshEditStatus();
            JOptionPane.showMessageDialog(this, err, "Invalid Position", JOptionPane.WARNING_MESSAGE);
            return;
        }

        exitEditVisualOnly();
        applyCustomPosition(candidate);
    }

    private void exitEditVisualOnly() {
        editingPosition = false;
        board.setEditMode(false);
        rightCards.show(rightPanel, "play");
    }

    private void applyCustomPosition(Position custom) {
        generation++;
        botGen++;
        stopEngine();
        cache.clear();
        coachChats.clear();
        variationPanel.removeAll();
        followUpField.setText("");
        evalBar.setEval(0);

        rootNode = new MoveNode(custom);
        currentNode = rootNode;
        gameOver = computeGameOver();
        refreshAll();

        final int gen = generation;
        engineExec.submit(() -> {
            try {
                Engine e = engine;
                if (e != null && engineReady) e.newGame();
                if (gen != generation) return;
                analysisFor(custom, gen);
            } catch (Exception ex) {
                setStatus("Engine error: " + ex.getMessage());
            }
        });
        maybeBotMove();
    }

    // ================================================================ config / engine lifecycle

    private void applyConfig() {
        gemini = cfg.hasKey() ? new GeminiClient(cfg.apiKey, cfg.model) : null;
        engineReady = false;
        final String path = cfg.stockfishPath;
        engineExec.submit(() -> {
            try {
                Engine old = engine;
                if (old != null) old.close();
                Engine e = new Engine();
                e.start(path);
                engine = e;
                engineReady = true;
                SwingUtilities.invokeLater(this::updateStatus);
            } catch (Exception ex) {
                engineReady = false;
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                        "Could not start Stockfish:\n" + ex.getMessage() + "\n\nOpen Settings to choose another file.",
                        "Stockfish error", JOptionPane.ERROR_MESSAGE));
            }
        });
    }

    private void openSettings() {
        Config c = SetupDialog.show(this, cfg);
        if (c == null) return;
        try {
            c.save();
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Could not save settings: " + e.getMessage(), "Settings", JOptionPane.WARNING_MESSAGE);
        }
        cfg = c;
        applyConfig();
        newGame();
        puzzlesTab.onConfigChanged();
        endgameTab.onConfigChanged();
    }

    private void shutdown() {
        generation++;
        botGen++;
        puzzlesTab.shutdown();
        endgameTab.shutdown();
        explorer.close();
        Engine e = engine;
        if (e != null) e.close();
        dispose();
        System.exit(0);
    }

    private void stopEngine() {
        Engine e = engine;
        if (e != null) e.stop();
    }

    // ================================================================ tree helpers

    private boolean viewingHistory() {
        MoveNode n = currentNode;
        return n.sim || n.hasRealChild();
    }

    private boolean botToMove() {
        MoveNode n = currentNode;
        return !editingPosition && playMode && gameOver == null && !viewingHistory() && n.pos.white != userWhite;
    }

    private String computeGameOver() {
        Position live = currentNode.pos;
        String r = live.gameOverReason();
        if (r != null) return r;
        String key = live.repKey();
        int count = 0;
        for (MoveNode n = currentNode; n != null; n = n.parent) if (n.pos.repKey().equals(key)) count++;
        return count >= 3 ? "Draw by threefold repetition" : null;
    }

    // ================================================================ game flow

    private void newGame() {
        if (editingPosition) exitEditVisualOnly();
        generation++;
        botGen++;
        stopEngine();
        rootNode = new MoveNode(startPos);
        coachChats.clear();
        followUpField.setText("");
        currentNode = rootNode;
        gameOver = null;
        if (playMode) {
            board.setFlipped(!userWhite);
            evalBar.setFlipped(!userWhite);
        }
        refreshAll();
        final int gen = generation;
        engineExec.submit(() -> {
            try {
                Engine e = engine;
                if (e != null && engineReady) e.newGame();
                if (gen != generation) return;
                analysisFor(startPos, gen);
            } catch (Exception ex) {
                setStatus("Engine error: " + ex.getMessage());
            }
        });
        maybeBotMove();
    }

    private void retryLastMove() {
        if (currentNode.isRoot()) return;
        generation++;
        botGen++;
        stopEngine();
        MoveNode cur = currentNode;
        while (true) {
            MoveNode removed = cur;
            cur = cur.parent;
            cur.children.remove(removed);
            coachChats.remove(removed);
            if (!playMode || removed.ply.whiteMoved == userWhite || cur.isRoot()) break;
        }
        followUpField.setText("");
        cur.activeIdx = 0;
        currentNode = cur;
        gameOver = computeGameOver();
        refreshAll();
        maybeBotMove();
    }

    /** Play a move from currentNode: step into a matching child, or append a new variation of any depth. */
    private void playMove(Move m) {
        if (editingPosition) return;
        MoveNode cur = currentNode;
        MoveNode existing = cur.findChild(m);
        if (existing != null) {
            if (existing.sim) {      // the user now really plays this hypothetical move
                existing.sim = false;
                final int gen = generation;
                engineExec.submit(() -> processNode(existing, gen, false));
            }
            goTo(existing);
            return;
        }
        MoveNode n = cur.addChild(new Ply(cur.pos, m), false);
        cur.activeIdx = cur.children.indexOf(n);
        botGen++;
        followUpField.setText("");
        currentNode = n;
        gameOver = computeGameOver();
        refreshAll();
        final int gen = generation;
        engineExec.submit(() -> processNode(n, gen, false));
        maybeBotMove();
    }

    /** Jump to any node (history click, arrow keys, coach lines). Pauses the bot while viewing history/variations. */
    private void goTo(MoveNode n) {
        if (n == null || editingPosition) return;
        if (botThinking) stopEngine();
        botGen++;
        followUpField.setText("");
        currentNode = n;
        if (n.parent != null) n.parent.activeIdx = n.parent.children.indexOf(n);
        gameOver = computeGameOver();
        refreshAll();
        maybeBotMove();      // resumes automatically once we are back at the active leaf on the bot's turn
    }

    private void stepBack() {
        MoveNode n = currentNode;
        if (n.parent != null) goTo(n.parent);
    }

    private void stepForward() {
        MoveNode n = currentNode;
        if (n.children.isEmpty()) return;
        goTo(n.children.get(Math.min(n.activeIdx, n.children.size() - 1)));
    }

    private void cycleSibling(int d) {
        MoveNode n = currentNode, p = n.parent;
        if (p == null || p.children.size() < 2) return;
        int idx = (p.children.indexOf(n) + d + p.children.size()) % p.children.size();
        goTo(p.children.get(idx));
    }

    private void maybeBotMove() {
        if (!botToMove()) return;
        final MoveNode at = currentNode;
        final Position p = at.pos;
        final int bg = botGen, gen = generation;
        engineExec.submit(() -> engineReply(at, p, bg, gen));
    }

    // ---------------------------------------------------------------- engine thread work

    private Analysis analysisFor(Position p, int gen) throws IOException, InterruptedException {
        if (p.legalMoves().isEmpty()) return null;
        String key = p.toFen();
        Analysis a = cache.get(key);
        if (a != null) return a;
        Engine e = engine;
        if (e == null || !engineReady) throw new IOException("Stockfish is not running - check Settings");
        a = e.analyze(p, ANALYSIS_MS);
        if (gen == generation) {
            cache.put(key, a);
            SwingUtilities.invokeLater(this::onAnalysisReady);
        }
        return a;
    }

    private void processNode(MoveNode n, int gen, boolean forceCoach) {
        if (gen != generation) return;
        Ply ply = n.ply;
        try {
            Analysis a0 = analysisFor(ply.before, gen);
            Analysis a1 = analysisFor(ply.after, gen);
            if (gen != generation || a0 == null) return;
            Ply prev = n.parent == null ? null : n.parent.ply;
            boolean inBook = true;
            for (MoveNode q = n.parent; q != null && q.ply != null; q = q.parent) {
                if (q.ply.cls != MoveClass.BOOK) { inBook = false; break; }
            }
            Classifier.Result r = Classifier.classify(ply, a0, a1,
                    prev == null ? null : prev.cls, prev == null ? null : prev.move, inBook);
            ply.aBefore = a0;
            ply.aAfter = a1;
            ply.lossPawns = r.lossCp() / 100.0;
            MoveClass cls = r.cls();
            if ((cls == MoveClass.INACCURACY || cls == MoveClass.MISTAKE) && isDatabaseMove(n)) cls = MoveClass.BOOK;   // gambits are theory, not errors
            ply.cls = cls;
            n.evalCp = a1 != null ? a1.whiteScore()
                    : (ply.after.inCheck(ply.after.white) ? (ply.after.white ? -10000 : 10000) : 0);
            SwingUtilities.invokeLater(() -> { if (gen == generation) refreshAll(); });
            if (forceCoach || ply.cls.triggersCoach) requestCoach(n);
        } catch (Exception e) {
            setStatus("Analysis error: " + e.getMessage());
        }
    }

    private void engineReply(MoveNode at, Position p, int bg, int gen) {
        if (bg != botGen || gen != generation) return;
        try {
            Engine e = engine;
            if (e == null || !engineReady) throw new IOException("Stockfish is not running - check Settings");
            String u;
            botThinking = true;
            try {
                u = e.play(p, elo, PLAY_MS);
            } finally {
                botThinking = false;
            }
            if (bg != botGen || gen != generation || u == null) return;
            Move m = p.parseUci(u);
            if (m == null) return;
            SwingUtilities.invokeLater(() -> {
                if (bg == botGen && gen == generation && currentNode == at && !editingPosition) playMove(m);
            });
        } catch (Exception ex) {
            setStatus("Engine error: " + ex.getMessage());
        }
    }

    // ================================================================ coach (Gemini)

    private void onAskCoach() {
        MoveNode n = currentNode;
        if (n.ply == null) { setStatus("Make a move first, then ask the coach about it."); return; }
        if (n.ply.cls == null) {
            setStatus("Stockfish is analyzing this move - the coach will answer when it is done.");
            final int gen = generation;
            engineExec.submit(() -> processNode(n, gen, true));
            return;
        }
        requestCoach(n);
    }

    private void requestCoach(MoveNode n) {
        final Ply ply = n.ply;
        final GeminiClient g = gemini;
        if (g == null) {
            ply.coachText = "The AI coach is off. Open Settings and add a Gemini API key to enable it.";
            n.coachNote = ply.coachText;
            ply.variations = List.of();
            SwingUtilities.invokeLater(() -> {
                coachChats.remove(n);
                showCoachForView();
            });
            return;
        }
        if (ply.coachPending) return;
        final int gen = generation;
        ply.coachPending = true;
        ply.coachText = null;
        n.coachNote = null;
        ply.variations = List.of();
        SwingUtilities.invokeLater(() -> {
            coachChats.remove(n);
            showCoachForView();
        });
        geminiExec.submit(() -> {
            String sys = CoachPrompt.SYSTEM;
            String userPrompt = null;
            CoachPrompt.Parsed parsed = null;
            String errText = null;
            try {
                String book = openingContext(n);
                sys = book == null ? CoachPrompt.SYSTEM : CoachPrompt.SYSTEM_WITH_BOOK;
                userPrompt = CoachPrompt.build(ply, book);
                String reply = g.generate(sys, userPrompt);
                parsed = CoachPrompt.parse(reply, ply);
                ply.coachText = parsed.text();
                n.coachNote = parsed.text();
                ply.variations = parsed.sims();
            } catch (Exception e) {
                errText = "Coach error: " + e.getMessage();
                ply.coachText = errText;
                n.coachNote = errText;
                ply.variations = List.of();
            } finally {
                ply.coachPending = false;
            }
            final String finalSys = sys;
            final String finalPrompt = userPrompt;
            final CoachPrompt.Parsed finalParsed = parsed;
            final String finalErr = errText;
            SwingUtilities.invokeLater(() -> {
                if (gen == generation && finalErr == null && finalParsed != null && finalPrompt != null) {
                    NodeChat chat = new NodeChat();
                    chat.system = finalSys;
                    chat.turns.add(new GeminiClient.Turn("user", finalPrompt));
                    chat.turns.add(new GeminiClient.Turn("model", finalParsed.text()));
                    coachChats.put(n, chat);
                }
                if (gen == generation) showCoachForView();
            });
        });
    }

    private void onFollowUp() {
        final MoveNode n = currentNode;
        final Ply vp = n.ply;
        final GeminiClient g = gemini;
        if (g == null || vp == null || vp.cls == null || vp.coachPending) return;
        String q = followUpField.getText().trim();
        if (q.isEmpty()) return;

        NodeChat existing = coachChats.get(n);
        if (existing != null && existing.followUpPending) return;

        final NodeChat chat = existing != null ? existing : new NodeChat();
        coachChats.put(n, chat);
        chat.followUpPending = true;
        chat.pendingQuestion = q;
        chat.followUpError = null;
        followUpField.setText("");
        showCoachForView();

        final int gen = generation;
        final String snapshotSys = chat.system;
        final List<GeminiClient.Turn> snapshotTurns = new ArrayList<>(chat.turns);
        final String initialNote = n.coachNote;

        geminiExec.submit(() -> {
            String sys = snapshotSys;
            List<GeminiClient.Turn> reqTurns = snapshotTurns;
            String answer = null;
            String err = null;
            try {
                if (reqTurns.isEmpty()) {
                    String book = openingContext(n);
                    sys = book == null ? CoachPrompt.SYSTEM : CoachPrompt.SYSTEM_WITH_BOOK;
                    String basePrompt = CoachPrompt.build(vp, book);
                    reqTurns = new ArrayList<>();
                    reqTurns.add(new GeminiClient.Turn("user", basePrompt));
                    reqTurns.add(new GeminiClient.Turn("model",
                            initialNote != null && !initialNote.isBlank() ? initialNote : "Ready for your question about this move."));
                } else {
                    reqTurns = new ArrayList<>(reqTurns);
                }
                reqTurns.add(new GeminiClient.Turn("user", q));
                String reply = g.generate(sys, reqTurns);
                answer = CoachPrompt.stripFormatting(reply);
            } catch (Exception e) {
                err = "Follow-up error: " + e.getMessage();
            }

            final String finalSys = sys;
            final List<GeminiClient.Turn> baseTurns = reqTurns;
            final String finalAnswer = answer;
            final String finalErr = err;
            SwingUtilities.invokeLater(() -> {
                if (gen != generation) return;
                chat.followUpPending = false;
                chat.pendingQuestion = null;
                if (finalErr != null) {
                    chat.followUpError = finalErr;
                } else {
                    chat.system = finalSys;
                    if (chat.turns.isEmpty()) {
                        for (int i = 0; i < baseTurns.size() - 1; i++) chat.turns.add(baseTurns.get(i));
                    }
                    chat.turns.add(new GeminiClient.Turn("user", q));
                    chat.turns.add(new GeminiClient.Turn("model", finalAnswer));
                }
                if (currentNode == n) showCoachForView();
            });
        });
    }

    // ---------------------------------------------------------------- opening explorer (first ~14 half-moves)

    private static int plyCount(MoveNode n) {
        int c = 0;
        for (MoveNode q = n; q.parent != null; q = q.parent) c++;
        return c;
    }

    /** True if the move is a reasonably popular Lichess move here (uses cached explorer data only; engine thread). */
    private boolean isDatabaseMove(MoveNode n) {
        if (n.ply == null || n.sim || plyCount(n) > OpeningExplorerClient.BOOK_PLIES) return false;
        OpeningInfo info = explorer.peek(n.ply.before.toFen());
        if (info == null) return false;
        OpeningInfo.DbMove m = info.find(n.ply.before.uci(n.move));
        return m != null && m.total() >= 300 && m.total() * 200 >= info.total();      // >= 0.5% of the games
    }

    /** Prompt block with the opening name and the top-3 database moves, or null (blocking: Gemini worker thread only). */
    private String openingContext(MoveNode n) {
        if (n.ply == null || n.sim || plyCount(n) > OpeningExplorerClient.BOOK_PLIES) return null;
        try {
            OpeningInfo before = explorer.get(n.ply.before.toFen());
            OpeningInfo after = null;
            try {
                after = explorer.get(n.fenAfter);
            } catch (IOException ignored) { }
            OpeningInfo named = after != null && after.named() ? after : explorer.nameFor(n);
            return CoachPrompt.openingBlock(n.ply, before, named);
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private void refreshOpening() {
        final MoveNode at = currentNode;
        final int ply = plyCount(at);
        OpeningInfo named = explorer.nameFor(at);
        if (at.sim || ply > OpeningExplorerClient.BOOK_PLIES) {
            showOpening(named, null, ply > OpeningExplorerClient.BOOK_PLIES ? "beyond the first " + OpeningExplorerClient.BOOK_PLIES + " half-moves" : "");
            return;
        }
        OpeningInfo here = explorer.peek(at.fenAfter);
        if (here != null) { showOpening(here.named() ? here : named, here, ""); return; }
        showOpening(named, null, "looking up...");
        explorer.fetchAsync(at.fenAfter, () -> currentNode == at && !editingPosition,
                info -> SwingUtilities.invokeLater(() -> {
                    if (currentNode == at && !editingPosition) showOpening(info.named() ? info : explorer.nameFor(at), info, "");
                }),
                err -> SwingUtilities.invokeLater(() -> {
                    if (currentNode == at && !editingPosition) openingLabel.setText("<html><span style='color:#9e9e9e'>" + html(err) + "</span></html>");
                }));
    }

    private void showOpening(OpeningInfo named, OpeningInfo here, String note) {
        StringBuilder s = new StringBuilder("<html>");
        s.append(named != null && named.named() ? "<b>" + html(named.label()) + "</b>" : "<span style='color:#9e9e9e'>No named opening</span>");
        if (!note.isEmpty()) s.append(" <span style='color:#9e9e9e'>(").append(html(note)).append(")</span>");
        StringBuilder tip = new StringBuilder("<html>Lichess games, ratings 1600-2000, rapid/classical<br>");
        if (here != null) {
            if (here.moves.isEmpty()) s.append("<br><span style='color:#9e9e9e'>Out of book: no games found</span>");
            for (OpeningInfo.DbMove m : here.top(3)) {
                s.append("<br><span style='font-family:monospace'>").append(html(OpeningInfo.statLine(m))).append("</span>");
                tip.append(html(m.san())).append(String.format(Locale.ROOT, ": %,d games (W %,d / D %,d / B %,d)<br>", m.total(), m.white(), m.draws(), m.black()));
            }
        }
        openingLabel.setText(s.append("</html>").toString());
        openingLabel.setToolTipText(tip.append("</html>").toString());
    }

    private static String html(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void showCoachForView() {
        variationPanel.removeAll();
        MoveNode n = currentNode;
        Ply vp = n.ply;
        NodeChat chat = coachChats.get(n);
        boolean scrollToBottom = false;

        if (vp == null) {
            coachHeader.setText("Coach");
            coachArea.setText(gemini == null
                    ? "Add a Gemini API key in Settings to enable the AI coach. The engine, arrows and move badges work without it."
                    : "Make a move. The coach comments automatically on inaccuracies, mistakes, misses, blunders, great and brilliant moves. "
                      + "Arrow keys: Left/Right step through moves, Up/Down switch between variations.");
        } else {
            MoveClass c = vp.cls;
            String head = html(vp.numberedSan() + (c == null ? "" : " " + c.suffix));
            if (c != null) {
                String hex = String.format("#%06x", c.color.getRGB() & 0xFFFFFF);
                String loss = vp.lossPawns >= 0.05 ? String.format(Locale.ROOT, " (-%.2f)", vp.lossPawns) : "";
                coachHeader.setText("<html>" + head + " <span style='color:" + hex + "'>" + c.label + loss + "</span></html>");
            } else {
                coachHeader.setText("<html>" + head + "</html>");
            }
            if (vp.coachPending) coachArea.setText("The coach is analyzing this move...");
            else {
                StringBuilder body = new StringBuilder();
                if (n.coachNote != null) {
                    body.append(n.coachNote);
                    for (Sim s : vp.variations) variationPanel.add(variationRow(n, s));
                } else if (c == null) {
                    body.append(n.sim ? "Hypothetical line from the coach. Press \"Ask Coach\" to analyze this move."
                            : "Stockfish is analyzing this move...");
                } else {
                    body.append("No automatic comment for this move. Press \"Ask Coach\" or ask a follow-up below.");
                }
                if (chat != null) {
                    if (chat.turns.size() > 2) {
                        scrollToBottom = true;
                        for (int i = 2; i < chat.turns.size(); i++) {
                            GeminiClient.Turn t = chat.turns.get(i);
                            body.append("\n\n").append("user".equals(t.role()) ? "You: " : "Coach: ").append(t.text());
                        }
                    }
                    if (chat.followUpPending && chat.pendingQuestion != null) {
                        scrollToBottom = true;
                        body.append("\n\nYou: ").append(chat.pendingQuestion).append("\nCoach: Thinking...");
                    } else if (chat.followUpError != null) {
                        scrollToBottom = true;
                        body.append("\n\n").append(chat.followUpError);
                    }
                }
                coachArea.setText(body.toString());
            }
        }
        boolean canFollowUp = gemini != null && vp != null && vp.cls != null && !vp.coachPending
                && (chat == null || !chat.followUpPending);
        followUpField.setEnabled(canFollowUp);
        btnFollowUp.setEnabled(canFollowUp);
        coachArea.setCaretPosition(scrollToBottom ? coachArea.getDocument().getLength() : 0);
        variationPanel.revalidate();
        variationPanel.repaint();
        coachArea.revalidate();
    }

    private JComponent variationRow(MoveNode src, Sim s) {
        JButton b = new JButton("<html><div style='width:270px;text-align:left'><b>&#9654; " + html(s.desc) + "</b><br>"
                + "<span style='color:#9e9e9e'>" + html(String.join("  ", s.labels)) + "</span></div></html>");
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setFocusable(false);
        b.addActionListener(e -> insertLine(src, s));
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBorder(BorderFactory.createEmptyBorder(3, 0, 3, 0));
        wrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        wrap.add(b, BorderLayout.CENTER);
        return wrap;
    }

    /** Graft a coach line into the tree as (reused or new) variation nodes and jump to its first move. */
    private void insertLine(MoveNode src, Sim s) {
        MoveNode start = (s.positions.get(0) == src.pos || src.parent == null) ? src : src.parent;
        MoveNode cur = start, first = null;
        for (Move m : s.moves) {
            MoveNode c = cur.findChild(m);
            if (c == null) c = cur.addChild(new Ply(cur.pos, m), true);
            cur.activeIdx = cur.children.indexOf(c);      // so Right-arrow follows the whole line
            if (first == null) first = c;
            cur = c;
        }
        goTo(first);
    }

    // ================================================================ view refresh (EDT)

    private void refreshAll() {
        if (editingPosition) return;
        refreshHistory();
        refreshBoard();
        updateEvalForView();
        refreshArrows();
        showCoachForView();
        refreshOpening();
        btnRetry.setEnabled(!currentNode.isRoot());
        btnAsk.setEnabled(currentNode.ply != null);
        updateStatus();
    }

    private void refreshHistory() {
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(rootNode, 0));
        flattenFrom(rootNode, 0, rows);
        historyModel.clear();
        int cur = 0;
        for (int i = 0; i < rows.size(); i++) {
            historyModel.addElement(rows.get(i));
            if (rows.get(i).node() == currentNode) cur = i;
        }
        historyList.ensureIndexIsVisible(cur);
    }

    /** Depth-first flatten: main move, then its sidelines (indented), then the main line continues. */
    private void flattenFrom(MoveNode n, int depth, List<Row> out) {
        while (!n.children.isEmpty()) {
            MoveNode main = n.children.get(0);
            out.add(new Row(main, depth));
            for (int i = 1; i < n.children.size(); i++) {
                MoveNode side = n.children.get(i);
                out.add(new Row(side, depth + 1));
                flattenFrom(side, depth + 1, out);
            }
            n = main;
        }
    }

    private void refreshBoard() {
        MoveNode n = currentNode;
        board.setPosition(n.pos, n.move, n.ply == null ? null : n.ply.cls);
        board.setInteractive(gameOver == null && (!playMode || n.pos.white == userWhite || viewingHistory()));
    }

    private void updateEvalForView() {
        Position p = currentNode.pos;
        if (p.legalMoves().isEmpty()) {
            evalBar.setEval(p.inCheck(p.white) ? (p.white ? -10000 : 10000) : 0);
            return;
        }
        Analysis a = cache.get(p.toFen());
        if (a != null) evalBar.setEval(a.whiteScore());
    }

    private List<BoardPanel.Arrow> toArrows(Position p, Analysis a) {
        List<BoardPanel.Arrow> out = new ArrayList<>();
        int rank = 1;
        for (Analysis.Line l : a.lines) {
            if (rank > 3) break;
            Move m = l.pv.isEmpty() ? null : p.parseUci(l.pv.get(0));
            if (m != null) out.add(new BoardPanel.Arrow(m.from, m.to, rank));
            rank++;
        }
        return out;
    }

    private boolean arrowsAllowed(Position p) {
        // don't spoil / compete with the bot while it is about to move
        return !editingPosition && !(playMode && gameOver == null && !viewingHistory() && p.white != userWhite);
    }

    /** Show cached top-3 arrows for the current position, or queue an analysis for them. */
    private void refreshArrows() {
        final MoveNode at = currentNode;
        final Position p = at.pos;
        if (p.legalMoves().isEmpty() || !arrowsAllowed(p)) { board.setArrows(List.of()); return; }
        Analysis a = cache.get(p.toFen());
        if (a != null) { board.setArrows(toArrows(p, a)); return; }
        board.setArrows(List.of());
        final int gen = generation;
        engineExec.submit(() -> {
            if (currentNode != at || gen != generation || editingPosition) return;     // user moved on; skip the 1.5 s search
            try {
                Analysis x = analysisFor(p, gen);
                if (x != null) SwingUtilities.invokeLater(() -> { if (currentNode == at && !editingPosition) board.setArrows(toArrows(p, x)); });
            } catch (Exception ignored) { }
        });
    }

    /** A new analysis finished: refresh eval bar + arrows from the cache and the history badges. */
    private void onAnalysisReady() {
        if (editingPosition) return;
        updateEvalForView();
        Position p = currentNode.pos;
        if (!p.legalMoves().isEmpty() && arrowsAllowed(p)) {
            Analysis a = cache.get(p.toFen());
            if (a != null) board.setArrows(toArrows(p, a));
        }
    }

    private void updateStatus() {
        String s;
        if (editingPosition) {
            s = "Edit Position mode - set up pieces and rules, then click Done (Apply Position) or Cancel.";
        } else if (gameOver != null) {
            s = gameOver;
        } else {
            Position live = currentNode.pos;
            s = (live.white ? "White" : "Black") + " to move";
            if (viewingHistory() && playMode) s += "  -  viewing history/variation, Stockfish paused";
            else if (playMode && live.white != userWhite) s += " - Stockfish is thinking...";
            if (!engineReady) s += "   (starting Stockfish...)";
        }
        if (scanSummary != null && !scanSummary.isEmpty()) {
            s += "  |  Chess.com scan: " + scanSummary;
        }
        setStatus(s);
    }

    private void setStatus(String s) {
        if (SwingUtilities.isEventDispatchThread()) statusLabel.setText(s);
        else SwingUtilities.invokeLater(() -> statusLabel.setText(s));
    }
}
