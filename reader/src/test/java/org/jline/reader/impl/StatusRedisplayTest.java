/*
 * Copyright (c) the original author(s).
 *
 * This software is distributable under the BSD license. See the terms of the
 * BSD license in the documentation provided with this software.
 *
 * https://opensource.org/licenses/BSD-3-Clause
 */
package org.jline.reader.impl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.utils.AttributedString;
import org.jline.utils.Status;
import org.jline.utils.VirtualTerminal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Resizing while a status bar is attached and text sits in the edit buffer.
 *
 * <p>{@link LineReaderImpl#handleSignal(Terminal.Signal)} takes two different paths for a size
 * change. Without a status bar it reflows the <em>existing</em> {@code Display} model
 * ({@code display.resize(size)}) and emits nothing, because the terminal has already reflowed the
 * prompt itself. With a status bar it calls {@code doDisplay()}, which replaces the model with a
 * brand-new {@link org.jline.utils.Display} — one that believes the screen is empty. The following
 * redisplay therefore paints the prompt and the buffer as new content instead of as a diff, once per
 * size event. A single window drag emits many of those, so the prompt ends up drawn a dozen times.
 */
class StatusRedisplayTest {

    private static final int COLS = 40;
    private static final int ROWS = 10;

    /** How many size events one window drag is worth. */
    private static final int DRAG_STEPS = 20;

    private String screen(VirtualTerminal terminal) {
        Size size = terminal.getSize();
        long[] dump = terminal.dump();
        StringBuilder sb = new StringBuilder();
        for (int row = 0; row < size.getRows(); row++) {
            for (int col = 0; col < size.getColumns(); col++) {
                sb.append((char) dump[col + size.getColumns() * row]);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    private List<AttributedString> bar() {
        return Arrays.asList(
                new AttributedString("---------------"),
                new AttributedString("... waiting for input ..."),
                new AttributedString("[state]"));
    }

    private String dragWithTextInTheBuffer(VirtualTerminal terminal, boolean withStatus) throws Exception {
        Status status = Status.getStatus(terminal);
        if (withStatus) {
            status.update(bar());
        }
        terminal.flush();

        LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
        Thread reading = new Thread(() -> reader.readLine("> "));
        reading.setDaemon(true);
        reading.start();
        Thread.sleep(200);

        terminal.processInputBytes("Hallo".getBytes(StandardCharsets.UTF_8));
        Thread.sleep(150);

        // A drag reports a new size per step, all of them while "Hallo" is in the buffer.
        for (int cols = COLS + 1; cols <= COLS + DRAG_STEPS; cols++) {
            terminal.resizeScreen(cols, ROWS);
            terminal.raise(Terminal.Signal.WINCH);
            Thread.sleep(30);
        }
        terminal.flush();
        Thread.sleep(100);

        String drawn = screen(terminal);
        terminal.processInputBytes(new byte[] {(byte) 13});
        reading.join(2000);
        return drawn;
    }

    @Test
    void resizingWithAStatusBarDrawsThePromptOnce() throws Exception {
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            String drawn = dragWithTextInTheBuffer(terminal, true);
            assertEquals(1, occurrences(drawn, "> Hallo"), "prompt and buffer drawn more than once:\n" + drawn);
        }
    }

    @Test
    void resizingWithAStatusBarOnWindowsDrawsThePromptOnce() throws Exception {
        // windows-vtp has no cursor_up/scroll_reverse, so the repeats land side by side on one
        // logical line rather than stacked -- the shape this was reported as.
        try (VirtualTerminal terminal =
                new VirtualTerminal("test", "windows-vtp", StandardCharsets.UTF_8, COLS, ROWS)) {
            String drawn = dragWithTextInTheBuffer(terminal, true);
            assertEquals(1, occurrences(drawn, "> Hallo"), "prompt and buffer drawn more than once:\n" + drawn);
        }
    }

    @Test
    void resizingWithoutAStatusBarDrawsThePromptOnce() throws Exception {
        // The control: the same drag on the path that reflows the existing model instead of
        // replacing it. If this passes while the two above fail, the status branch is the cause.
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            String drawn = dragWithTextInTheBuffer(terminal, false);
            assertEquals(1, occurrences(drawn, "> Hallo"), "prompt and buffer drawn more than once:\n" + drawn);
        }
    }

    /** A terminal whose screen buffer is wider than its window, as a Windows console reports. */
    private static final class WideBuffer extends VirtualTerminal {
        static final int EXTRA = 40;

        WideBuffer(String type, int cols, int rows) throws IOException {
            super("test", type, StandardCharsets.UTF_8, cols, rows);
        }

        @Override
        public Size getBufferSize() {
            Size window = getSize();
            return Size.of(window.getColumns() + EXTRA, window.getRows());
        }
    }

    @Test
    void aStatusBarIsSizedByTheWindowAndNotByTheBuffer() throws Exception {
        // getBufferSize() is documented for line editing, where a buffer wider than the window is
        // what avoids a wrap. A pinned region is positioned in window rows, so sizing it by the
        // buffer pads every row past the right edge: each one wraps onto a second screen line and the
        // rows below are pushed off. On Windows the two differ as a matter of course (srWindow vs
        // dwSize), which is where this shows up.
        try (WideBuffer terminal = new WideBuffer("windows-vtp", COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(bar());
            terminal.flush();

            LineReader reader = LineReaderBuilder.builder().terminal(terminal).build();
            Thread reading = new Thread(() -> reader.readLine("> "));
            reading.setDaemon(true);
            reading.start();
            Thread.sleep(200);

            terminal.processInputBytes("Hallo".getBytes(StandardCharsets.UTF_8));
            Thread.sleep(150);

            terminal.resizeScreen(COLS + 4, ROWS);
            terminal.raise(Terminal.Signal.WINCH);
            Thread.sleep(150);
            terminal.flush();

            String drawn = screen(terminal);
            String[] rows = drawn.split("\n", -1);
            assertEquals(
                    "[state]",
                    rows[ROWS - 1].trim(),
                    "the last status row belongs on the last window row:\n" + drawn);
            assertEquals(
                    "... waiting for input ...",
                    rows[ROWS - 2].trim(),
                    "the activity row must not be shifted by the buffer width:\n" + drawn);

            terminal.processInputBytes(new byte[] {(byte) 13});
            reading.join(2000);
        }
    }
}
