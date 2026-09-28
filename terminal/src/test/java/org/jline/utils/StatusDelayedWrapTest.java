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
 * A status block on a terminal whose entry declares {@code am} without {@code xenl}.
 *
 * <p>Without {@code eat_newline_glitch} the display compensates for a terminal that wraps as soon as
 * the last column is written, and on the bottom row it additionally avoids that cell altogether
 * (issue #2206). The two together misplace the last status row by one column, so its first character
 * is lost — reproducible with a single update, no resize and no line reader involved. Windows'
 * virtual-terminal processing does delay the wrap like any other VT, so its entry has to say so.
 */
class StatusDelayedWrapTest {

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

    private void assertBlockRendersWhole(String type) throws IOException {
        try (VirtualTerminal terminal = new VirtualTerminal("test", type, StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(block());
            terminal.flush();

            assertTrue(getRow(terminal, ROWS - 3).startsWith("-".repeat(COLS - 1)), type + ": rule row");
            assertEquals("working", getRow(terminal, ROWS - 2).trim(), type + ": activity row");
            // The row most easily lost: the bottom one, whose last cell the display avoids.
            assertEquals("[state]", getRow(terminal, ROWS - 1).trim(), type + ": state row");
        }
    }

    @Test
    void aStatusBlockRendersWholeOnWindowsVirtualTerminalProcessing() throws IOException {
        assertBlockRendersWhole("windows-vtp");
    }

    @Test
    void aStatusBlockRendersWholeOnXterm() throws IOException {
        // The control: the same block on an entry that declares xenl.
        assertBlockRendersWhole("xterm");
    }

    @Test
    void repeatedRedrawsDoNotShiftTheBlock() throws IOException {
        // What a spinner does: redraw the same block many times over, without resizing anything.
        try (VirtualTerminal terminal = new VirtualTerminal("test", "windows-vtp", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            String spinner = "|/-\\";
            for (int at = 0; at < 20; at++) {
                status.update(Arrays.asList(
                        new AttributedString("-".repeat(COLS - 1)),
                        new AttributedString(spinner.charAt(at % 4) + " working"),
                        new AttributedString("[state]")));
                terminal.flush();
            }
            assertEquals("[state]", getRow(terminal, ROWS - 1).trim(), "state row after repeated redraws");
        }
    }
}
