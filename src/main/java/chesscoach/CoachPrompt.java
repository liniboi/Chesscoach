package chesscoach;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Board Fact Extractor (builds the grounded prompt) and parser for Gemini's answer. */
final class CoachPrompt {
    static final String SYSTEM =
            "You are a Grandmaster chess coach and top live commentator: sharp, instinctive, concrete, and pattern-obsessed. "
          + "A chess program has analysed the position with Stockfish and extracted verified tactical and positional facts. "
          + "Explain the move using ONLY those facts.\n"
          + "Mandatory 3-Beat Commentary Structure (3 to 5 crisp, punchy sentences of plain text; NO markdown, NO bullet lists, NO headings):\n"
          + "1. Beat 1 — The Hook / Tactical Motif: Open immediately with the core tactical or positional truth of the move. "
          + "No greetings, no 'This move is a mistake because...' filler. Name the exact pattern supported by the data "
          + "(e.g., pin, fork, skewer, deflection, overloaded defender, discovered attack, back-rank weakness, tempo loss, "
          + "prophylaxis, outpost, dark-square bind, king cutoff, pawn break).\n"
          + "2. Beat 2 — Concrete Calculation: Walk through the exact forcing sequence from Stockfish's SAN lines in natural GM prose, "
          + "contrasting what happens after the played move against what the best move achieves (naming exact squares, captures, checks, "
          + "hanging targets, and eval/material consequences).\n"
          + "3. Beat 3 — Pattern Recognition Rule: Close with one memorable, practical takeaway rule the player can reuse in future "
          + "games whenever a similar piece setup appears.\n"
          + "Strict Rules:\n"
          + "1. Ground every single claim in the provided FENs, game phase, material counts, evaluations, Stockfish PV lines, "
          + "and verified facts. Never invent moves, pieces, squares, threats, or evaluations.\n"
          + "2. Strictly ban generic platitudes ('control the center', 'develop your pieces', 'improve piece activity', "
          + "'be careful of tactics', 'this weakens your position/king', 'creates counterplay', 'push pawns') UNLESS immediately "
          + "proven by a specific square, file, diagonal, hanging target, or concrete move sequence from the Stockfish lines.\n"
          + "3. Refer to moves only in the SAN notation shown in the data. Keep the tone confident, insightful, and conversational—like "
          + "a GM breaking down a rapid or blitz game live.\n"
          + "4. Move-type emphasis:\n"
          + "   - Weak moves (Inaccuracy, Mistake, Blunder): lead with the tactical/positional flaw walked into, calculate the "
          + "opponent's refutation line, and show how Stockfish's #1 move solves it.\n"
          + "   - Strong/Great/Brilliant moves: spotlight the concrete motif, tempo, or prophylaxis shown in the PV.\n"
          + "   - Solid/Equal moves: identify the concrete positional fight (key square, file, pawn break, or prophylaxis) and immediate PV plan.\n"
          + "5. After the explanation, output 1 to 2 (at most 3) clickable variation tags, each on its own line, in this exact format:\n"
          + "[SIMULATE: e2e4 e7e5 g1f3 b8c6 f1b5 | Short description]\n"
          + "   - For non-book moves, prioritize 1-2 high-value lines: e.g., the opponent's concrete refutation/continuation AFTER the move, "
          + "and/or the GM best-move plan BEFORE the move.\n"
          + "   - Moves are UCI, space-separated, copied verbatim from one engine line in the data (at most 5 half-moves).\n"
          + "   - Each tag must come strictly from BEFORE the move (better alternative) OR strictly from AFTER the move "
          + "(opponent's refutation/continuation). Never mix the two.\n"
          + "   - Description: under 12 words, crisp GM label, no square brackets or pipe characters.";

    /** SYSTEM plus the rule that applies when an OPENING DATABASE section is supplied (first ~14 half-moves). */
    static final String SYSTEM_WITH_BOOK = SYSTEM + "\n"
          + "6. OPENING THEORY OVERRIDE: An OPENING DATABASE section is present, so the position is in opening theory. Any move appearing "
          + "in that database with meaningful games (main line, sideline, or gambit) is NOT an error even if Stockfish's eval dips slightly: "
          + "never call it an inaccuracy, mistake, or blunder. Name the exact opening/variation from the data, and weave the opening's strategic "
          + "goal (central squares, key outposts, open diagonals/files, typical pawn breaks, or gambit compensation grounded in the PV and "
          + "opening context) directly into your 3-beat commentary rather than merely reciting W/D/L percentages (mention the database backing "
          + "briefly and naturally). Criticise a move in the opening only if it is absent from the database moves AND the engine lines show a "
          + "concrete loss. Never invent opening names or lines not in the data.";

    private static final Pattern TAG = Pattern.compile("\\[(?:SIMULATE|LINE):\\s*([^|\\]]+?)\\s*\\|\\s*([^\\]]+?)\\s*\\]",
            Pattern.CASE_INSENSITIVE);

    record Parsed(String text, List<Sim> sims) { }

    private record BoardSummary(String whitePieces, String blackPieces, int totalPieces, String phase,
                                int whiteMatCp, int blackMatCp, boolean whiteBishopPair, boolean blackBishopPair) { }

    static String build(Ply ply) { return build(ply, null); }

