package chesscoach;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Tab 3. Explore: browse the repertoire tree by White/Black filter and line/branch with theory notes, debounced
 * Lichess Explorer statistics and book arrows (arrow keys work). Drill: opponent moves are auto-played, scope can
 * target the whole opening or a selected line/branch in ordered progression, wrong moves are marked and per-node
 * progress is saved to ~/.chesscoach/repertoire_progress.json.
 */
final class OpeningTrainerTab extends JPanel {
    private enum Mode { EXPLORE, DRILL }
    private enum DrillScope { WHOLE, BRANCH }
    private enum ColorFilter { ALL, WHITE, BLACK }

    private record BranchItem(MoveNode target, List<MoveNode> leaves, String label) {
        @Override public String toString() { return label; }
    }

    private static final Color OK = new Color(0x66BB6A), BAD = new Color(0xEF5350), DIM = new Color(0x9E9E9E), WARN = new Color(0xFFB74D);

    private final AppContext ctx;
    private final RepertoireProgress progress = RepertoireProgress.load();
    private final List<OpeningBook> books;
    private OpeningBook book;
    private Mode mode = Mode.EXPLORE;
    private ColorFilter colorFilter = ColorFilter.ALL;
    private int token;
    private boolean updatingCombos;
    private javax.swing.Timer statsTimer;

    // explore
    private MoveNode node;
    // drill
    private MoveNode drillNode, lastLeaf;
    private List<MoveNode> path = List.of();
    private final Set<MoveNode> mistakes = new HashSet<>();
    private boolean lineDone, locked;
    private int wrongHere, drillCursor;

    // UI
    private final BoardPanel board = new BoardPanel();
    private final JToggleButton btnAll = new JToggleButton("All", true), btnWhite = new JToggleButton("White"), btnBlack = new JToggleButton("Black");
    private final JComboBox<OpeningBook> bookBox = new JComboBox<>();
    private final JToggleButton btnExplore = new JToggleButton("Explore", true), btnDrill = new JToggleButton("Drill");
    private final CardLayout cards = new CardLayout();
    private final JPanel cardPanel = new JPanel(cards);
    private final JLabel statusLabel = new JLabel(" ");
    // explore
    private final JComboBox<BranchItem> exploreLineBox = new JComboBox<>();
    private final JLabel exploreHeader = new JLabel(" ");
    private final JLabel explorePathLabel = new JLabel(" ");
    private final JTextArea noteArea = new JTextArea();
    private final DefaultListModel<MoveNode> childModel = new DefaultListModel<>();
    private final JList<MoveNode> childList = new JList<>(childModel);
    private final JLabel statsLabel = new JLabel(" ");
    private final JButton btnBack = new JButton("Back"), btnForward = new JButton("Forward"), btnStart = new JButton("Start position");
    // drill
    private final JComboBox<String> drillScopeBox = new JComboBox<>(new String[]{"Whole Opening", "Selected Line / Branch"});
    private final JComboBox<BranchItem> drillBranchBox = new JComboBox<>();
    private final JLabel drillHeader = new JLabel(" ");
    private final JLabel drillStatus = new JLabel(" ");
    private final DefaultListModel<String> logModel = new DefaultListModel<>();
    private final JList<String> logList = new JList<>(logModel);
    private final JTextArea drillNote = new JTextArea();
    private final JLabel masteryLabel = new JLabel(" ");
    private final JButton btnNextLine = new JButton("Next line"), btnRestart = new JButton("Restart line"), btnShow = new JButton("Show answer");

    OpeningTrainerTab(AppContext ctx) {
        super(new BorderLayout());
        this.ctx = ctx;
        OpeningBook.Result r = OpeningBook.loadAll();
        books = r.books();
        buildUi();
        if (books.isEmpty()) {
            statusLabel.setText("No openings loaded" + (r.errors().isEmpty() ? "." : ": " + r.errors().get(0)));
            btnExplore.setEnabled(false);
            btnDrill.setEnabled(false);
            btnAll.setEnabled(false);
            btnWhite.setEnabled(false);
            btnBlack.setEnabled(false);
            return;
        }
        if (!r.errors().isEmpty()) statusLabel.setText("Some opening files were skipped: " + r.errors().get(0));
        updateFilterCounts();
        applyColorFilter(ColorFilter.ALL);
    }

    // ================================================================ UI

