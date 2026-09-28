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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A status block on a screen that something else has changed.
 *
 * <p>{@code update} and {@code redraw} are diffs: they compare the lines they are given against the
 * lines last written and emit only the difference. That is right as long as nothing else writes to the
 * screen, and terminals do — Windows reflows its screen buffer when the window is widened, joining rows
 * it had marked as wrapped, which is every status row because each one is padded to the last column. The
 * status object is never told, so its idea of the screen still matches what it wrote and every later
 * update emits nothing: the damage stays on screen for the rest of the session.
 *
 * <p>These tests state both halves. The first two are the diff, asserted deliberately as its consequence
 * rather than as a defect — a diff that skips an unchanged block is what makes a redraw on every keystroke
 * affordable. The third is {@code repaint()}, which is the way out.
 */
class StatusRepaintTest {

    private static final int COLS = 40;
    private static final int ROWS = 10;

    private String getRow(VirtualTerminal terminal, int row) {
        Size size = terminal.getSize();
        long[] screen = terminal.dump();
        StringBuilder sb = new StringBuilder();
        for (int col = 0; col < size.getColumns(); col++) {
            sb.append((char) screen[col + size.getColumns() * row]);
        }
        return sb.toString();
    }

    private List<AttributedString> block() {
        return Arrays.asList(
                new AttributedString("-".repeat(COLS - 1)),
                new AttributedString("working"),
                new AttributedString("[state]"));
    }

    /**
     * Overwrite the rule row without telling the status object, the way a terminal's own reflow does.
     *
     * <p>The cursor is saved and restored around it: a reflow changes content, and leaving the cursor
     * elsewhere would be a different thing to test.
     */
    private void damageTheRuleRowBehindItsBack(VirtualTerminal terminal) {
        terminal.writer().print("\u001b7\u001b[" + (ROWS - 2) + ";1H" + "JUNK" + "\u001b8");
        terminal.flush();
    }

    @Test
    void anUpdateWithUnchangedLinesLeavesDamageOnScreen() throws IOException {
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(block());
            terminal.flush();
            damageTheRuleRowBehindItsBack(terminal);

            status.update(block());
            terminal.flush();

            // Note what the row reads: "JUNK" followed by the REST of the rule. Only the four columns the
            // damage covered are wrong, and the diff writes none of them back, because the lines it is
            // handed are the lines it believes are already there.
            assertTrue(
                    getRow(terminal, ROWS - 3).startsWith("JUNK"),
                    "the diff writes nothing, so the damage stays: " + getRow(terminal, ROWS - 3).trim());
        }
    }

    @Test
    void aRedrawLeavesDamageOnScreenToo() throws IOException {
        // redraw() is update(lines) under another name, and the name is what misleads. It is called from
        // LineReaderImpl.redisplay() on every keystroke, where a diff is exactly what is wanted.
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(block());
            terminal.flush();
            damageTheRuleRowBehindItsBack(terminal);

            status.redraw();
            terminal.flush();

            assertTrue(
                    getRow(terminal, ROWS - 3).startsWith("JUNK"),
                    "redraw is a diff as well: " + getRow(terminal, ROWS - 3).trim());
        }
    }

    @Test
    void aRepaintPutsEveryReservedRowBackWithoutScrollingAnything() throws IOException {
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(block());
            terminal.flush();
            damageTheRuleRowBehindItsBack(terminal);

            status.repaint();
            terminal.flush();

            assertEquals("-".repeat(COLS - 1), getRow(terminal, ROWS - 3).trim(), "the rule row is back");
            assertEquals("working", getRow(terminal, ROWS - 2).trim(), "the activity row is still right");
            assertEquals("[state]", getRow(terminal, ROWS - 1).trim(), "and so is the state row");
            // Nothing was scrolled: the rows above the block are still empty. reset() would have forgotten
            // the scroll region, and the update after it would have grown the status area by scrolling the
            // screen -- which leaves the old rows ABOVE the block instead of clearing them.
            for (int row = 0; row < ROWS - 3; row++) {
                assertEquals("", getRow(terminal, row).trim(), "row " + row + " is untouched");
            }
        }
    }

    @Test
    void makingTheWindowNarrowerDoesNotEraseWhatIsAboveTheBar() throws IOException {
        // The rows above the bar belong to whoever wrote them. resize(Size) clears a band when the geometry
        // changes, and it used to pull the start of that band upwards by
        // (ceil(oldColumns / columns) - 1) * statusLines rows "to account for wrapped status lines" -- for a
        // halved window with a three-row bar, six rows above the bar, straight through the application's own
        // output. It is unnecessary as well as wrong: a status row is padded to one column less than the width
        // and cannot wrap at all.
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(block());
            terminal.flush();
            terminal.writer().print("7[4;1HKEEP-ME-4[5;1HKEEP-ME-5[6;1HKEEP-ME-68");
            terminal.flush();

            terminal.resizeScreen(COLS / 2, ROWS);
            status.resize(terminal.getSize());
            terminal.flush();

            for (int row = 4; row <= 6; row++) {
                assertTrue(
                        getRow(terminal, row - 1).startsWith("KEEP-ME-" + row),
                        "row " + (row - 1) + " was erased: \"" + getRow(terminal, row - 1) + "\"");
            }
        }
    }

    @Test
    void aRepaintOfAnEmptyBlockIsNotAnError() throws IOException {
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);

            status.repaint();
            terminal.flush();

            assertNotEquals(null, status, "a repaint before anything was ever shown does nothing");
        }
    }
}