    /** @param openingBlock output of {@link #openingBlock}, or null outside the opening. */
    static String build(Ply ply, String openingBlock) {
        Position b = ply.before, a = ply.after;
        Analysis a0 = ply.aBefore, a1 = ply.aAfter;
        boolean w = ply.whiteMoved;
        boolean hasBook = openingBlock != null && !openingBlock.isBlank();
        String mover = w ? "White" : "Black";
        String opponent = w ? "Black" : "White";
        BoardSummary summary = summarizeBoard(a, hasBook);
        StringBuilder s = new StringBuilder();

        s.append("=== MOVE UNDER REVIEW ===\n");
        s.append("Player: ").append(mover).append('\n');
        s.append("Move played: ").append(ply.numberedSan()).append('\n');
        MoveClass c = ply.cls;
        s.append("Classification: ").append(c == null ? "unclassified" : c.label);
        if (ply.lossPawns >= 0.05) {
            s.append(String.format(Locale.ROOT, " (loses %.2f pawns vs. best move)", ply.lossPawns));
        }
        s.append('\n');
        s.append("Game phase: ").append(summary.phase()).append('\n');
        s.append("FEN before move: ").append(b.toFen()).append('\n');
        s.append("FEN after move: ").append(a.toFen()).append('\n');
        s.append("Side to move next: ").append(a.white ? "White" : "Black").append('\n');
        if (a0 != null && !a0.lines.isEmpty()) {
            s.append("Eval before move (White's view / ").append(mover).append("'s view): ")
                    .append(Analysis.fmt(a0.whiteScore())).append(" / ")
                    .append(moverEval(a0, w)).append('\n');
        }
        s.append("Eval after move (White's view / ").append(mover).append("'s view): ")
                .append(afterEval(a, a1)).append(" / ")
                .append(afterMoverEval(a, a1, w)).append('\n');

        String swingNote = describeEvalSwing(a0, a1, a, w, mover);
        if (!swingNote.isEmpty()) {
            s.append("Evaluation swing: ").append(swingNote).append('\n');
        }

        Move bestBefore = bestMoveFrom(a0, b);
        if (bestBefore != null) {
            if (b.uci(bestBefore).equals(b.uci(ply.move))) {
                s.append("Best move check: ").append(ply.numberedSan()).append(" matches Stockfish's #1 choice.\n");
            } else {
                s.append("Stockfish's #1 choice was: ").append(b.san(bestBefore)).append('\n');
            }
        }

        if (a0 != null && !a0.lines.isEmpty()) {
            s.append("\n=== STOCKFISH TOP LINES BEFORE MOVE (what ").append(mover).append(" could have played) ===\n");
            int i = 1;
            for (Analysis.Line l : a0.lines) {
                List<String> pv = Position.validPrefix(b, l.pv, 5);
                if (pv.isEmpty()) continue;
                s.append("Line ").append(i++).append(" (eval ").append(Analysis.fmt(a0.whiteScore(l)))
                        .append(", ").append(mover).append("'s view ").append(moverEval(a0, l, w)).append("): ")
                        .append(Position.formatLine(b, pv, 5))
                        .append("  | UCI: ").append(String.join(" ", pv)).append('\n');
                if (i > 3) break;
            }
        }

        if (a1 != null && !a1.lines.isEmpty()) {
            s.append("\n=== STOCKFISH TOP LINES AFTER ").append(ply.numberedSan())
                    .append(" (").append(opponent).append("'s best replies & continuations) ===\n");
            int i = 1;
            for (Analysis.Line l : a1.lines) {
                List<String> pv = Position.validPrefix(a, l.pv, 5);
                if (pv.isEmpty()) continue;
                s.append("Reply ").append(i++).append(" (eval ").append(Analysis.fmt(a1.whiteScore(l)))
                        .append(", ").append(mover).append("'s view ").append(moverEval(a1, l, w)).append("): ")
                        .append(Position.formatLine(a, pv, 5))
                        .append("  | UCI: ").append(String.join(" ", pv)).append('\n');
                if (i > 3) break;
            }
        }

        s.append("\n=== VERIFIED TACTICAL & POSITIONAL FACTS (exact board truths) ===\n");
        s.append("- Game phase: ").append(summary.phase()).append(".\n");
        s.append("- Remaining pieces after move: White: ").append(summary.whitePieces())
                .append(String.format(Locale.ROOT, " (%.1f pts)", summary.whiteMatCp() / 100.0))
                .append("; Black: ").append(summary.blackPieces())
                .append(String.format(Locale.ROOT, " (%.1f pts)", summary.blackMatCp() / 100.0))
                .append(" (").append(summary.totalPieces()).append(" total).\n");
        if (summary.whiteBishopPair() && !summary.blackBishopPair()) {
            s.append("- Minor-piece imbalance: White holds the bishop pair.\n");
        } else if (summary.blackBishopPair() && !summary.whiteBishopPair()) {
            s.append("- Minor-piece imbalance: Black holds the bishop pair.\n");
        }

        Move m = ply.move;
        int cap = Math.abs(b.b[m.to]);
        if (cap == 0 && Math.abs(b.b[m.from]) == Position.P && m.from % 8 != m.to % 8) cap = Position.P;
        if (cap != 0) {
            s.append("- Move action: captures ").append(opponent).append("'s ")
                    .append(Position.NAMES[cap]).append(" on ").append(Position.sqName(m.to)).append(".\n");
        }
        if (Math.abs(b.b[m.from]) == Position.K && Math.abs(m.to - m.from) == 2) {
            s.append("- Move action: castles ").append(m.to > m.from ? "kingside (O-O)" : "queenside (O-O-O)").append(".\n");
        }
        if (m.promo != 0) {
            s.append("- Move action: promotes pawn on ").append(Position.sqName(m.to))
                    .append(" to a ").append(Position.NAMES[m.promo]).append(".\n");
        }
        if (a.legalMoves().isEmpty() && a.inCheck(a.white)) {
            s.append("- Move action: delivers checkmate.\n");
        } else if (a.inCheck(a.white)) {
            s.append("- Move action: gives check to ").append(opponent).append("'s king.\n");
        }

        List<String> newlyAttacked = attackedEnemyTargets(a, m.to, w);
        if (!newlyAttacked.isEmpty()) {
            s.append("- Piece on ").append(Position.sqName(m.to)).append(" now attacks: ")
                    .append(String.join(", ", newlyAttacked)).append(".\n");
        }

        String forkByMoved = findDoubleAttack(a, m.to, w);
        if (!forkByMoved.isEmpty()) {
            s.append("- Double attack / fork created by ").append(ply.numberedSan()).append(": ").append(forkByMoved).append(".\n");
        }

        List<String> looseBefore = b.looseDescriptions();
        List<String> looseAfter = a.looseDescriptions();
        appendLooseChanges(s, looseBefore, looseAfter);

        appendPinChanges(s, findPins(b), findPins(a));

        int matBefore = b.materialDiff(w);
        s.append(String.format(Locale.ROOT, "- Material balance before move (%s's view): %+.1f pawns.\n", mover, matBefore / 100.0));
        int matAfterMove = a.materialDiff(w);
        if (matAfterMove != matBefore) {
            s.append(String.format(Locale.ROOT, "- Immediate material balance after %s (%s's view): %+.1f pawns.\n",
                    ply.numberedSan(), mover, matAfterMove / 100.0));
        }

        if (a1 != null && !a1.lines.isEmpty()) {
            appendPvConsequences(s, a, a1.top(), w, mover, "Played move's continuation");
        }
        if (a0 != null && !a0.lines.isEmpty() && bestBefore != null && !b.uci(bestBefore).equals(b.uci(m))) {
            appendPvConsequences(s, b, a0.top(), w, mover, "Best move (" + b.san(bestBefore) + ")");
        }

        String kingInfo = kingSafetySummary(a, summary.phase());
        if (!kingInfo.isEmpty()) s.append("- King positions/safety: ").append(kingInfo).append(".\n");

        List<String> backRankRisks = backRankVulnerabilities(a);
        for (String risk : backRankRisks) {
            s.append("- Back-rank alert: ").append(risk).append(".\n");
        }

        String fileInfo = openAndSemiOpenFiles(a);
        if (!fileInfo.isEmpty()) s.append("- Files with heavy pieces: ").append(fileInfo).append(".\n");

        List<String> seventhRank = seventhRankRooks(a);
        if (!seventhRank.isEmpty()) {
            s.append("- 7th/2nd rank infiltration: ").append(String.join("; ", seventhRank)).append(".\n");
        }

        List<String> outposts = knightOutposts(a);
        if (!outposts.isEmpty()) {
            s.append("- Protected knight outposts: ").append(String.join(", ", outposts)).append(".\n");
        }

        List<String> passed = passedPawns(a);
        if (!passed.isEmpty()) {
            s.append("- Passed pawns on board: ").append(String.join(", ", passed)).append(".\n");
        }

        if (hasBook) {
            String openingContext = openingBoardContext(b, a, m, w);
            if (!openingContext.isEmpty()) {
                s.append("- Opening board context: ").append(openingContext).append(".\n");
            }
            s.append('\n').append(openingBlock);
        }

        s.append("\nTASK: Coach ").append(mover).append(" on ").append(ply.numberedSan())
                .append(" using the 3-beat GM structure (Hook/Motif -> Concrete Calculation -> Pattern Rule) in 3-5 grounded sentences with zero generic platitudes, then output 1-2 [SIMULATE: ...] tags.");
        return s.toString();
    }

