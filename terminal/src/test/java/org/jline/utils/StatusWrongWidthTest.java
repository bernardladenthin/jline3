/*
 * Copyright (c) the original author(s).
 *
 * This software is distributable under the BSD license. See the terms of the
 * BSD license in the documentation provided with this software.
 *
 * https://opensource.org/licenses/BSD-3-Clause
 */
package org.jline.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.jline.terminal.Size;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A status block on a screen that is wider than the width the terminal reports.
 *
 * <p>The rows of the status bar are padded to the reported width and written one after another: the
 * second begins on a new screen row only because writing the last column of the first one wrapped. That
 * holds exactly as long as the reported width is the screen's real width — and it is not always. A window
 * being dragged reports a width before it has applied it, and a terminal that reflows its buffer changes
 * the screen without telling anyone. The padding then never reaches the right margin, nothing wraps, and
 * the whole block lands on ONE screen row, side by side, with the overflow spilling past the window into
 * the scrollback, where nothing will ever overwrite it again.
 *
 * <p>Reported from a Windows console as a rule with the activity row cut short beside it, and after a few
 * drags as a screen full of rule fragments at different widths. The block is reserved in rows counted from
 * the bottom, so what collapses lands in the output area — which is why it accumulated instead of being
 * redrawn away.
 */
class StatusWrongWidthTest {

    private static final int SCREEN_COLUMNS = 40;
    private static final int REPORTED_COLUMNS = 32;
    private static final int ROWS = 10;

    /** A screen that is wider than the size it admits to, which is a console mid-drag. */
    private static final class WiderThanItAdmits extends VirtualTerminal {

        WiderThanItAdmits() throws IOException {
            super("test", "xterm", StandardCharsets.UTF_8, SCREEN_COLUMNS, ROWS);
        }

        @Override
        public Size getSize() {
            return Size.of(REPORTED_COLUMNS, ROWS);
        }
    }

    private String getRow(VirtualTerminal terminal, int row) {
        long[] screen = terminal.dump();
        StringBuilder sb = new StringBuilder();
        for (int col = 0; col < SCREEN_COLUMNS; col++) {
            sb.append((char) screen[col + SCREEN_COLUMNS * row]);
        }
        return sb.toString();
    }

    private List<AttributedString> block() {
        return Arrays.asList(
                new AttributedString("-".repeat(REPORTED_COLUMNS - 2)),
                new AttributedString("working"),
                new AttributedString("[state]"));
    }

    @Test
    void everyReservedRowKeepsItsOwnScreenRow() throws IOException {
        try (VirtualTerminal terminal = new WiderThanItAdmits()) {
            Status status = Status.getStatus(terminal);

            status.update(block());
            terminal.flush();

            assertTrue(
                    getRow(terminal, ROWS - 3).startsWith("-".repeat(REPORTED_COLUMNS - 2)),
                    "the rule has its row: " + getRow(terminal, ROWS - 3));
            assertEquals("working", getRow(terminal, ROWS - 2).trim(), "the activity row has its own row");
            assertEquals("[state]", getRow(terminal, ROWS - 1).trim(), "and the state row has its own");
        }
    }

    @Test
    void nothingIsWrittenBesideTheRuleOnItsRow() throws IOException {
        // The signature of the defect, stated as its own assertion because it is what the reports showed:
        // the activity row continuing on the rule's screen row, a few columns to the right.
        try (VirtualTerminal terminal = new WiderThanItAdmits()) {
            Status status = Status.getStatus(terminal);

            status.update(block());
            terminal.flush();

            String ruleRow = getRow(terminal, ROWS - 3);
            assertTrue(!ruleRow.contains("working"), "the activity row is not beside the rule: " + ruleRow);
            assertTrue(!ruleRow.contains("[state]"), "nor is the state row: " + ruleRow);
        }
    }

    @Test
    void everyRowStartsAtColumnZero() throws IOException {
        // Asserted on the raw row rather than on a trimmed one, which is the only way it is visible: every
        // other test here compares trimmed text, and a row shifted a column or two to the right passes all
        // of them. It took an interpreted screen in a downstream project to see it -- rule at column 0,
        // activity row at column 1, state row at column 2, one column per row -- from a cursor address
        // computed with `columns` where this class counts positions in `columns + 1`.
        try (VirtualTerminal terminal = new WiderThanItAdmits()) {
            Status status = Status.getStatus(terminal);

            status.update(block());
            terminal.flush();

            for (int row = ROWS - 3; row < ROWS; row++) {
                String text = getRow(terminal, row);
                assertEquals(
                        text.trim().charAt(0),
                        text.charAt(0),
                        "row " + row + " starts at column zero: \"" + text + "\"");
            }
        }
    }

    /** A screen NARROWER than the size it admits to, which is the other half of a console mid-drag. */
    private static final class NarrowerThanItAdmits extends VirtualTerminal {

        NarrowerThanItAdmits() throws IOException {
            super("test", "xterm", StandardCharsets.UTF_8, SCREEN_COLUMNS, ROWS);
        }

        @Override
        public Size getSize() {
            // ONE column, which is the lag a console being dragged actually shows. A larger overshoot cannot
            // be absorbed by anything built from a reported width, and a test for it would be a wish.
            return Size.of(SCREEN_COLUMNS + 1, ROWS);
        }
    }

    @Test
    void aReportedWidthOneColumnTooLARGEDoesNotWrapTheBottomRow() throws IOException {
        // The dangerous direction, and the reason the rows are padded one column short. A row padded to a width
        // the screen does not have WRAPS: it takes two screen rows where the bar reserves one, and the bar's
        // LAST row then wraps past the bottom of the screen, which scrolls it -- the bar moves up and leaves a
        // copy of itself above. One per bad render, which is how a Windows console ends up carrying several
        // complete bars at different widths after a few drags.
        try (VirtualTerminal terminal = new NarrowerThanItAdmits()) {
            Status status = Status.getStatus(terminal);

            status.update(block());
            terminal.flush();

            assertEquals("[state]", getRow(terminal, ROWS - 1).trim(), "the state row is whole");
            assertEquals(
                    "[state]".charAt(0),
                    getRow(terminal, ROWS - 1).charAt(0),
                    "and it starts at column zero rather than being pushed right by a wrap");
            assertEquals("working", getRow(terminal, ROWS - 2).trim(), "the activity row is whole");
            for (int row = 0; row < ROWS - 3; row++) {
                assertEquals("", getRow(terminal, row).trim(), "row " + row + " carries no copy of the bar");
            }
        }
    }

    @Test
    void theRowsAboveTheBlockStayEmpty() throws IOException {
        // The other half of the report, and the reason it accumulated: whatever the collapse pushes past the
        // window's width does not vanish, it lands in the output area ABOVE the reserved rows, where nothing
        // writes again. After a dozen drags that is a screen full of rule fragments.
        try (VirtualTerminal terminal = new WiderThanItAdmits()) {
            Status status = Status.getStatus(terminal);

            status.update(block());
            terminal.flush();

            for (int row = 0; row < ROWS - 3; row++) {
                assertEquals("", getRow(terminal, row).trim(), "row " + row + " is above the block and empty");
            }
        }
    }
}