    private void buildUi() {
        board.setHandler(this::onBoardMove);
        JPanel boardWrap = new JPanel(new BorderLayout());
        boardWrap.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 0));
        boardWrap.add(board, BorderLayout.CENTER);
        add(boardWrap, BorderLayout.CENTER);

        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        right.setPreferredSize(new Dimension(390, 700));

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JPanel filters = new JPanel(new GridLayout(1, 3, 6, 0));
        ButtonGroup fg = new ButtonGroup();
        for (JToggleButton b : new JToggleButton[]{btnAll, btnWhite, btnBlack}) {
            b.setFocusable(false);
            fg.add(b);
            filters.add(b);
        }
        btnAll.addActionListener(e -> applyColorFilter(ColorFilter.ALL));
        btnWhite.addActionListener(e -> applyColorFilter(ColorFilter.WHITE));
        btnBlack.addActionListener(e -> applyColorFilter(ColorFilter.BLACK));
        top.add(filters);
        top.add(Box.createVerticalStrut(6));

        bookBox.setFocusable(false);
        bookBox.setRenderer(new BookCell());
        bookBox.addActionListener(e -> {
            if (updatingCombos) return;
            if (bookBox.getSelectedItem() instanceof OpeningBook b && b != book) selectBook(b);
        });
        top.add(bookBox);
        top.add(Box.createVerticalStrut(6));

        JPanel modes = new JPanel(new GridLayout(1, 2, 6, 0));
        ButtonGroup g = new ButtonGroup();
        for (JToggleButton b : new JToggleButton[]{btnExplore, btnDrill}) {
            b.setFocusable(false);
            g.add(b);
            modes.add(b);
        }
        btnExplore.addActionListener(e -> setMode(Mode.EXPLORE));
        btnDrill.addActionListener(e -> setMode(Mode.DRILL));
        top.add(modes);
        for (Component c : top.getComponents()) if (c instanceof JComponent jc) {
            jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            jc.setMaximumSize(new Dimension(Integer.MAX_VALUE, jc.getPreferredSize().height));
        }
        right.add(top, BorderLayout.NORTH);

        cardPanel.add(buildExplore(), "explore");
        cardPanel.add(buildDrill(), "drill");
        right.add(cardPanel, BorderLayout.CENTER);
        add(right, BorderLayout.EAST);

        statusLabel.setBorder(BorderFactory.createEmptyBorder(4, 10, 6, 10));
        add(statusLabel, BorderLayout.SOUTH);
    }

    private static void styleNote(JTextArea a) {
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setEditable(false);
        a.setFocusable(false);
        a.setFont(a.getFont().deriveFont(14f));
        a.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
    }

    private JComponent buildExplore() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        JPanel head = new JPanel();
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        exploreLineBox.setFocusable(false);
        exploreLineBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, exploreLineBox.getPreferredSize().height));
        exploreLineBox.addActionListener(e -> {
            if (updatingCombos || book == null) return;
            if (exploreLineBox.getSelectedItem() instanceof BranchItem item) jumpToExploreLine(item);
        });
        exploreHeader.setFont(exploreHeader.getFont().deriveFont(Font.BOLD, 14f));
        explorePathLabel.setFont(explorePathLabel.getFont().deriveFont(12f));
        for (JComponent c : new JComponent[]{exploreLineBox, exploreHeader, explorePathLabel}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            head.add(c);
            head.add(Box.createVerticalStrut(4));
        }
        p.add(head, BorderLayout.NORTH);

        styleNote(noteArea);
        JScrollPane notes = new JScrollPane(noteArea);
        notes.setBorder(BorderFactory.createTitledBorder("Theory notes"));
        notes.setPreferredSize(new Dimension(300, 175));

        childList.setFocusable(false);
        childList.setFixedCellHeight(26);
        childList.setCellRenderer(new ChildCell());
        childList.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) {
                int i = childList.locationToIndex(e.getPoint());
                if (i < 0) return;
                Rectangle r = childList.getCellBounds(i, i);
                if (r != null && r.contains(e.getPoint())) showNode(childModel.get(i));
            }
        });
        JScrollPane kids = new JScrollPane(childList);
        kids.setBorder(BorderFactory.createTitledBorder("Book moves (arrows on the board)"));
        kids.setPreferredSize(new Dimension(300, 125));
        kids.setMaximumSize(new Dimension(Integer.MAX_VALUE, 165));

        statsLabel.setVerticalAlignment(SwingConstants.TOP);
        JPanel stats = new JPanel(new BorderLayout());
        stats.setBorder(BorderFactory.createTitledBorder("Lichess explorer (1600-2000, rapid/classical)"));
        stats.add(statsLabel, BorderLayout.CENTER);
        stats.setPreferredSize(new Dimension(300, 96));
        stats.setMaximumSize(new Dimension(Integer.MAX_VALUE, 112));

        JPanel btns = new JPanel(new GridLayout(1, 3, 6, 0));
        for (JButton b : new JButton[]{btnBack, btnForward, btnStart}) {
            b.setFocusable(false);
            btns.add(b);
        }
        btnBack.addActionListener(e -> navigate(0));
        btnForward.addActionListener(e -> navigate(1));
        btnStart.addActionListener(e -> showNode(book.root));
        btns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));

        JPanel mid = new JPanel();
        mid.setLayout(new BoxLayout(mid, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{notes, kids, stats, btns}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            mid.add(c);
            mid.add(Box.createVerticalStrut(6));
        }
        p.add(mid, BorderLayout.CENTER);
        return p;
    }

    private JComponent buildDrill() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        JPanel head = new JPanel();
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));

        JPanel scopeRow = new JPanel(new BorderLayout(6, 0));
        scopeRow.add(new JLabel("Scope"), BorderLayout.WEST);
        drillScopeBox.setFocusable(false);
        drillScopeBox.addActionListener(e -> {
            if (updatingCombos || book == null) return;
            drillBranchBox.setEnabled(currentScope() == DrillScope.BRANCH);
            drillCursor = 0;
            if (mode == Mode.DRILL) startDrill(true);
        });
        scopeRow.add(drillScopeBox, BorderLayout.CENTER);
        scopeRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, scopeRow.getPreferredSize().height));

        drillBranchBox.setFocusable(false);
        drillBranchBox.setEnabled(false);
        drillBranchBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, drillBranchBox.getPreferredSize().height));
        drillBranchBox.addActionListener(e -> {
            if (updatingCombos || book == null) return;
            drillCursor = 0;
            if (mode == Mode.DRILL && currentScope() == DrillScope.BRANCH) startDrill(true);
        });

        drillHeader.setFont(drillHeader.getFont().deriveFont(Font.BOLD, 14f));
        drillStatus.setFont(drillStatus.getFont().deriveFont(Font.BOLD, 18f));
        for (JComponent c : new JComponent[]{scopeRow, drillBranchBox, drillHeader, drillStatus}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            head.add(c);
            head.add(Box.createVerticalStrut(4));
        }
        p.add(head, BorderLayout.NORTH);

        logList.setFocusable(false);
        logList.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v, i, false, false);
            }
        });
        JScrollPane log = new JScrollPane(logList);
        log.setBorder(BorderFactory.createTitledBorder("This line"));
        log.setPreferredSize(new Dimension(300, 180));

        styleNote(drillNote);
        JScrollPane note = new JScrollPane(drillNote);
        note.setBorder(BorderFactory.createTitledBorder("Why this move"));
        note.setPreferredSize(new Dimension(300, 110));
        note.setMaximumSize(new Dimension(Integer.MAX_VALUE, 155));

        JPanel btns = new JPanel(new GridLayout(1, 3, 6, 0));
        for (JButton b : new JButton[]{btnRestart, btnShow, btnNextLine}) {
            b.setFocusable(false);
            btns.add(b);
        }
        btnRestart.addActionListener(e -> restartLine());
        btnShow.addActionListener(e -> showAnswer());
        btnNextLine.addActionListener(e -> startDrill(false));
        btns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        JButton reset = new JButton("Reset progress for this opening");
        reset.setFocusable(false);
        reset.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        reset.addActionListener(e -> {
            if (book == null) return;
            if (JOptionPane.showConfirmDialog(this, "Forget all drill progress for " + book.name + "?", "Opening Trainer",
                    JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                progress.reset(book.id);
                saveProgress();
                drillCursor = 0;
                updateMastery();
                startDrill(true);
            }
        });

        JPanel mid = new JPanel();
        mid.setLayout(new BoxLayout(mid, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{log, note, masteryLabel, btns, reset}) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            mid.add(c);
            mid.add(Box.createVerticalStrut(6));
        }
        p.add(mid, BorderLayout.CENTER);
        return p;
    }

    /** Renders each opening in the selector with its trained side and ECO code. */
    private static final class BookCell extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
            super.getListCellRendererComponent(l, v, i, sel, foc);
            if (v instanceof OpeningBook b) {
                String side = b.userWhite ? "White" : "Black";
                String eco = b.eco == null || b.eco.isEmpty() ? "" : " (" + b.eco + ")";
                setText("[" + side + "] " + b.name + eco);
            }
            return this;
        }
    }

    /** One row of the explore list: SAN, progress dot, line name. */
    private final class ChildCell extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
            super.getListCellRendererComponent(l, v, i, sel, foc);
            MoveNode c = (MoveNode) v;
            String dot = "";
            if (book.isUserMove(c)) {
                RepertoireProgress.Stat st = progress.get(book.id, OpeningBook.pathKey(c));
                Color col = st == null ? DIM : st.mastered() ? OK : st.bad > 0 && st.streak == 0 ? WARN : new Color(0x64B5F6);
                dot = "<span style='color:" + hex(col) + "'>&#9679;</span> ";
            }
            String ln = book.lineName(c);
            String active = c.parent != null && c.parent.children.indexOf(c) == c.parent.activeIdx && c.parent.children.size() > 1
                    ? " <span style='color:#64b5f6'>[active]</span>" : "";
            setText("<html>" + dot + "<b>" + esc(c.ply.numberedSan()) + "</b>"
                    + (ln != null ? " <span style='color:#9e9e9e'>" + esc(ln) + "</span>" : "") + active + "</html>");
            setIcon(null);
            return this;
        }
    }

    private static String hex(Color c) { return String.format("#%06x", c.getRGB() & 0xFFFFFF); }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    // ================================================================ filter helpers

    private void updateFilterCounts() {
        int white = 0, black = 0;
        for (OpeningBook b : books) {
            if (b.userWhite) white++;
            else black++;
        }
        btnAll.setText("All (" + books.size() + ")");
        btnWhite.setText("White (" + white + ")");
        btnBlack.setText("Black (" + black + ")");
    }

    private boolean matchesFilter(OpeningBook b) {
        return switch (colorFilter) {
            case ALL -> true;
            case WHITE -> b.userWhite;
            case BLACK -> !b.userWhite;
        };
    }

    private void applyColorFilter(ColorFilter filter) {
        colorFilter = filter;
        List<OpeningBook> filtered = new ArrayList<>();
        for (OpeningBook b : books) {
            if (matchesFilter(b)) filtered.add(b);
        }
        updatingCombos = true;
        try {
            bookBox.removeAllItems();
            for (OpeningBook b : filtered) bookBox.addItem(b);
            if (book != null && filtered.contains(book)) {
                bookBox.setSelectedItem(book);
                return;
            }
        } finally {
            updatingCombos = false;
        }
        if (filtered.isEmpty()) {
            clearForEmptyFilter();
        } else {
            btnExplore.setEnabled(true);
            btnDrill.setEnabled(true);
            bookBox.setEnabled(true);
            selectBook(filtered.get(0));
        }
    }

    private void clearForEmptyFilter() {
        token++;
        if (statsTimer != null) statsTimer.stop();
        book = null;
        node = null;
        drillNode = null;
        path = List.of();
        bookBox.setEnabled(false);
        btnExplore.setEnabled(false);
        btnDrill.setEnabled(false);
        board.setInteractive(false);
        board.setArrows(List.of());
        board.setPosition(Position.fromFen(Position.START_FEN), null, null);
        exploreHeader.setText("No openings match this filter");
        explorePathLabel.setText(" ");
        noteArea.setText(" ");
        childModel.clear();
        statsLabel.setText(" ");
        drillHeader.setText("No openings match this filter");
        drillStatus.setText(" ");
        logModel.clear();
        drillNote.setText(" ");
        masteryLabel.setText(" ");
        statusLabel.setText("No openings found for the selected side.");
    }

    // ================================================================ branch / line helpers

    private void rebuildExploreLines() {
        updatingCombos = true;
        try {
            exploreLineBox.removeAllItems();
            List<MoveNode> leaves = book.leaves();
            exploreLineBox.addItem(new BranchItem(book.root, leaves, "Start position (" + leaves.size() + " lines)"));
            for (int i = 0; i < leaves.size(); i++) {
                MoveNode leaf = leaves.get(i);
                String name = book.lineName(leaf);
                String label = "Line " + (i + 1) + (name != null ? ": " + name : ": " + shortPath(leaf));
                exploreLineBox.addItem(new BranchItem(leaf, List.of(leaf), label));
            }
        } finally {
            updatingCombos = false;
        }
    }

    private void rebuildDrillBranches(MoveNode preferred) {
        updatingCombos = true;
        try {
            BranchItem prev = (BranchItem) drillBranchBox.getSelectedItem();
            MoveNode prevTarget = prev != null ? prev.target() : null;
            drillBranchBox.removeAllItems();
            List<BranchItem> items = new ArrayList<>();

            if (preferred != null && !preferred.isRoot()) {
                List<MoveNode> sub = leavesUnder(preferred);
                if (!sub.isEmpty()) {
                    String ln = book.lineNameBelow(preferred);
                    String lbl = "Explore branch: " + preferred.ply.numberedSan()
                            + (ln != null ? " - " + ln : "")
                            + " (" + sub.size() + (sub.size() == 1 ? " line)" : " lines)");
                    items.add(new BranchItem(preferred, sub, lbl));
                }
            }

            collectBranchNodes(book.root, items);

            List<MoveNode> leaves = book.leaves();
            for (int i = 0; i < leaves.size(); i++) {
                MoveNode leaf = leaves.get(i);
                String name = book.lineName(leaf);
                items.add(new BranchItem(leaf, List.of(leaf), "Line " + (i + 1) + (name != null ? ": " + name : ": " + shortPath(leaf))));
            }

            for (BranchItem it : items) drillBranchBox.addItem(it);
            if (!items.isEmpty()) {
                int sel = 0;
                if (preferred != null && !preferred.isRoot()) {
                    for (int i = 0; i < items.size(); i++) {
                        if (items.get(i).target() == preferred) { sel = i; break; }
                    }
                } else if (prevTarget != null) {
                    for (int i = 0; i < items.size(); i++) {
                        if (items.get(i).target() == prevTarget) { sel = i; break; }
                    }
                }
                drillBranchBox.setSelectedIndex(sel);
            }
            drillBranchBox.setEnabled(currentScope() == DrillScope.BRANCH && drillBranchBox.getItemCount() > 0);
        } finally {
            updatingCombos = false;
        }
    }

    private void collectBranchNodes(MoveNode n, List<BranchItem> out) {
        for (MoveNode c : n.children) {
            List<MoveNode> sub = leavesUnder(c);
            if (sub.size() > 1 && (c.children.size() > 1 || book.lineName(c) != null)) {
                String name = book.lineName(c);
                String lbl = "Branch: " + c.ply.numberedSan() + (name != null ? " (" + name + ")" : "") + " - " + sub.size() + " lines";
                out.add(new BranchItem(c, sub, lbl));
            }
            collectBranchNodes(c, out);
        }
    }

    private static List<MoveNode> leavesUnder(MoveNode n) {
        List<MoveNode> out = new ArrayList<>();
        collectLeaves(n, out);
        return out;
    }

    private static void collectLeaves(MoveNode n, List<MoveNode> out) {
        if (n.children.isEmpty()) {
            out.add(n);
            return;
        }
        for (MoveNode c : n.children) collectLeaves(c, out);
    }

    private static String shortPath(MoveNode n) {
        List<MoveNode> p = OpeningBook.pathTo(n);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < p.size(); i++) {
            if (i > 1) sb.append(' ');
            sb.append(p.get(i).ply.numberedSan());
        }
        return sb.length() == 0 ? "Start" : sb.toString();
    }

    private void jumpToExploreLine(BranchItem item) {
        MoveNode target = item.target();
        if (target.isRoot()) {
            showNode(book.root);
            return;
        }
        List<MoveNode> linePath = OpeningBook.pathTo(target);
        for (int i = 0; i + 1 < linePath.size(); i++) {
            MoveNode parent = linePath.get(i);
            MoveNode child = linePath.get(i + 1);
            int idx = parent.children.indexOf(child);
            if (idx >= 0) parent.activeIdx = idx;
        }
        MoveNode landing = linePath.get(linePath.size() - 1);
        for (int i = 1; i < linePath.size(); i++) {
            MoveNode cur = linePath.get(i);
            if (cur.parent.children.size() > 1) {
                landing = cur;
                break;
            }
        }
        if (landing == linePath.get(linePath.size() - 1) && linePath.size() > 1) {
            landing = linePath.get(1);
        }
        showNode(landing);
    }

    // ================================================================ selection / modes

    private void selectBook(OpeningBook b) {
        book = b;
        node = b.root;
        lastLeaf = null;
        drillCursor = 0;
        board.setFlipped(!b.userWhite);
        updatingCombos = true;
        try {
            if (bookBox.getSelectedItem() != b) bookBox.setSelectedItem(b);
        } finally {
            updatingCombos = false;
        }
        rebuildExploreLines();
        rebuildDrillBranches(null);
        if (mode == Mode.DRILL) startDrill(true);
        else showNode(b.root);
    }

    private void setMode(Mode m) {
        if (book == null) return;
        mode = m;
        token++;
        if (statsTimer != null) statsTimer.stop();
        cards.show(cardPanel, m == Mode.EXPLORE ? "explore" : "drill");
        if (m == Mode.EXPLORE) showNode(node != null ? node : book.root);
        else {
            rebuildDrillBranches(node);
            drillCursor = 0;
            startDrill(true);
        }
    }

    /** Called by MainFrame when the tab becomes visible. */
    void onShown() {
        if (book == null) return;
        if (mode == Mode.EXPLORE) showNode(node != null ? node : book.root);
    }

    /** 0 = back, 1 = forward along the active branch, 2/3 = previous/next sibling. Explore mode only. */
    void navigate(int kind) {
        if (book == null || mode != Mode.EXPLORE || node == null) return;
        MoveNode n = node;
        switch (kind) {
            case 0 -> { if (n.parent != null) showNode(n.parent); }
            case 1 -> { if (!n.children.isEmpty()) showNode(n.children.get(Math.min(n.activeIdx, n.children.size() - 1))); }
            default -> {
                MoveNode p = n.parent;
                if (p == null || p.children.size() < 2) return;
                int d = kind == 2 ? -1 : 1;
                showNode(p.children.get((p.children.indexOf(n) + d + p.children.size()) % p.children.size()));
            }
        }
    }

    // ================================================================ explore

    private void showNode(MoveNode n) {
        node = n;
        token++;
        if (n.parent != null) n.parent.activeIdx = n.parent.children.indexOf(n);
        board.setPosition(n.pos, n.move, null);
        board.setInteractive(true);
        List<BoardPanel.Arrow> arrows = new ArrayList<>();
        for (int i = 0; i < n.children.size(); i++) {
            Move m = n.children.get(i).move;
            arrows.add(new BoardPanel.Arrow(m.from, m.to, Math.min(i + 1, 3)));
        }
        board.setArrows(arrows);

        String branchTag = "";
        if (n.parent != null && n.parent.children.size() > 1) {
            int bi = n.parent.children.indexOf(n) + 1;
            branchTag = " <span style='color:#64b5f6'>(branch " + bi + "/" + n.parent.children.size() + ")</span>";
        }
        String ln = book.lineNameBelow(n);
        exploreHeader.setText("<html>" + (n.isRoot() ? "<b>" + esc(book.name) + "</b>" : esc(n.ply.numberedSan()))
                + (ln != null && !n.isRoot() ? " <span style='color:#9e9e9e'>- " + esc(ln) + "</span>" : "") + branchTag + "</html>");
        explorePathLabel.setText("<html><div style='width:340px;color:#9e9e9e'>"
                + (n.isRoot() ? "Start position" : "Path: " + esc(shortPath(n))) + "</div></html>");

        String note = book.note(n);
        noteArea.setText(n.isRoot() ? book.intro : note != null ? note : "No note for this move.");
        noteArea.setCaretPosition(0);
        childModel.clear();
        for (MoveNode c : n.children) childModel.addElement(c);

        btnBack.setEnabled(n.parent != null);
        btnForward.setEnabled(!n.children.isEmpty());
        btnStart.setEnabled(!n.isRoot());

        statusLabel.setText(n.children.isEmpty() ? "End of the prepared line. Use Back or the arrow keys, or pick another line."
                : "Left/Right: step, Up/Down: switch branch. Click a move or play it on the board.");
        loadStats(n);
    }

    private void loadStats(MoveNode n) {
        if (statsTimer != null) statsTimer.stop();
        final int tk = token;
        OpeningExplorerClient ex = ctx.explorer();
        OpeningInfo cached = ex.peek(n.fenAfter);
        if (cached != null) { renderStats(cached); return; }
        statsLabel.setText("<html><span style='color:#9e9e9e'>Looking up...</span></html>");
        statsTimer = new javax.swing.Timer(250, e -> {
            if (tk != token) return;
            ex.fetchAsync(n.fenAfter, () -> tk == token,
                    info -> SwingUtilities.invokeLater(() -> { if (tk == token) renderStats(info); }),
                    err -> SwingUtilities.invokeLater(() -> {
                        if (tk == token) statsLabel.setText("<html><span style='color:#9e9e9e'>" + esc(err) + "</span></html>");
                    }));
        });
        statsTimer.setRepeats(false);
        statsTimer.start();
    }

    private void renderStats(OpeningInfo info) {
        StringBuilder s = new StringBuilder("<html>");
        if (info.named()) s.append("<b>").append(esc(info.label())).append("</b><br>");
        if (info.moves.isEmpty()) s.append("<span style='color:#9e9e9e'>No games in the database for this position.</span>");
        else for (OpeningInfo.DbMove m : info.top(3)) s.append("<span style='font-family:monospace'>").append(esc(OpeningInfo.statLine(m))).append("</span><br>");
        statsLabel.setText(s.append("</html>").toString());
    }

    private void onBoardMove(Move m) {
        if (book == null) return;
        if (mode == Mode.EXPLORE) {
            MoveNode c = node.findChild(m);
            if (c != null) showNode(c);
            else {
                board.setPosition(node.pos, node.move, null);
                statusLabel.setText(node.pos.san(m) + " is not in the repertoire here - the arrows show the book moves.");
            }
        } else onDrillMove(m);
    }

    // ================================================================ drill

    private DrillScope currentScope() {
        return drillScopeBox.getSelectedIndex() == 1 ? DrillScope.BRANCH : DrillScope.WHOLE;
    }

    private List<MoveNode> currentScopeLeaves() {
        if (currentScope() == DrillScope.BRANCH && drillBranchBox.getSelectedItem() instanceof BranchItem item && !item.leaves().isEmpty()) {
            return item.leaves();
        }
        return book.leaves();
    }

    private void startDrill(boolean first) {
        if (book == null) return;
        token++;
        MoveNode leaf = pickLeaf(first);
        if (leaf == null) return;
        lastLeaf = leaf;
        path = OpeningBook.pathTo(leaf);
        beginLine();
    }

    private void restartLine() {
        if (path.isEmpty()) return;
        token++;
        beginLine();
    }

    private void beginLine() {
        drillNode = book.root;
        mistakes.clear();
        lineDone = false;
        locked = false;
        wrongHere = 0;
        logModel.clear();
        drillNote.setText("");
        board.setArrows(List.of());
        board.setFlipped(!book.userWhite);
        board.setPosition(drillNode.pos, null, null);
        MoveNode leaf = path.get(path.size() - 1);
        String name = book.lineName(leaf);
        List<MoveNode> scope = currentScopeLeaves();
        int idx = scope.indexOf(leaf);
        if (idx < 0) idx = 0;
        String scopeTag = currentScope() == DrillScope.WHOLE ? "Whole Opening" : "Selected Branch";
        drillHeader.setText("<html>Line " + (idx + 1) + " of " + Math.max(1, scope.size())
                + " <span style='color:#9e9e9e'>(" + scopeTag + ")</span>"
                + (name != null ? " - " + esc(name) : "") + "</html>");
        updateMastery();
        btnNextLine.setEnabled(true);
        advance();
    }

    private boolean isLineMastered(MoveNode leaf) {
        boolean hasUserMove = false;
        for (MoveNode n : OpeningBook.pathTo(leaf)) {
            if (!book.isUserMove(n)) continue;
            hasUserMove = true;
            RepertoireProgress.Stat st = progress.get(book.id, OpeningBook.pathKey(n));
            if (st == null || !st.mastered()) return false;
        }
        return hasUserMove;
    }

    /** Deterministic ordered progression through the active scope, preferring unmastered lines in tree order. */
    private MoveNode pickLeaf(boolean first) {
        List<MoveNode> scope = currentScopeLeaves();
        if (scope.isEmpty()) return null;
        if (scope.size() == 1) {
            drillCursor = 0;
            return scope.get(0);
        }
        int n = scope.size();
        int start = first ? 0 : (drillCursor + 1) % n;
        for (int pass = 0; pass < 2; pass++) {
            boolean needUnmastered = (pass == 0);
            for (int k = 0; k < n; k++) {
                int idx = (start + k) % n;
                MoveNode candidate = scope.get(idx);
                if (!first && candidate == lastLeaf) continue;
                if (!needUnmastered || !isLineMastered(candidate)) {
                    drillCursor = idx;
                    return candidate;
                }
            }
        }
        drillCursor = start;
        return scope.get(start);
    }

    /** Plays the opponent's moves automatically; stops when it is the trained side's turn or the line is finished. */
    private void advance() {
        if (drillNode.children.isEmpty()) { finishLine(); return; }
        if (drillNode.pos.white == book.userWhite) {
            locked = false;
            board.setInteractive(true);
            drillStatus.setForeground(UIManager.getColor("Label.foreground"));
            drillStatus.setText("Your move (" + (book.userWhite ? "White" : "Black") + ")");
            statusLabel.setText("Play the book move on the board.");
            return;
        }
        locked = true;
        board.setInteractive(false);
        drillStatus.setForeground(DIM);
        drillStatus.setText("Opponent is playing...");
        final int tk = token;
        final MoveNode cur = drillNode;
        javax.swing.Timer t = new javax.swing.Timer(550, e -> {
            if (tk != token || drillNode != cur) return;
            int i = path.indexOf(cur);
            MoveNode next = i >= 0 && i + 1 < path.size() ? path.get(i + 1) : cur.children.get(0);
            logModel.addElement("<html><span style='color:#9e9e9e'>" + esc(next.ply.numberedSan()) + "</span></html>");
            drillNode = next;
            board.setPosition(next.pos, next.move, null);
            scrollLog();
            advance();
        });
        t.setRepeats(false);
        t.start();
    }

    private void onDrillMove(Move m) {
        if (lineDone || locked || drillNode == null) return;
        int i = path.indexOf(drillNode);
        MoveNode expected = i >= 0 && i + 1 < path.size() ? path.get(i + 1) : null;
        if (expected == null) return;
        MoveNode child = drillNode.findChild(m);
        board.setPosition(drillNode.pos, drillNode.move, null);          // snap back unless accepted below
        if (child == null) {
            wrongHere++;
            if (!mistakes.contains(expected)) {
                mistakes.add(expected);
                progress.recordBad(book.id, OpeningBook.pathKey(expected));
                saveProgress();
                updateMastery();
            }
            logModel.addElement("<html><span style='color:#ef5350'>&#10007; " + esc(drillNode.pos.san(m)) + "</span> <span style='color:#9e9e9e'>- not in your repertoire</span></html>");
            scrollLog();
            drillStatus.setForeground(BAD);
            drillStatus.setText("Wrong - try again");
            if (wrongHere >= 2) revealAnswer(expected);
            return;
        }
        if (child != expected) {                           // another prepared branch: follow it instead
            path = OpeningBook.pathTo(firstLeafUnder(child));
            expected = child;
        }
        if (!mistakes.contains(expected)) {
            progress.recordOk(book.id, OpeningBook.pathKey(expected));
            saveProgress();
            updateMastery();
        }
        logModel.addElement("<html><span style='color:#66bb6a'>&#10003; " + esc(child.ply.numberedSan()) + "</span></html>");
        scrollLog();
        String note = book.note(child);
        drillNote.setText(note == null ? "" : note);
        drillNote.setCaretPosition(0);
        board.setArrows(List.of());
        wrongHere = 0;
        drillNode = child;
        board.setPosition(child.pos, child.move, null);
        advance();
    }

    private MoveNode firstLeafUnder(MoveNode n) {
        MoveNode c = n;
        while (!c.children.isEmpty()) c = c.children.get(0);
        return c;
    }

    private void showAnswer() {
        if (lineDone || locked || drillNode == null) return;
        int i = path.indexOf(drillNode);
        if (i < 0 || i + 1 >= path.size()) return;
        MoveNode expected = path.get(i + 1);
        if (!mistakes.contains(expected)) {
            mistakes.add(expected);                        // looking counts as a mistake
            progress.recordBad(book.id, OpeningBook.pathKey(expected));
            saveProgress();
            updateMastery();
        }
        revealAnswer(expected);
    }

    private void revealAnswer(MoveNode expected) {
        Move m = expected.move;
        board.setArrows(List.of(new BoardPanel.Arrow(m.from, m.to, 1)));
        logModel.addElement("<html><span style='color:#ffb74d'>Book move: " + esc(expected.ply.numberedSan()) + "</span></html>");
        scrollLog();
    }

    private void finishLine() {
        lineDone = true;
        locked = false;
        board.setInteractive(false);
        board.setArrows(List.of());
        MoveNode leaf = path.get(path.size() - 1);
        int n = mistakes.size();
        drillStatus.setForeground(n == 0 ? OK : WARN);
        drillStatus.setText(n == 0 ? "Line complete - clean!" : "Line complete - " + n + " mistake" + (n == 1 ? "" : "s"));
        String note = book.note(leaf);
        if (note != null && drillNote.getText().isBlank()) drillNote.setText(note);
        statusLabel.setText("Press \"Next line\" for the next line in order, or \"Restart line\" to repeat this one.");
        updateMastery();
    }

    private void updateMastery() {
        Set<String> seen = new HashSet<>();
        for (MoveNode leaf : currentScopeLeaves()) {
            for (MoveNode n : OpeningBook.pathTo(leaf)) {
                if (book.isUserMove(n)) seen.add(OpeningBook.pathKey(n));
            }
        }
        int total = 0, mastered = 0;
        for (String key : seen) {
            total++;
            RepertoireProgress.Stat st = progress.get(book.id, key);
            if (st != null && st.mastered()) mastered++;
        }
        String label = currentScope() == DrillScope.WHOLE ? "your moves" : "moves in branch";
        masteryLabel.setText("<html>Mastered <b>" + mastered + "</b> of <b>" + total + "</b> " + label
                + " (" + RepertoireProgress.MASTERED_STREAK + " in a row)</html>");
    }

    private void scrollLog() { logList.ensureIndexIsVisible(logModel.size() - 1); }

    private void saveProgress() {
        try {
            progress.save();
        } catch (IOException e) {
            statusLabel.setText("Could not save repertoire_progress.json: " + e.getMessage());
        }
    }
}