    private static String describeEvalSwing(Analysis a0, Analysis a1, Position after, boolean moverWhite, String mover) {
        if (a0 == null || a0.lines.isEmpty()) return "";
        int beforeCp = moverScore(a0, a0.top(), moverWhite);
        boolean beforeMate = a0.top().mate;

        if (a1 == null || a1.lines.isEmpty()) {
            if (after.inCheck(after.white)) {
                boolean whiteWon = !after.white;
                return (whiteWon == moverWhite)
                        ? mover + " delivered checkmate"
                        : mover + " allowed immediate checkmate";
            }
            return "game ended in a draw";
        }
        int afterCp = moverScore(a1, a1.top(), moverWhite);
        boolean afterMate = a1.top().mate;
        if (beforeMate || afterMate) {
            return String.format(Locale.ROOT, "%s's eval shifted from %s to %s",
                    mover, Analysis.fmt(beforeCp), Analysis.fmt(afterCp));
        }
        int diffCp = afterCp - beforeCp;
        if (Math.abs(diffCp) < 10) return String.format(Locale.ROOT, "negligible (%+d cp for %s)", diffCp, mover);
        return String.format(Locale.ROOT, "%+d cp (%+.2f pawns) for %s (from %s to %s)",
                diffCp, diffCp / 100.0, mover, Analysis.fmt(beforeCp), Analysis.fmt(afterCp));
    }

    private static int moverScore(Analysis a, Analysis.Line line, boolean moverWhite) {
        int wCp = a.whiteScore(line);
        return moverWhite ? wCp : -wCp;
    }

