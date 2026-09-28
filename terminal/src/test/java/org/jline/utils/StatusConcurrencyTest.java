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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.jline.terminal.Size;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A status bar updated from one thread while another resizes it.
 *
 * <p>{@link Status} keeps its rendered state in a {@link Display} whose {@code oldLines} is an
 * {@link ArrayList}. {@code update(...)} replaces the entries in it while {@code resize(...)} iterates
 * them through {@link AttributedString#join}, and neither is synchronized — so the two throw
 * {@link java.util.ConcurrentModificationException} against each other. Both calls are reachable from
 * different threads by design: an application that keeps a status bar current updates it from its own
 * thread, while {@code LineReaderImpl.handleSignal} resizes it from whichever thread delivers the size
 * change (on Windows, the console input pump).
 *
 * <p>The consequence is worse than the exception. Raised on the pump thread it ends that thread, so no
 * further size change is ever reported and the bar keeps the width it had — and a bar wider than its
 * window wraps, which costs a second screen line and puts everything in the reserved region one row
 * out of place.
 */
class StatusConcurrencyTest {

    private static final int COLS = 100;
    private static final int ROWS = 12;
    private static final long DURATION_MILLIS = 1500;

    private List<AttributedString> bar(int columns) {
        return Arrays.asList(
                new AttributedString("-".repeat(Math.max(10, columns - 1))),
                new AttributedString("working"),
                new AttributedString("[state]"));
    }

    @Test
    void updatingAStatusBarWhileItIsResizedDoesNotThrow() throws Exception {
        List<Throwable> thrown = Collections.synchronizedList(new ArrayList<>());
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(bar(COLS));
            terminal.flush();

            Thread updater = new Thread(() -> {
                long deadline = System.currentTimeMillis() + DURATION_MILLIS;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        status.update(bar(terminal.getSize().getColumns()));
                    } catch (RuntimeException e) {
                        thrown.add(e);
                        return;
                    }
                }
            });
            updater.setDaemon(true);
            updater.start();

            long deadline = System.currentTimeMillis() + DURATION_MILLIS;
            boolean wide = false;
            while (System.currentTimeMillis() < deadline) {
                wide = !wide;
                int columns = wide ? COLS : COLS - 7;
                terminal.resizeScreen(columns, ROWS);
                try {
                    status.resize(Size.of(columns, ROWS));
                } catch (RuntimeException e) {
                    thrown.add(e);
                    break;
                }
                Thread.sleep(5);
            }
            updater.join(3000);

            assertTrue(thrown.isEmpty(), "status update raced its own resize: " + thrown);
        }
    }

    @Test
    void updatingAStatusBarFromTwoThreadsDoesNotThrow() throws Exception {
        // The simpler half: two writers, no resize. Same unsynchronized state, and an application with a
        // spinner plus a state row has two natural sources of updates.
        List<Throwable> thrown = Collections.synchronizedList(new ArrayList<>());
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(bar(COLS));
            terminal.flush();

            List<Thread> writers = new ArrayList<>();
            for (int writer = 0; writer < 3; writer++) {
                Thread thread = new Thread(() -> {
                    long deadline = System.currentTimeMillis() + DURATION_MILLIS;
                    while (System.currentTimeMillis() < deadline) {
                        try {
                            status.update(bar(COLS));
                        } catch (RuntimeException e) {
                            thrown.add(e);
                            return;
                        }
                    }
                });
                thread.setDaemon(true);
                writers.add(thread);
            }
            writers.forEach(Thread::start);
            for (Thread thread : writers) {
                thread.join(4000);
            }

            assertTrue(thrown.isEmpty(), "concurrent status updates threw: " + thrown);
        }
    }

    @Test
    void aStatusBarCanBeBuiltWhileAnotherThreadUpdatesIt() throws IOException {
        // A sanity case that must keep working with the synchronization in place: nothing here contends,
        // so it pins that the lock does not deadlock a plain sequence of calls.
        try (VirtualTerminal terminal = new VirtualTerminal("test", "xterm", StandardCharsets.UTF_8, COLS, ROWS)) {
            Status status = Status.getStatus(terminal);
            status.update(bar(COLS));
            status.resize(Size.of(COLS - 10, ROWS));
            status.redraw();
            status.hide();
            status.update(bar(COLS - 10));
            terminal.flush();
            assertTrue(status.size() > 0, "the bar is still there");
        }
    }
}
