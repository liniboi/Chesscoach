package chesscoach;

import javax.swing.JComponent;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.Locale;

/** Vertical evaluation bar with smooth animation. */
final class EvalBar extends JComponent {
    private double shown = 0.5, target = 0.5;
    private String label = "0.0";
    private boolean flipped;
    private final javax.swing.Timer timer = new javax.swing.Timer(16, e -> tick());

    EvalBar() {
        setPreferredSize(new Dimension(30, 100));
        setMinimumSize(new Dimension(30, 50));
    }

    void setFlipped(boolean f) {
        flipped = f;
        repaint();
    }

    /** White-perspective score in centipawn-like units (mates = +/-(10000 - n)). */
    void setEval(int whiteScore) {
        if (Math.abs(whiteScore) >= 9000) {
            target = whiteScore > 0 ? 1.0 : 0.0;
            label = "M" + (10000 - Math.abs(whiteScore));
        } else {
            double cp = Math.max(-1500, Math.min(1500, whiteScore));
            target = 1.0 / (1.0 + Math.exp(-0.0036 * cp));
            label = String.format(Locale.ROOT, "%.1f", Math.abs(whiteScore) / 100.0);
        }
        if (!timer.isRunning()) timer.start();
        repaint();
    }

    private void tick() {
        double d = target - shown;
        if (Math.abs(d) < 0.002) {
            shown = target;
            timer.stop();
        } else shown += d * 0.2;
        repaint();
    }

    @Override protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        RoundRectangle2D clip = new RoundRectangle2D.Double(0, 0, w, h, 8, 8);
        g.setClip(clip);
        g.setColor(new Color(0x3A3835));
        g.fillRect(0, 0, w, h);
        int wh = (int) Math.round(h * shown);
        g.setColor(new Color(0xF2F2EC));
        if (flipped) g.fillRect(0, 0, w, wh);
        else g.fillRect(0, h - wh, w, wh);

        g.setFont(getFont().deriveFont(Font.BOLD, 11f));
        FontMetrics fm = g.getFontMetrics();
        boolean whiteAhead = shown >= 0.5;
        boolean atBottom = whiteAhead != flipped;      // winner's side
        g.setColor(whiteAhead ? new Color(0x333333) : new Color(0xEEEEEE));
        int x = (w - fm.stringWidth(label)) / 2;
        int y = atBottom ? h - 6 : fm.getAscent() + 4;
        g.drawString(label, x, y);
        g.dispose();
    }
}