    private static void appendLooseChanges(StringBuilder s, List<String> before, List<String> after) {
        if (after.isEmpty() && before.isEmpty()) {
            s.append("- Hanging/vulnerable pieces: none before or after the move.\n");
            return;
        }
        Set<String> bSet = new LinkedHashSet<>(before);
        Set<String> aSet = new LinkedHashSet<>(after);
        List<String> created = new ArrayList<>();
        List<String> persisted = new ArrayList<>();
        List<String> resolved = new ArrayList<>();
        for (String d : aSet) {
            if (bSet.contains(d)) persisted.add(d);
            else created.add(d);
        }
        for (String d : bSet) {
            if (!aSet.contains(d)) resolved.add(d);
        }
        for (String d : created) s.append("- Newly vulnerable after move: ").append(d).append(".\n");
        for (String d : persisted) s.append("- Still vulnerable after move: ").append(d).append(".\n");
        for (String d : resolved) s.append("- No longer vulnerable after move: ").append(d).append(".\n");
    }

    private static void appendPinChanges(StringBuilder s, List<String> before, List<String> after) {
        Set<String> bSet = new LinkedHashSet<>(before);
        Set<String> aSet = new LinkedHashSet<>(after);
        for (String p : aSet) {
            if (bSet.contains(p)) s.append("- Active pin on board: ").append(p).append(".\n");
            else s.append("- Newly created pin after move: ").append(p).append(".\n");
        }
        for (String p : bSet) {
            if (!aSet.contains(p)) s.append("- Pin broken/resolved by move: ").append(p).append(".\n");
        }
    }

    private static List<String> findPins(Position p) {
        Set<String> pins = new LinkedHashSet<>();
        int[][] diag = {{-1, -1}, {-1, 1}, {1, -1}, {1, 1}};
        int[][] orth = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (boolean whiteSide : new boolean[]{true, false}) {
            int kSq = p.kingSquare(whiteSide);
            if (kSq >= 0) {
                scanPinsFromTarget(p, kSq, whiteSide, diag, true, pins);
                scanPinsFromTarget(p, kSq, whiteSide, orth, false, pins);
            }
            for (int sq = 0; sq < 64; sq++) {
                int v = p.b[sq];
                if (v == 0 || (v > 0) != whiteSide) continue;
                int abs = Math.abs(v);
                if (abs == Position.Q || abs == Position.R) {
                    scanPinsFromTarget(p, sq, whiteSide, diag, true, pins);
                    scanPinsFromTarget(p, sq, whiteSide, orth, false, pins);
                }
            }
        }
        return new ArrayList<>(pins);
    }

    private static void scanPinsFromTarget(Position p, int targetSq, boolean targetWhite,
                                           int[][] dirs, boolean isDiag, Set<String> pins) {
        int tr = targetSq / 8, tc = targetSq % 8;
        int targetAbs = Math.abs(p.b[targetSq]);
        String side = targetWhite ? "White" : "Black";
        String enemy = targetWhite ? "Black" : "White";
        for (int[] d : dirs) {
            int r = tr + d[0], c = tc + d[1];
            int pinnedSq = -1;
            while (r >= 0 && r < 8 && c >= 0 && c < 8) {
                int sq = r * 8 + c;
                int v = p.b[sq];
                if (v != 0) {
                    boolean vWhite = v > 0;
                    int abs = Math.abs(v);
                    if (pinnedSq < 0) {
                        if (vWhite != targetWhite || abs == Position.K) break;
                        if (targetAbs != Position.K && Position.VAL[abs] >= Position.VAL[targetAbs]) break;
                        pinnedSq = sq;
                    } else {
                        if (vWhite != targetWhite) {
                            boolean sliderMatches = isDiag
                                    ? (abs == Position.B || abs == Position.Q)
                                    : (abs == Position.R || abs == Position.Q);
                            if (sliderMatches) {
                                String pinnedDesc = side + " " + Position.NAMES[Math.abs(p.b[pinnedSq])]
                                        + " on " + Position.sqName(pinnedSq);
                                String targetDesc = targetAbs == Position.K
                                        ? "its king on " + Position.sqName(targetSq)
                                        : "the " + Position.NAMES[targetAbs] + " on " + Position.sqName(targetSq);
                                String kind = targetAbs == Position.K ? "pinned to " : "relatively pinned to ";
                                pins.add(pinnedDesc + " is " + kind + targetDesc + " by "
                                        + enemy + " " + Position.NAMES[abs] + " on " + Position.sqName(sq));
                            }
                        }
                        break;
                    }
                }
                r += d[0];
                c += d[1];
            }
        }
    }

    private static String findDoubleAttack(Position p, int fromSq, boolean byWhite) {
        int pc = p.b[fromSq];
        if (pc == 0 || (pc > 0) != byWhite) return "";
        int attackerAbs = Math.abs(pc);
        if (attackerAbs == Position.K) return "";
        List<String> targets = new ArrayList<>();
        for (int sq = 0; sq < 64; sq++) {
            int t = p.b[sq];
            if (t == 0 || (t > 0) == byWhite) continue;
            int absT = Math.abs(t);
            if (!pieceAttacks(p, fromSq, sq)) continue;
            boolean undefended = p.leastAttacker(sq, !byWhite) == 0;
            boolean higherValue = absT != Position.K && Position.VAL[absT] > Position.VAL[attackerAbs];
            boolean qualifies = absT == Position.K
                    || (attackerAbs == Position.P && absT != Position.P)
                    || (absT != Position.P && (undefended || higherValue));
            if (qualifies) {
                String tag = absT == Position.K ? "king" : Position.NAMES[absT] + (undefended ? " (undefended)" : "");
                targets.add((byWhite ? "Black " : "White ") + tag + " on " + Position.sqName(sq));
            }
        }
        if (targets.size() < 2) return "";
        return (byWhite ? "White " : "Black ") + Position.NAMES[attackerAbs] + " on " + Position.sqName(fromSq)
                + " simultaneously targets " + String.join(" and ", targets);
    }

