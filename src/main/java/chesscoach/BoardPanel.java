package chesscoach;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;

/** Interactive board: click-to-move, drag-and-drop, highlights, coordinates, move-quality badge, and Edit Position mode. */
final class BoardPanel extends JPanel {
    interface Handler { void onMove(Move m); }
    interface EditHandler { void onBoardEdited(Position newPos); }

    /** A candidate-move arrow; rank 1..3 (Stockfish MultiPV order). */
    record Arrow(int from, int to, int rank) { }

    static final int TOOL_MOVE = 0;
    static final int TOOL_REMOVE = 99;

    private static final Color[] ARROW_COLORS = {
            new Color(67, 160, 71, 190),     // #1 green
            new Color(30, 136, 229, 180),    // #2 blue
            new Color(255, 179, 0, 180)      // #3 amber
    };
    private List<Arrow> arrows = List.of();

    private static final Color LIGHT = new Color(0xEBECD0), DARK = new Color(0x779556);
    private static final Color SIM_COLOR = new Color(0xFF9800);
    private static final Color EDIT_COLOR = new Color(0x42A5F5);

    private Position pos = Position.fromFen(Position.START_FEN);
    private Move last;
    private MoveClass badge;
    private boolean flipped, interactive, sim, editMode, dragSameWasSelected;
    private int editTool = TOOL_MOVE;
    private int selected = -1, dragFrom = -1;
    private Point dragPt;
    private Handler handler;
    private EditHandler editHandler;
    private int sq = 60, ox, oy;

    BoardPanel() {
        setBackground(new Color(0x262421));
        setPreferredSize(new Dimension(640, 640));
        setMinimumSize(new Dimension(360, 360));
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { onPress(e); }
            @Override public void mouseDragged(MouseEvent e) {
                if (dragFrom >= 0) { dragPt = e.getPoint(); repaint(); }
            }
            @Override public void mouseReleased(MouseEvent e) { onRelease(e); }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
    }

    void setHandler(Handler h) { handler = h; }

    void setEditHandler(EditHandler h) { editHandler = h; }

    void setArrows(List<Arrow> a) {
        arrows = a == null ? List.of() : a;
        repaint();
    }

    void setInteractive(boolean b) {
        interactive = b;
        if (!b && !editMode) { selected = -1; dragFrom = -1; dragPt = null; }
        repaint();
    }

    void setSimMode(boolean s) {
        sim = s;
        selected = -1;
        repaint();
    }

    void setEditMode(boolean e) {
        editMode = e;
        selected = -1;
        dragFrom = -1;
        dragPt = null;
        dragSameWasSelected = false;
        if (e) {
            arrows = List.of();
            last = null;
            badge = null;
        }
        repaint();
    }

    void setEditTool(int tool) {
        editTool = tool;
        selected = -1;
        dragFrom = -1;
        dragPt = null;
        dragSameWasSelected = false;
        repaint();
    }

    boolean isFlipped() { return flipped; }

    void setFlipped(boolean f) {
        flipped = f;
        repaint();
    }

    void setPosition(Position p, Move lastMove, MoveClass cls) {
        pos = p;
        last = lastMove;
        badge = cls;
        selected = -1;
        dragFrom = -1;
        dragPt = null;
        dragSameWasSelected = false;
        repaint();
    }

    // ---------------------------------------------------------------- geometry

    private void geom() {
        int size = Math.min(getWidth(), getHeight()) - 16;
        sq = Math.max(8, size / 8);
        int bs = sq * 8;
        ox = (getWidth() - bs) / 2;
        oy = (getHeight() - bs) / 2;
    }

    private int squareAt(int px, int py) {
        geom();
        if (px < ox || py < oy) return -1;
        int c = (px - ox) / sq, r = (py - oy) / sq;
        if (c < 0 || c > 7 || r < 0 || r > 7) return -1;
        if (flipped) { c = 7 - c; r = 7 - r; }
        return r * 8 + c;
    }

    private int sx(int s) {
        int c = s % 8;
        return ox + (flipped ? 7 - c : c) * sq;
    }

    private int sy(int s) {
        int r = s / 8;
        return oy + (flipped ? 7 - r : r) * sq;
    }

    // ---------------------------------------------------------------- input

    private boolean ownPiece(int s) {
        return pos.b[s] * (pos.white ? 1 : -1) > 0;
    }

    private void onPress(MouseEvent e) {
        if (editMode) {
            onEditPress(e);
            return;
        }
        if (!interactive || sim || e.getButton() != MouseEvent.BUTTON1) return;
        int s = squareAt(e.getX(), e.getY());
        if (s < 0) { selected = -1; repaint(); return; }
        if (selected >= 0 && s != selected && tryMove(selected, s)) return;
        if (ownPiece(s)) { selected = s; dragFrom = s; dragPt = e.getPoint(); }
        else selected = -1;
        repaint();
    }

