package chesscoach;

import java.awt.*;
import java.awt.geom.*;

/** Resolution-independent vector chess pieces drawn with Java2D paths. */
final class PiecePainter {
    private static final Area[] SHAPES = new Area[7];

    static {
        for (int t = 1; t <= 6; t++) SHAPES[t] = build(t);
    }

    private static Path2D poly(double... c) {
        Path2D p = new Path2D.Double();
        p.moveTo(c[0], c[1]);
        for (int i = 2; i < c.length; i += 2) p.lineTo(c[i], c[i + 1]);
        p.closePath();
        return p;
    }

    private static Area build(int t) {
        Area a = new Area();
        Area base = new Area(new RoundRectangle2D.Double(22, 78, 56, 11, 7, 7));
        switch (t) {
            case Position.P: {
                a.add(new Area(new Ellipse2D.Double(38, 17, 24, 24)));
                Path2D body = new Path2D.Double();
                body.moveTo(42, 40);
                body.lineTo(58, 40);
                body.curveTo(59, 56, 69, 66, 72, 79);
                body.lineTo(28, 79);
                body.curveTo(31, 66, 41, 56, 42, 40);
                body.closePath();
                a.add(new Area(body));
                a.add(new Area(new RoundRectangle2D.Double(35, 38, 30, 8, 5, 5)));
                break;
            }
            case Position.R:
                a.add(new Area(poly(28, 20, 40, 20, 40, 28, 46, 28, 46, 20, 54, 20, 54, 28, 60, 28, 60, 20, 72, 20,
                        72, 38, 65, 45, 67, 70, 73, 79, 27, 79, 33, 70, 35, 45, 28, 38)));
                break;
            case Position.N:
                a.add(new Area(poly(27, 79, 33, 63, 43, 50, 31, 52, 21, 50, 23, 43, 38, 26, 44, 15, 51, 21, 62, 18,
                        70, 36, 77, 60, 75, 79)));
                break;
            case Position.B: {
                a.add(new Area(new Ellipse2D.Double(37, 20, 26, 36)));
                a.add(new Area(new Ellipse2D.Double(44, 9, 12, 12)));
                a.add(new Area(poly(42, 52, 58, 52, 66, 70, 71, 79, 29, 79, 34, 70)));
                a.add(new Area(new RoundRectangle2D.Double(33, 52, 34, 8, 5, 5)));
                break;
            }
            case Position.Q: {
                a.add(new Area(poly(30, 79, 22, 31, 35, 54, 36, 26, 45, 52, 50, 20, 55, 52, 64, 26, 65, 54, 78, 31, 70, 79)));
                for (double[] c : new double[][]{{22, 29}, {36, 23}, {50, 17}, {64, 23}, {78, 29}})
                    a.add(new Area(new Ellipse2D.Double(c[0] - 5, c[1] - 5, 10, 10)));
                break;
            }
            case Position.K: {
                a.add(new Area(poly(31, 79, 27, 50, 36, 43, 64, 43, 73, 50, 69, 79)));
                a.add(new Area(new Rectangle2D.Double(46, 8, 8, 30)));
                a.add(new Area(new Rectangle2D.Double(38, 17, 24, 8)));
                a.add(new Area(new Ellipse2D.Double(40, 33, 20, 14)));
                break;
            }
            default:
        }
        a.add(base);
        return a;
    }

    /** Draw a signed piece (+white / -black) into the square whose top-left is (x, y) with side 'size'. */
    static void draw(Graphics2D g, int piece, double x, double y, double size) {
        boolean white = piece > 0;
        int t = Math.abs(piece);
        AffineTransform old = g.getTransform();
        Stroke oldStroke = g.getStroke();
        g.translate(x, y);
        g.scale(size / 100.0, size / 100.0);
        Area shape = SHAPES[t];
        g.setColor(white ? new Color(0xF7F7F2) : new Color(0x3B3B3B));
        g.fill(shape);
        g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(white ? new Color(0x1E1E1E) : new Color(0x0E0E0E));
        g.draw(shape);
        // small details in the opposite shade
        g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(white ? new Color(0x555555) : new Color(0xBDBDBD));
        if (t == Position.B) g.draw(new Line2D.Double(50, 28, 57, 37));
        if (t == Position.N) g.fill(new Ellipse2D.Double(45, 28, 5, 5));
        if (t == Position.R) g.draw(new Line2D.Double(35, 58, 65, 58));
        if (t == Position.Q || t == Position.K) g.draw(new Line2D.Double(34, 60, 66, 60));
        g.setStroke(oldStroke);
        g.setTransform(old);
    }
}