    private static void appendPvConsequences(StringBuilder s, Position start, Analysis.Line line,
                                             boolean moverWhite, String mover, String label) {
        if (line == null || line.pv == null || line.pv.isEmpty()) return;
        List<String> pv = Position.validPrefix(start, line.pv, 5);
        if (pv.isEmpty()) return;

        Move first = start.parseUci(pv.get(0));
        if (first != null) {
            String firstSan = start.san(first);
            int cap = Math.abs(start.b[first.to]);
            if (cap == 0 && Math.abs(start.b[first.from]) == Position.P && first.from % 8 != first.to % 8) cap = Position.P;
            Position after1 = start.make(first);
            StringBuilder firstNote = new StringBuilder("- ").append(label).append(" starts with ").append(firstSan);
            List<String> acts = new ArrayList<>();
            if (cap != 0) acts.add("captures " + Position.NAMES[cap] + " on " + Position.sqName(first.to));
            if (first.promo != 0) acts.add("promotes to " + Position.NAMES[first.promo]);
            if (after1.legalMoves().isEmpty() && after1.inCheck(after1.white)) acts.add("delivers checkmate");
            else if (after1.inCheck(after1.white)) acts.add("gives check");
            if (!acts.isEmpty()) firstNote.append(" (").append(String.join(", ", acts)).append(')');
            firstNote.append(".\n");
            s.append(firstNote);

            String fork = findDoubleAttack(after1, first.to, start.white);
            if (!fork.isEmpty()) {
                s.append("- ").append(label).append(" tactical motif on ").append(firstSan).append(": ").append(fork).append(".\n");
            }
        }

        int baseMat = start.materialDiff(moverWhite);
        Position p3 = Position.playLine(start, pv, Math.min(3, pv.size()));
        Position p5 = Position.playLine(start, pv, pv.size());
        int diff3 = p3.materialDiff(moverWhite) - baseMat;
        int diff5 = p5.materialDiff(moverWhite) - baseMat;
        if (diff3 != 0) {
            s.append(String.format(Locale.ROOT, "- %s: within %d half-moves, material shifts by %+.1f pawns for %s (to %+.1f).\n",
                    label, Math.min(3, pv.size()), diff3 / 100.0, mover, p3.materialDiff(moverWhite) / 100.0));
        }
        if (pv.size() > 3 && diff5 != diff3) {
            s.append(String.format(Locale.ROOT, "- %s: after %d half-moves, material balance reaches %+.1f pawns for %s.\n",
                    label, pv.size(), p5.materialDiff(moverWhite) / 100.0, mover));
        } else if (diff3 == 0) {
            s.append(String.format(Locale.ROOT, "- %s: after %d half-moves, material stays %+.1f pawns for %s.\n",
                    label, pv.size(), p5.materialDiff(moverWhite) / 100.0, mover));
        }
        if (line.mate) {
            s.append("- ").append(label).append(": Stockfish sees a forced mate in ")
                    .append(Math.abs(line.mateIn)).append(".\n");
        }
    }

    private static List<String> attackedEnemyTargets(Position p, int fromSq, boolean byWhite) {
        List<String> out = new ArrayList<>();
        int pc = p.b[fromSq];
        if (pc == 0) return out;
        for (int sq = 0; sq < 64; sq++) {
            int target = p.b[sq];
            if (target == 0 || (target > 0) == byWhite) continue;
            int absT = Math.abs(target);
            if (absT == Position.K) continue;
            if (pieceAttacks(p, fromSq, sq)) {
                String def = p.leastAttacker(sq, !byWhite) != 0 ? "" : " (undefended)";
                out.add((byWhite ? "Black " : "White ") + Position.NAMES[absT] + " on " + Position.sqName(sq) + def);
            }
        }
        return out;
    }

    private static boolean pieceAttacks(Position p, int from, int to) {
        if (from == to) return false;
        int pc = p.b[from], abs = Math.abs(pc);
        int fr = from / 8, fc = from % 8, tr = to / 8, tc = to % 8;
        int dr = tr - fr, dc = tc - fc;
        int adr = Math.abs(dr), adc = Math.abs(dc);
        return switch (abs) {
            case Position.P -> dr == (pc > 0 ? -1 : 1) && adc == 1;
            case Position.N -> (adr == 1 && adc == 2) || (adr == 2 && adc == 1);
            case Position.K -> adr <= 1 && adc <= 1;
            case Position.B -> adr == adc && rayClear(p, fr, fc, tr, tc);
            case Position.R -> (dr == 0 || dc == 0) && rayClear(p, fr, fc, tr, tc);
            case Position.Q -> (adr == adc || dr == 0 || dc == 0) && rayClear(p, fr, fc, tr, tc);
            default -> false;
        };
    }

    private static boolean rayClear(Position p, int fr, int fc, int tr, int tc) {
        int sr = Integer.compare(tr, fr);
        int sc = Integer.compare(tc, fc);
        int r = fr + sr, c = fc + sc;
        while (r != tr || c != tc) {
            if (p.b[r * 8 + c] != 0) return false;
            r += sr;
            c += sc;
        }
        return true;
    }

    private static String kingSafetySummary(Position p, String phase) {
        int wk = p.kingSquare(true), bk = p.kingSquare(false);
        if (wk < 0 || bk < 0) return "";
        if ("Endgame".equals(phase)) {
            return "White king on " + Position.sqName(wk) + ", Black king on " + Position.sqName(bk);
        }
        return describeKingSide(p, wk, true) + "; " + describeKingSide(p, bk, false);
    }

