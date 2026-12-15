package chesscoach;

import java.awt.*;
import java.awt.geom.*;

/** Crisp circular move-quality badges drawn as vectors (no emoji fonts needed). */
final class BadgePainter {
    static void paint(Graphics2D g, double cx, double cy, double r, MoveClass c) {
        Object oldAa = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        Stroke oldStroke = g.getStroke();
        Font oldFont = g.getFont();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g.setColor(new Color(0, 0, 0, 70));
        g.fill(new Ellipse2D.Double(cx - r + r * 0.08, cy - r + r * 0.14, 2 * r, 2 * r));
        g.setColor(c.color);
        g.fill(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
        g.setColor(new Color(255, 255, 255, 120));
        g.setStroke(new BasicStroke((float) Math.max(1, r * 0.08)));
        g.draw(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));

        g.setColor(Color.WHITE);
        switch (c) {
            case BRILLIANT: text(g, cx, cy, r, "!!", 1.0); break;
            case GREAT: text(g, cx, cy, r, "!", 1.25); break;
            case INACCURACY: text(g, cx, cy, r, "?!", 1.0); break;
            case MISTAKE: text(g, cx, cy, r, "?", 1.25); break;
            case BLUNDER: text(g, cx, cy, r, "??", 1.0); break;
            case BEST: star(g, cx, cy, r); break;
            case EXCELLENT: thumb(g, cx, cy, r); break;
            case GOOD: {
                g.setStroke(new BasicStroke((float) (r * 0.3), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                Path2D p = new Path2D.Double();
                p.moveTo(cx - r * 0.45, cy + r * 0.02);
                p.lineTo(cx - r * 0.12, cy + r * 0.36);
                p.lineTo(cx + r * 0.48, cy - r * 0.34);
                g.draw(p);
                break;
            }
            case BOOK: book(g, cx, cy, r); break;
            case MISS: {
                g.setStroke(new BasicStroke((float) (r * 0.3), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                double d = r * 0.38;
                g.draw(new Line2D.Double(cx - d, cy - d, cx + d, cy + d));
                g.draw(new Line2D.Double(cx - d, cy + d, cx + d, cy - d));
                break;
            }
            default:
        }
        g.setStroke(oldStroke);
        g.setFont(oldFont);
        if (oldAa != null) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAa);
    }

    private static void text(Graphics2D g, double cx, double cy, double r, String s, double scale) {
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(6, (int) Math.round(r * 1.15 * scale))));
        FontMetrics fm = g.getFontMetrics();
        float x = (float) (cx - fm.stringWidth(s) / 2.0);
        float y = (float) (cy + (fm.getAscent() - fm.getDescent()) / 2.0);
        g.drawString(s, x, y);
    }

    private static void star(Graphics2D g, double cx, double cy, double r) {
        Path2D p = new Path2D.Double();
        for (int i = 0; i < 10; i++) {
            double ang = -Math.PI / 2 + i * Math.PI / 5;
            double rad = (i % 2 == 0) ? r * 0.64 : r * 0.27;
            double x = cx + Math.cos(ang) * rad, y = cy + Math.sin(ang) * rad + r * 0.04;
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.closePath();
        g.fill(p);
    }

    private static void thumb(Graphics2D g, double cx, double cy, double r) {
        AffineTransform old = g.getTransform();
        g.translate(cx - r * 0.55, cy - r * 0.55);
        g.scale(r * 1.1 / 100.0, r * 1.1 / 100.0);
        g.fill(new RoundRectangle2D.Double(8, 44, 18, 44, 6, 6));
        Path2D p = new Path2D.Double();
        p.moveTo(32, 46); p.lineTo(46, 30); p.lineTo(50, 12); p.lineTo(62, 12); p.lineTo(64, 28);
        p.lineTo(60, 44); p.lineTo(90, 44); p.lineTo(94, 52); p.lineTo(90, 62); p.lineTo(93, 70);
        p.lineTo(88, 80); p.lineTo(88, 88); p.lineTo(32, 88); p.closePath();
        g.fill(p);
        g.setTransform(old);
    }

    private static void book(Graphics2D g, double cx, double cy, double r) {
        AffineTransform old = g.getTransform();
        g.translate(cx - r * 0.6, cy - r * 0.55);
        g.scale(r * 1.2 / 100.0, r * 1.1 / 100.0);
        Path2D left = new Path2D.Double();
        left.moveTo(4, 14); left.lineTo(46, 24); left.lineTo(46, 92); left.lineTo(4, 82); left.closePath();
        Path2D right = new Path2D.Double();
        right.moveTo(96, 14); right.lineTo(54, 24); right.lineTo(54, 92); right.lineTo(96, 82); right.closePath();
        g.fill(left);
        g.fill(right);
        g.setTransform(old);
    }
}
