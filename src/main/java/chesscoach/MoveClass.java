package chesscoach;

import java.awt.Color;

/** Chess.com-style move quality categories. */
enum MoveClass {
    BRILLIANT("Brilliant", "!!", new Color(0x1BACA6), true),
    GREAT("Great move", "!", new Color(0x5C8BB0), true),
    BEST("Best move", "", new Color(0x4CAF50), false),
    EXCELLENT("Excellent", "", new Color(0x8BC34A), false),
    GOOD("Good", "", new Color(0x8A9A7B), false),
    BOOK("Book", "", new Color(0xA88865), false),
    INACCURACY("Inaccuracy", "?!", new Color(0xF7C631), true),
    MISTAKE("Mistake", "?", new Color(0xE58F2A), true),
    MISS("Miss", "", new Color(0xE8603C), true),
    BLUNDER("Blunder", "??", new Color(0xD32F2F), true);

    final String label, suffix;
    final Color color;
    final boolean triggersCoach;

    MoveClass(String label, String suffix, Color color, boolean triggersCoach) {
        this.label = label;
        this.suffix = suffix;
        this.color = color;
        this.triggersCoach = triggersCoach;
    }
}