    private static String describeKingSide(Position p, int kSq, boolean whiteSide) {
        String side = whiteSide ? "White" : "Black";
        String sq = Position.sqName(kSq);
        int r = kSq / 8, c = kSq % 8;
        int homeRow = whiteSide ? 7 : 0;
        if (r == homeRow && (c >= 6 || c <= 2)) {
            int shieldRow = whiteSide ? 6 : 1;
            int pawnCode = whiteSide ? Position.P : -Position.P;
            int startCol = c >= 6 ? 5 : 0;
            int endCol = c >= 6 ? 7 : 2;
            List<String> missing = new ArrayList<>();
            for (int col = startCol; col <= endCol; col++) {
                int s1 = shieldRow * 8 + col;
                int s2 = (whiteSide ? 5 : 2) * 8 + col;
                if (p.b[s1] != pawnCode && p.b[s2] != pawnCode) {
                    missing.add(String.valueOf((char) ('a' + col)) + "-pawn");
                }
            }
            if (missing.isEmpty()) return side + " king castled on " + sq + " (pawn shield intact)";
            return side + " king on " + sq + " (shield missing " + String.join(", ", missing) + ")";
        }
        int rights = whiteSide ? (p.castle & 3) : (p.castle & 12);
        if (rights != 0) return side + " king on " + sq + " (still has castling rights)";
        return side + " king on " + sq + " (uncastled, no castling rights)";
    }

    private static List<String> backRankVulnerabilities(Position p) {
        List<String> out = new ArrayList<>();
        for (boolean whiteSide : new boolean[]{true, false}) {
            int kSq = p.kingSquare(whiteSide);
            if (kSq < 0) continue;
            int kr = kSq / 8, kc = kSq % 8;
            int backRow = whiteSide ? 7 : 0;
            int frontRow = whiteSide ? 6 : 1;
            if (kr != backRow) continue;

            boolean enemyHeavy = false;
            for (int v : p.b) {
                if (v != 0 && (v > 0) != whiteSide && (Math.abs(v) == Position.R || Math.abs(v) == Position.Q)) {
                    enemyHeavy = true;
                    break;
                }
            }
            if (!enemyHeavy) continue;

            boolean boxedIn = true;
            for (int dc = -1; dc <= 1; dc++) {
                int fc = kc + dc;
                if (fc < 0 || fc > 7) continue;
                int blocker = p.b[frontRow * 8 + fc];
                if (blocker == 0 || (blocker > 0) != whiteSide) {
                    boxedIn = false;
                    break;
                }
            }
            if (boxedIn) {
                out.add((whiteSide ? "White" : "Black") + " king on " + Position.sqName(kSq)
                        + " has no back-rank luft while opponent has heavy pieces");
            }
        }
        return out;
    }

    private static String openAndSemiOpenFiles(Position p) {
        List<String> notes = new ArrayList<>();
        int wkCol = p.kingSquare(true) >= 0 ? p.kingSquare(true) % 8 : -9;
        int bkCol = p.kingSquare(false) >= 0 ? p.kingSquare(false) % 8 : -9;
        for (int c = 0; c < 8; c++) {
            int wp = 0, bp = 0;
            List<String> heavy = new ArrayList<>();
            for (int r = 0; r < 8; r++) {
                int v = p.b[r * 8 + c];
                if (v == Position.P) wp++;
                else if (v == -Position.P) bp++;
                else if (Math.abs(v) == Position.R || Math.abs(v) == Position.Q) {
                    heavy.add((v > 0 ? "White " : "Black ") + Position.NAMES[Math.abs(v)]
                            + " on " + Position.sqName(r * 8 + c));
                }
            }
            if (heavy.isEmpty()) continue;
            char file = (char) ('a' + c);
            List<String> nearKing = new ArrayList<>();
            if (Math.abs(c - wkCol) <= 1) nearKing.add("near White king");
            if (Math.abs(c - bkCol) <= 1) nearKing.add("near Black king");
            String kingTag = nearKing.isEmpty() ? "" : ", " + String.join("/", nearKing);
            if (wp == 0 && bp == 0) {
                notes.add("open " + file + "-file" + kingTag + " (" + String.join(", ", heavy) + ")");
            } else if (wp == 0) {
                notes.add("half-open " + file + "-file for White" + kingTag + " (" + String.join(", ", heavy) + ")");
            } else if (bp == 0) {
                notes.add("half-open " + file + "-file for Black" + kingTag + " (" + String.join(", ", heavy) + ")");
            }
        }
        return String.join("; ", notes);
    }

    private static List<String> seventhRankRooks(Position p) {
        List<String> out = new ArrayList<>();
        for (int c = 0; c < 8; c++) {
            if (p.b[8 + c] == Position.R) out.add("White rook on " + Position.sqName(8 + c) + " (7th rank)");
            if (p.b[6 * 8 + c] == -Position.R) out.add("Black rook on " + Position.sqName(6 * 8 + c) + " (2nd rank)");
        }
        return out;
    }

    private static List<String> knightOutposts(Position p) {
        List<String> out = new ArrayList<>();
        for (int sq = 0; sq < 64; sq++) {
            int v = p.b[sq];
            if (Math.abs(v) != Position.N) continue;
            boolean whiteN = v > 0;
            int r = sq / 8, c = sq % 8;
            if (whiteN && (r != 2 && r != 3)) continue;
            if (!whiteN && (r != 4 && r != 5)) continue;

            int friendlyPawn = whiteN ? Position.P : -Position.P;
            int pawnSupportRow = whiteN ? r + 1 : r - 1;
            boolean supported = false;
            for (int dc : new int[]{-1, 1}) {
                int pc = c + dc;
                if (pc >= 0 && pc < 8 && pawnSupportRow >= 0 && pawnSupportRow < 8
                        && p.b[pawnSupportRow * 8 + pc] == friendlyPawn) {
                    supported = true;
                }
            }
            if (!supported) continue;

            int enemyPawn = -friendlyPawn;
            boolean canBeChased = false;
            int rStart = whiteN ? 0 : r + 1;
            int rEnd = whiteN ? r - 1 : 7;
            for (int rr = rStart; rr <= rEnd && !canBeChased; rr++) {
                for (int dc : new int[]{-1, 1}) {
                    int cc = c + dc;
                    if (cc >= 0 && cc < 8 && p.b[rr * 8 + cc] == enemyPawn) {
                        canBeChased = true;
                        break;
                    }
                }
            }
            if (!canBeChased) {
                out.add((whiteN ? "White" : "Black") + " knight on " + Position.sqName(sq));
            }
        }
        return out;
    }