    private void onRelease(MouseEvent e) {
        if (editMode) {
            onEditRelease(e);
            return;
        }
        if (dragFrom < 0) return;
        int from = dragFrom;
        dragFrom = -1;
        dragPt = null;
        int s = squareAt(e.getX(), e.getY());
        if (s >= 0 && s != from) tryMove(from, s);
        repaint();
    }

    private void onEditPress(MouseEvent e) {
        int s = squareAt(e.getX(), e.getY());
        if (s < 0) {
            selected = -1;
            repaint();
            return;
        }
        if (SwingUtilities.isRightMouseButton(e)) {
            selected = -1;
            dragFrom = -1;
            dragPt = null;
            dragSameWasSelected = false;
            if (pos.b[s] != 0) {
                Position next = pos.copy();
                next.b[s] = 0;
                pos = next;
                if (editHandler != null) editHandler.onBoardEdited(next);
            }
            repaint();
            return;
        }
        if (e.getButton() != MouseEvent.BUTTON1) return;

        if (editTool == TOOL_REMOVE) {
            selected = -1;
            if (pos.b[s] != 0) {
                Position next = pos.copy();
                next.b[s] = 0;
                pos = next;
                if (editHandler != null) editHandler.onBoardEdited(next);
            }
            repaint();
            return;
        }

        if (editTool == TOOL_MOVE) {
            if (selected >= 0 && selected != s) {
                Position next = pos.copy();
                next.b[s] = next.b[selected];
                next.b[selected] = 0;
                pos = next;
                selected = -1;
                dragFrom = -1;
                dragPt = null;
                dragSameWasSelected = false;
                if (editHandler != null) editHandler.onBoardEdited(next);
                repaint();
                return;
            }
            if (pos.b[s] != 0) {
                dragSameWasSelected = (selected == s);
                selected = s;
                dragFrom = s;
                dragPt = e.getPoint();
            } else {
                selected = -1;
            }
            repaint();
            return;
        }

        selected = -1;
        if (pos.b[s] != editTool) {
            Position next = pos.copy();
            next.b[s] = editTool;
            pos = next;
            if (editHandler != null) editHandler.onBoardEdited(next);
        }
        dragFrom = s;
        dragPt = e.getPoint();
        repaint();
    }

    private void onEditRelease(MouseEvent e) {
        if (dragFrom < 0) return;
        int from = dragFrom;
        dragFrom = -1;
        dragPt = null;
        int s = squareAt(e.getX(), e.getY());
        if (s >= 0 && s != from) {
            Position next = pos.copy();
            next.b[s] = next.b[from];
            next.b[from] = 0;
            pos = next;
            selected = -1;
            if (editHandler != null) editHandler.onBoardEdited(next);
        } else if (editTool == TOOL_MOVE && s == from && dragSameWasSelected) {
            selected = -1;
        }
        dragSameWasSelected = false;
        repaint();
    }

    private boolean tryMove(int from, int to) {
        List<Move> cands = new ArrayList<>();
        for (Move m : pos.legalMoves()) if (m.from == from && m.to == to) cands.add(m);
        if (cands.isEmpty()) return false;
        Move chosen = cands.get(0);
        if (cands.size() > 1) {
            String[] opts = {"Queen", "Rook", "Bishop", "Knight"};
            int[] types = {Position.Q, Position.R, Position.B, Position.N};
            int ch = JOptionPane.showOptionDialog(this, "Promote pawn to:", "Promotion", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, opts, opts[0]);
            int type = ch < 0 ? Position.Q : types[ch];
            for (Move m : cands) if (m.promo == type) chosen = m;
        }
        selected = -1;
        dragFrom = -1;
        dragPt = null;
        repaint();
        if (handler != null) handler.onMove(chosen);
        return true;
    }

    // ---------------------------------------------------------------- painting

    @Override protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        geom();
        int bs = sq * 8;

        if (editMode) {
            g.setColor(EDIT_COLOR);
            g.fillRect(ox - 6, oy - 6, bs + 12, bs + 12);
        } else if (sim) {
            g.setColor(SIM_COLOR);
            g.fillRect(ox - 6, oy - 6, bs + 12, bs + 12);
        }

        Font coordFont = getFont().deriveFont(Font.BOLD, Math.max(9f, sq * 0.2f));
        g.setFont(coordFont);
        FontMetrics fm = g.getFontMetrics();
        int checkKing = (!editMode && pos.inCheck(pos.white)) ? pos.kingSquare(pos.white) : -1;