    private static List<String> passedPawns(Position p) {
        List<String> out = new ArrayList<>();
        for (int sq = 0; sq < 64; sq++) {
            int v = p.b[sq];
            if (v != Position.P && v != -Position.P) continue;
            boolean whitePawn = v > 0;
            int r = sq / 8, c = sq % 8;
            int enemyPawn = whitePawn ? -Position.P : Position.P;
            boolean blocked = false;
            int rStart = whitePawn ? 0 : r + 1;
            int rEnd = whitePawn ? r - 1 : 7;
            for (int rr = rStart; rr <= rEnd && !blocked; rr++) {
                for (int cc = Math.max(0, c - 1); cc <= Math.min(7, c + 1); cc++) {
                    if (p.b[rr * 8 + cc] == enemyPawn) {
                        blocked = true;
                        break;
                    }
                }
            }
            if (!blocked) {
                out.add((whitePawn ? "White " : "Black ") + Position.sqName(sq));
            }
        }
        return out;
    }

    private static String openingBoardContext(Position before, Position after, Move m, boolean moverWhite) {
        List<String> notes = new ArrayList<>();
        String[] centerNames = {"d4", "e4", "d5", "e5"};
        List<String> centerControlled = new ArrayList<>();
        for (String sqName : centerNames) {
            int sq = Position.sq(sqName);
            boolean occ = Math.abs(after.b[sq]) == Position.P && (after.b[sq] > 0) == moverWhite;
            if (occ) {
                centerControlled.add("occupies " + sqName + " with a pawn");
            } else if (pieceAttacks(after, m.to, sq)) {
                centerControlled.add("pressures " + sqName);
            }
        }
        if (!centerControlled.isEmpty()) {
            notes.add("moved piece " + String.join(" and ", centerControlled));
        }

        int wCenterPawns = 0, bCenterPawns = 0;
        for (String sqName : centerNames) {
            int v = after.b[Position.sq(sqName)];
            if (v == Position.P) wCenterPawns++;
            else if (v == -Position.P) bCenterPawns++;
        }
        if (wCenterPawns > 0 || bCenterPawns > 0) {
            notes.add("central pawn occupation: White " + wCenterPawns + ", Black " + bCenterPawns);
        }

        if (Math.abs(before.b[m.from]) == Position.P) {
            int dSq = m.from;
            if (moverWhite && (dSq == Position.sq("e2") || dSq == Position.sq("d2") || dSq == Position.sq("c2"))) {
                notes.add("opens lines for minor pieces behind the " + Position.sqName(m.to) + " pawn");
            } else if (!moverWhite && (dSq == Position.sq("e7") || dSq == Position.sq("d7") || dSq == Position.sq("c7"))) {
                notes.add("opens lines for minor pieces behind the " + Position.sqName(m.to) + " pawn");
            }
        }
        return String.join("; ", notes);
    }

    private static Move bestMoveFrom(Analysis a, Position pos) {
        if (a == null || a.lines.isEmpty() || a.top() == null || a.top().pv == null || a.top().pv.isEmpty()) return null;
        return pos.parseUci(a.top().pv.get(0));
    }

    private static String moverEval(Analysis a, boolean moverWhite) {
        if (a == null || a.lines.isEmpty()) return "+0.00";
        return moverEval(a, a.top(), moverWhite);
    }

    private static String moverEval(Analysis a, Analysis.Line line, boolean moverWhite) {
        if (a == null || line == null) return "+0.00";
        int wCp = a.whiteScore(line);
        return Analysis.fmt(moverWhite ? wCp : -wCp);
    }

    private static String afterMoverEval(Position a, Analysis a1, boolean moverWhite) {
        if (a1 != null && !a1.lines.isEmpty()) return moverEval(a1, moverWhite);
        if (a.inCheck(a.white)) {
            boolean whiteWon = !a.white;
            return (whiteWon == moverWhite) ? "+M0 (checkmate)" : "-M0 (checkmate)";
        }
        return "+0.00 (game over, draw)";
    }

    private static BoardSummary summarizeBoard(Position pos, boolean hasOpeningBook) {
        String fen = pos.toFen();
        int space = fen.indexOf(' ');
        String board = space > 0 ? fen.substring(0, space) : fen;
        int[] w = new int[6]; // K, Q, R, B, N, P
        int[] b = new int[6];
        for (int i = 0; i < board.length(); i++) {
            char ch = board.charAt(i);
            switch (ch) {
                case 'K' -> w[0]++;
                case 'Q' -> w[1]++;
                case 'R' -> w[2]++;
                case 'B' -> w[3]++;
                case 'N' -> w[4]++;
                case 'P' -> w[5]++;
                case 'k' -> b[0]++;
                case 'q' -> b[1]++;
                case 'r' -> b[2]++;
                case 'b' -> b[3]++;
                case 'n' -> b[4]++;
                case 'p' -> b[5]++;
                default -> { }
            }
        }
        int totalPieces = 0;
        for (int i = 0; i < 6; i++) totalPieces += w[i] + b[i];
        int whiteNonPawn = w[1] * 9 + w[2] * 5 + w[3] * 3 + w[4] * 3;
        int blackNonPawn = b[1] * 9 + b[2] * 5 + b[3] * 3 + b[4] * 3;
        int bothNonPawn = whiteNonPawn + blackNonPawn;
        int nonKingNonPawnCount = w[1] + w[2] + w[3] + w[4] + b[1] + b[2] + b[3] + b[4];
        boolean queensOff = w[1] == 0 && b[1] == 0;

        String phase;
        if (totalPieces <= 10
                || (queensOff && whiteNonPawn <= 13 && blackNonPawn <= 13)
                || bothNonPawn <= 14
                || (bothNonPawn <= 18 && nonKingNonPawnCount <= 2)) {
            phase = "Endgame";
        } else if (hasOpeningBook || (pos.full <= 10 && bothNonPawn >= 48 && totalPieces >= 24)) {
            phase = "Opening";
        } else {
            phase = "Middlegame";
        }
        int whiteMatCp = pos.material(true);
        int blackMatCp = pos.material(false);
        return new BoardSummary(formatPieceCounts(w), formatPieceCounts(b), totalPieces, phase,
                whiteMatCp, blackMatCp, w[3] >= 2, b[3] >= 2);
    }

    private static String formatPieceCounts(int[] c) {
        String[] singular = {"King", "Queen", "Rook", "Bishop", "Knight", "Pawn"};
        String[] plural = {"Kings", "Queens", "Rooks", "Bishops", "Knights", "Pawns"};
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            if (c[i] == 1) parts.add(singular[i]);
            else if (c[i] > 1) parts.add(c[i] + " " + plural[i]);
        }
        return parts.isEmpty() ? "none" : String.join(", ", parts);
    }

    /**
     * Opening-explorer facts for the prompt. before = explorer answer for the position before the move (database moves),
     * named = nearest named opening after the move (may be null). Returns null when there is nothing useful to say.
     */
    static String openingBlock(Ply ply, OpeningInfo before, OpeningInfo named) {
        if (before == null && (named == null || !named.named())) return null;
        StringBuilder s = new StringBuilder();
        s.append("=== OPENING DATABASE (Lichess games, ratings 1600-2000, rapid and classical; counts are games) ===\n");
        if (named != null && named.named()) s.append("Opening after the move: ").append(named.label()).append('\n');
        else s.append("Opening after the move: no named opening in the database\n");
        s.append("The game is still within the first ").append(OpeningExplorerClient.BOOK_PLIES).append(" half-moves, i.e. opening theory.\n");
        if (before != null && !before.moves.isEmpty()) {
            s.append("Top database moves in the position BEFORE the move (White wins / draws / Black wins):\n");
            int i = 1;
            for (OpeningInfo.DbMove m : before.top(3)) {
                s.append(String.format(Locale.ROOT, "  %d. %s: %,d games (W %,d / D %,d / B %,d)%n", i++, m.san(), m.total(), m.white(), m.draws(), m.black()));
            }
            OpeningInfo.DbMove played = before.find(playedUci(ply));
            if (played != null) {
                double share = before.total() == 0 ? 0 : played.total() * 100.0 / before.total();
                s.append(String.format(Locale.ROOT, "The move played, %s, IS a database move: %,d games, %.1f%% of the games in this position (W %,d / D %,d / B %,d).%n",
                        played.san(), played.total(), share, played.white(), played.draws(), played.black()));
            } else {
                s.append("The move played is NOT among the database's most played moves here.\n");
            }
        }
        return s.toString();
    }

    private static String playedUci(Ply ply) { return ply.before.uci(ply.move); }

    private static String afterEval(Position a, Analysis a1) {
        if (a1 != null && !a1.lines.isEmpty()) return Analysis.fmt(a1.whiteScore());
        if (a.inCheck(a.white)) return a.white ? "-M0 (checkmate)" : "+M0 (checkmate)";
        return "+0.00 (game over, draw)";
    }

    static String stripFormatting(String reply) {
        return TAG.matcher(reply).replaceAll("").replaceAll("\\n{3,}", "\n\n").replace("**", "").trim();
    }

    /** Strip tags from Gemini's reply, validate their moves legally, fall back to engine lines if none survive. */
    static Parsed parse(String reply, Ply ply) {
        List<Sim> sims = new ArrayList<>();
        Matcher m = TAG.matcher(reply);
        while (m.find() && sims.size() < 3) {
            List<String> ucis = new ArrayList<>();
            for (String t : m.group(1).trim().split("\\s+")) {
                if (!t.isEmpty()) ucis.add(t.toLowerCase(Locale.ROOT));
            }
            Sim sim = Sim.build(m.group(2).trim(), ply.before, ply.after, ucis);
            if (sim != null) sims.add(sim);
        }
        String text = stripFormatting(reply);
        if (sims.isEmpty()) {
            Analysis a0 = ply.aBefore, a1 = ply.aAfter;
            if (a1 != null && !a1.lines.isEmpty()) {
                Sim s = Sim.build("Engine's continuation after move", ply.before, ply.after, a1.top().pv);
                if (s != null) sims.add(s);
            }
            if (a0 != null && !a0.lines.isEmpty()) {
                Sim s = Sim.build("Engine's best plan instead", ply.before, ply.after, a0.top().pv);
                if (s != null) sims.add(s);
            }
        }
        return new Parsed(text, sims);
    }
}