        for (int s = 0; s < 64; s++) {
            int r = s / 8, c = s % 8, x = sx(s), y = sy(s);
            boolean light = (r + c) % 2 == 0;
            g.setColor(light ? LIGHT : DARK);
            g.fillRect(x, y, sq, sq);
            if (!editMode && last != null && (s == last.from || s == last.to)) {
                g.setColor(sim ? new Color(255, 152, 0, 110) : new Color(255, 235, 59, 105));
                g.fillRect(x, y, sq, sq);
            }
            if (s == selected) {
                g.setColor(new Color(20, 160, 255, 110));
                g.fillRect(x, y, sq, sq);
            }
            if (s == checkKing) {
                g.setPaint(new RadialGradientPaint(x + sq / 2f, y + sq / 2f, sq * 0.6f, new float[]{0f, 0.7f, 1f},
                        new Color[]{new Color(255, 0, 0, 200), new Color(230, 40, 40, 90), new Color(230, 40, 40, 0)}));
                g.fillRect(x, y, sq, sq);
            }
            g.setColor(light ? DARK : LIGHT);
            int dc = flipped ? 7 - c : c, dr = flipped ? 7 - r : r;
            if (dc == 0) g.drawString(String.valueOf(8 - r), x + 3, y + fm.getAscent() + 1);
            if (dr == 7) {
                String f = String.valueOf((char) ('a' + c));
                g.drawString(f, x + sq - fm.stringWidth(f) - 3, y + sq - 4);
            }
        }

        double pad = sq * 0.04;
        for (int s = 0; s < 64; s++) {
            int v = pos.b[s];
            if (v == 0 || (s == dragFrom && dragPt != null)) continue;
            PiecePainter.draw(g, v, sx(s) + pad, sy(s) + pad, sq - 2 * pad);
        }

        // Stockfish candidate arrows (draw #3 first so #1 ends up on top)
        if (!editMode) {
            for (int i = arrows.size() - 1; i >= 0; i--) drawArrow(g, arrows.get(i));
        }

        // legal-move hints
        if (!editMode && selected >= 0 && interactive && !sim) {
            for (Move m : pos.legalMoves()) {
                if (m.from != selected) continue;
                int cx = sx(m.to) + sq / 2, cy = sy(m.to) + sq / 2;
                boolean occupied = pos.b[m.to] != 0 || (Math.abs(pos.b[m.from]) == Position.P && m.from % 8 != m.to % 8);
                if (occupied) {
                    g.setColor(new Color(0, 0, 0, 55));
                    g.setStroke(new BasicStroke(sq * 0.09f));
                    double rr = sq * 0.44;
                    g.draw(new Ellipse2D.Double(cx - rr, cy - rr, 2 * rr, 2 * rr));
                } else {
                    g.setColor(new Color(0, 0, 0, 50));
                    double rr = sq * 0.15;
                    g.fill(new Ellipse2D.Double(cx - rr, cy - rr, 2 * rr, 2 * rr));
                }
            }
            g.setStroke(new BasicStroke(1f));
        }

        // badge on destination square of the shown move
        if (!editMode && badge != null && last != null) {
            double r = sq * 0.21;
            BadgePainter.paint(g, sx(last.to) + sq - r * 0.85, sy(last.to) + r * 0.85, r, badge);
        }

        // dragged piece
        if (dragFrom >= 0 && dragPt != null && pos.b[dragFrom] != 0) {
            double size = sq * 1.05;
            PiecePainter.draw(g, pos.b[dragFrom], dragPt.x - size / 2, dragPt.y - size / 2, size);
        }
        g.dispose();
    }

    private void drawArrow(Graphics2D g, Arrow a) {
        double x1 = sx(a.from()) + sq / 2.0, y1 = sy(a.from()) + sq / 2.0;
        double x2 = sx(a.to()) + sq / 2.0, y2 = sy(a.to()) + sq / 2.0;
        double dx = x2 - x1, dy = y2 - y1, len = Math.hypot(dx, dy);
        if (len < 1) return;
        double ux = dx / len, uy = dy / len, nx = -uy, ny = ux;
        double head = Math.min(sq * 0.38, len * 0.7), halfHead = sq * 0.21;
        double halfShaft = sq * (a.rank() == 1 ? 0.075 : 0.06);
        double sx0 = x1 + ux * sq * 0.14, sy0 = y1 + uy * sq * 0.14;     // start slightly off the centre
        double bx = x2 - ux * head, by = y2 - uy * head;                  // arrowhead base
        Path2D.Double p = new Path2D.Double();
        p.moveTo(sx0 + nx * halfShaft, sy0 + ny * halfShaft);
        p.lineTo(bx + nx * halfShaft, by + ny * halfShaft);
        p.lineTo(bx + nx * halfHead, by + ny * halfHead);
        p.lineTo(x2, y2);
        p.lineTo(bx - nx * halfHead, by - ny * halfHead);
        p.lineTo(bx - nx * halfShaft, by - ny * halfShaft);
        p.lineTo(sx0 - nx * halfShaft, sy0 - ny * halfShaft);
        p.closePath();
        g.setColor(ARROW_COLORS[Math.max(0, Math.min(2, a.rank() - 1))]);
        g.fill(p);
    }
}