/*
 * Copyright (c) the original author(s).
 *
 * This software is distributable under the BSD license. See the terms of the
 * BSD license in the documentation provided with this software.
 *
 * https://opensource.org/licenses/BSD-3-Clause
 */
package org.jline.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.AbstractTerminal;
import org.jline.utils.InfoCmp.Capability;

/**
 * Manages a status bar at the bottom of the terminal.
 *
 * <p>
 * The Status class provides functionality for displaying and managing a status bar
 * at the bottom of the terminal. It allows applications to show persistent status
 * information to the user while still using the rest of the terminal for normal
 * input and output.
 * </p>
 *
 * <p>
 * Key features include:
 * </p>
 * <ul>
 *   <li>Support for multiple status lines</li>
 *   <li>Styled text with ANSI colors and attributes</li>
 *   <li>Automatic resizing based on terminal dimensions</li>
 *   <li>Optional border between main display and status area</li>
 *   <li>Ability to temporarily suspend the status display</li>
 * </ul>
 *
 * <p>
 * The status bar is particularly useful for displaying persistent information such as:
 * </p>
 * <ul>
 *   <li>Application mode or state</li>
 *   <li>Current file or context</li>
 *   <li>Key bindings or available commands</li>
 *   <li>Error messages or notifications</li>
 * </ul>
 *
 * <p>
 * This class is used by various JLine components to provide status information
 * to the user without disrupting the main terminal interaction.
 * </p>
 */
public class Status {

    protected final Terminal terminal;
    protected final boolean supported;
    protected boolean suspended = false;
    protected AttributedString borderString;
    protected int border = 0;
    protected Display display;
    protected List<AttributedString> lines = Collections.emptyList();
    protected int scrollRegion;

    public static Status getStatus(Terminal terminal) {
        return getStatus(terminal, true);
    }

    public static Optional<Status> getExistingStatus(Terminal terminal) {
        return Optional.ofNullable(getStatus(terminal, false));
    }

    public static Status getStatus(Terminal terminal, boolean create) {
        return terminal instanceof AbstractTerminal ? ((AbstractTerminal) terminal).getStatus(create) : null;
    }

    @SuppressWarnings("this-escape")
    public Status(Terminal terminal) {
        this.terminal = Objects.requireNonNull(terminal, "terminal can not be null");
        this.supported = terminal.getStringCapability(Capability.change_scroll_region) != null
                && terminal.getStringCapability(Capability.save_cursor) != null
                && terminal.getStringCapability(Capability.restore_cursor) != null
                && terminal.getStringCapability(Capability.cursor_address) != null
                && isValid(terminal.getSize());
        if (supported) {
            display = new MovingCursorDisplay(terminal);
            resize();
            display.reset();
            scrollRegion = display.rows - 1;
        }
    }

    private boolean isValid(Size size) {
        return size.getRows() > 0 && size.getRows() < 1000 && size.getColumns() > 0 && size.getColumns() < 1000;
    }

    public void close() {
        if (supported) {
            terminal.puts(Capability.save_cursor);
            terminal.puts(Capability.change_scroll_region, 0, display.rows - 1);
            terminal.puts(Capability.restore_cursor);
            terminal.flush();
        }
    }

    public void setBorder(boolean border) {
        this.border = border ? 1 : 0;
    }

    public synchronized void resize() {
        resize(terminal.getSize());
    }

    /**
     * Resize the status display to the provided terminal character-grid size and adjust terminal state accordingly.
     *
     * <p>If the status feature is supported and the supplied size is valid, this updates the internal display
     * dimensions, recomputes and applies the scroll region reserved for the status area, and clears any leftover
     * status output that may remain after the resize. The terminal cursor position is preserved across these changes.
     * If the status feature is not supported or the size is invalid, this method is a no-op.
     *
     * @param size the new terminal character-grid size to apply
     */
    public synchronized void resize(Size size) {
        if (supported && isValid(size)) {
            int oldRows = display.rows;
            int oldColumns = display.columns;

            display.resize(size);

            // Only process if the character grid size actually changed
            if (display.rows != oldRows || display.columns != oldColumns) {
                int oldScrollRegion = scrollRegion;
                display.reset();
                int newRows = display.rows;

                // Compute the scroll region that update() will expect, accounting
                // for the current status lines and border. This prevents update()
                // from entering the "growing" branch and scrolling content up
                // unnecessarily — the status bar was already present before resize.
                int effectiveLines = size(lines);
                scrollRegion = Math.max(0, newRows - 1 - effectiveLines);

                // Use a single save/restore to preserve cursor position across
                // both cleanup and scroll region changes. change_scroll_region
                // moves cursor to (0,0) on most terminals (DECSTBM spec).
                terminal.puts(Capability.save_cursor);

                // Clean up old status bar remnants:
                // - When width decreases, old padded status text wraps to extra
                //   lines above the status area during terminal reflow.
                // - When height increases, old status lines remain at old position.
                int clearStart = scrollRegion + 1;
                if (newRows > oldRows && oldScrollRegion < oldRows - 1) {
                    clearStart = Math.min(clearStart, oldScrollRegion + 1);
                }
                if (effectiveLines > 0) {
                    // When the terminal height shrinks, some terminal emulators
                    // preserve the old bottom status line just above the new
                    // status area.  Clear one status-height band above the
                    // status area so the next redraw does not leave duplicates.
                    if (newRows < oldRows) {
                        clearStart = Math.min(clearStart, Math.max(0, scrollRegion + 1 - effectiveLines));
                    }
                    // NOT adjusted for "wrapped status lines" when the width decreased. That compensation
                    // pulled the start of this clearing band upwards by
                    // (ceil(oldColumns / columns) - 1) * statusLines rows, which for a halved window with a
                    // three-row bar is SIX rows above the bar -- straight through the application's own
                    // output. Measured on an interpreted screen: halving the width of a 100-column window
                    // erased two of the three answers that were on it, which is exactly the report "after
                    // making it narrower I cannot see it any more".
                    //
                    // It is not merely too eager, it is unnecessary: a status row is padded to one column
                    // less than the width and can no longer wrap at all (see the padding in update()), so
                    // there are no extra rows for it to have wrapped into. The rows above the bar belong to
                    // whoever wrote them and are never this object's to clear.
                    for (int row = clearStart; row < newRows; row++) {
                        terminal.puts(Capability.cursor_address, row, 0);
                        terminal.puts(Capability.clr_eol);
                    }
                }

                // Set the scroll region to match what update() expects.
                // The terminal emulator resets it to full screen on resize,
                // so we must re-establish the restricted region here.
                terminal.puts(Capability.change_scroll_region, 0, scrollRegion);
                terminal.puts(Capability.restore_cursor);
            }
        }
    }

    public synchronized void reset() {
        if (supported) {
            display.reset();
            scrollRegion = display.rows;
            terminal.puts(Capability.change_scroll_region, 0, scrollRegion);
        }
    }

    public synchronized void redraw() {
        if (suspended) {
            return;
        }
        update(lines);
    }

    /**
     * Draws the status lines again, without assuming anything about what is on screen.
     *
     * <p>{@link #redraw()} and {@link #update(List)} are <em>diffs</em>: they compare the lines they are
     * given with the lines that were last written and emit only the difference. That is right as long as
     * nothing else changes the screen — and terminals do. Windows reflows its screen buffer when the window
     * is widened, joining rows it had marked as wrapped, which is every status row, because each one is
     * padded to the last column. The status object is not told, so its idea of the screen still matches what
     * it wrote, every later {@code update} computes an empty diff and emits nothing, and the joined rows stay
     * on screen for the rest of the session. An application that notices such a thing — or simply cannot rule
     * it out, for instance after the window has been resized — has no way to ask for a repaint: {@link
     * #reset()} clears the model but also forgets the scroll region, so the next {@code update} believes it
     * has to grow the status area and scrolls the screen to make room.
     *
     * <p>This method clears the model and nothing else, so the following write covers every reserved row and
     * the scroll region stays as it is. It is deliberately <b>not</b> what {@code redraw()} does: that one is
     * called from {@code LineReaderImpl.redisplay()} on every keystroke, where a diff is exactly what is
     * wanted.
     */
    public synchronized void repaint() {
        if (suspended) {
            return;
        }
        display.reset();
        update(lines);
    }

    public synchronized void hide() {
        update(Collections.emptyList());
    }

    public synchronized void update(List<AttributedString> lines) {
        update(lines, true);
    }

    private final AttributedString ellipsis =
            new AttributedStringBuilder().append("…", AttributedStyle.INVERSE).toAttributedString();

    /**
     * Returns <code>true</code> if the cursor may be misplaced and should
     * be updated.
     */
    public synchronized void update(List<AttributedString> lines, boolean flush) {
        if (!supported) {
            return;
        }
        this.lines = new ArrayList<>(lines);
        if (suspended) {
            return;
        }

        lines = new ArrayList<>(lines);
        // add border
        int rows = display.rows;
        int columns = display.columns;
        if (border == 1 && !lines.isEmpty() && rows > 1) {
            lines.add(0, getBorderString(columns));
        }
        // Trim or complete the lines to the width that is safe to write, which is one column short of the
        // terminal's -- never the full width.
        //
        // Writing the last column is what makes a status row WRAP when the reported width is not the screen's
        // real width, and a window being dragged reports a width before it has applied it. A wrapped row takes
        // two screen rows where the bar reserves one, so the bar's last row wraps past the bottom of the
        // screen and SCROLLS it: the bar moves up and leaves a copy of itself above, one per bad render.
        // Measured on a screen reporting eight columns more than it has: the state row came out with its first
        // eight characters replaced by spaces. Reported from a Windows console as a screen carrying several
        // complete bars at different widths, with some rules ending in the ellipsis below.
        //
        // Leaving the last column alone costs nothing now that every row is addressed rather than reached by
        // wrapping (see addressesEveryRow) -- the padding no longer has to reach the margin for the next row to
        // start in the right place. It also stops the terminal from marking the row as wrapped at all, which is
        // what lets a reflow join it to its neighbour when the window is widened.
        int usable = Math.max(1, columns - 1);
        for (int i = 0; i < lines.size(); i++) {
            AttributedString str = lines.get(i);
            if (str.columnLength(terminal) > usable) {
                str = new AttributedStringBuilder(usable)
                        .append(lines.get(i).columnSubSequence(terminal, 0, usable - ellipsis.columnLength(terminal)))
                        .append(ellipsis)
                        .toAttributedString();
            } else if (str.columnLength(terminal) < usable) {
                str = new AttributedStringBuilder(usable)
                        .append(str)
                        .append(' ', usable - str.columnLength(terminal))
                        .toAttributedString();
            }
            lines.set(i, str);
        }

        int newScrollRegion = display.rows - 1 - lines.size();
        // Wrap the entire output cycle in a synchronized update (mode 2026)
        // so that scroll region changes, cursor movements, line clearing,
        // and the display update are rendered atomically without flicker.
        terminal.beginSynchronizedUpdate();
        try {
            // Update the scroll region if needed.
            // Note that settings the scroll region usually moves the cursor, so we need to get ready for
            // that.
            if (newScrollRegion < scrollRegion) {
                // We need to scroll up to grow the status bar
                terminal.puts(Capability.save_cursor);
                terminal.puts(Capability.cursor_address, scrollRegion, 0);
                for (int i = newScrollRegion; i < scrollRegion; i++) {
                    terminal.puts(Capability.cursor_down);
                }
                terminal.puts(Capability.change_scroll_region, 0, newScrollRegion);
                terminal.puts(Capability.restore_cursor);
                for (int i = newScrollRegion; i < scrollRegion; i++) {
                    terminal.puts(Capability.cursor_up);
                }
                scrollRegion = newScrollRegion;
            } else if (newScrollRegion > scrollRegion) {
                terminal.puts(Capability.save_cursor);
                terminal.puts(Capability.change_scroll_region, 0, newScrollRegion);
                terminal.puts(Capability.restore_cursor);
                scrollRegion = newScrollRegion;
            }

            // if the display has more lines, we need to add empty ones to make sure they will be erased
            List<AttributedString> toDraw = new ArrayList<>(lines);
            int nbToDraw = toDraw.size();
            int nbOldLines = display.oldLinesSize();
            if (nbOldLines > nbToDraw) {
                int excess = nbOldLines - nbToDraw;
                terminal.puts(Capability.save_cursor);
                terminal.puts(Capability.cursor_address, display.rows - nbOldLines, 0);
                for (int i = 0; i < excess; i++) {
                    terminal.puts(Capability.clr_eol);
                    if (i < excess - 1) {
                        terminal.puts(Capability.cursor_down);
                    }
                }
                display.removeFirstOldLines(excess);
                terminal.puts(Capability.restore_cursor);
            }
            // update display
            display.update(lines, -1, flush);
        } finally {
            terminal.endSynchronizedUpdate();
        }
    }

    private AttributedString getBorderString(int columns) {
        if (borderString == null || borderString.length() != columns) {
            char borderChar = '─';
            AttributedStringBuilder bb = new AttributedStringBuilder();
            for (int i = 0; i < columns; i++) {
                bb.append(borderChar);
            }
            borderString = bb.toAttributedString();
        }
        return borderString;
    }

    /**
     * The {@code suspend} method is used when a full-screen.
     * If the status was not already suspended, the lines
     * used by the status are cleared during this call.
     */
    public synchronized void suspend() {
        if (!suspended) {
            suspended = true;
        }
    }

    /**
     * The {@code restore()} call is the opposite of {@code suspend()} and
     * will make the status bar be updated again.
     * If the status was suspended, the lines
     * used by the status will be drawn during this call.
     */
    public synchronized void restore() {
        if (suspended) {
            suspended = false;
            update(this.lines);
        }
    }

    public int size() {
        return size(this.lines);
    }

    private int size(List<?> lines) {
        int l = lines.size();
        return l > 0 ? l + border : 0;
    }

    @Override
    public String toString() {
        return "Status[" + "supported=" + supported + ']';
    }

    static class MovingCursorDisplay extends Display {
        protected int firstLine;

        public MovingCursorDisplay(Terminal terminal) {
            super(terminal, false);
        }

        @Override
        public void update(List<AttributedString> newLines, int targetCursorPos, boolean flush) {
            cursorPos = -1;
            firstLine = rows - newLines.size();
            super.update(newLines, targetCursorPos, flush);
            if (cursorPos != -1) {
                terminal.puts(Capability.restore_cursor);
                if (flush) {
                    terminal.flush();
                }
            }
        }

        @Override
        protected void moveVisualCursorTo(int targetPos, List<AttributedString> newLines) {
            initCursor();
            super.moveVisualCursorTo(targetPos, newLines);
        }

        @Override
        protected boolean addressesEveryRow() {
            return true;
        }

        @Override
        protected int moveVisualCursorTo(int i1) {
            initCursor();
            // Every reserved row is ADDRESSED, never reached by letting the previous one wrap. The rows are
            // padded to the width the terminal REPORTS, so on a screen that is wider than that -- a window
            // being dragged reports a width before it has applied it, and a terminal that reflows its buffer
            // changes the screen without saying so -- the padding never reaches the right margin, nothing
            // wraps, and the whole bar lands on one screen row with its overflow spilling into the scrollback
            // above it, where nothing writes again. Measured on a screen reporting eight columns fewer than it
            // has: rule, activity row and state row side by side on one line.
            //
            // EVERY move, not only the ones that land on a row start, and both narrower choices were
            // measured and are wrong. Addressing rows at the top of the update loop makes every update --
            // including one whose content has not changed -- save and restore the cursor, which interleaves
            // with the line reader's own writes and cost the prompt its line (the typed text came out one
            // character per screen row). Addressing only row starts leaves a row that shares a prefix with
            // the one on screen unaddressed, and since relying on the wrap is off, the pending wrap of the
            // row above is then never finished: the state row came out shifted one column, reading
            // " state]" instead of "[state]". Every move being absolute is the only variant where the
            // cursor is where this display believes it is; for a bar of a few rows that is a handful of
            // bytes per update.
            // columns1, NOT columns. The position space this class is handed counts columns + 1 per row --
            // Display's own arithmetic throughout -- so dividing by columns puts row N at column N. Measured
            // on an interpreted screen: rule at column 0, activity row at 1, state row at 2.
            if (columns1 > 0 && cursorAddress(firstLine + i1 / columns1, i1 % columns1)) {
                cursorPos = i1;
                return i1;
            }
            return super.moveVisualCursorTo(i1);
        }

        void initCursor() {
            if (cursorPos == -1) {
                terminal.puts(Capability.save_cursor);
                terminal.puts(Capability.cursor_address, firstLine, 0);
                cursorPos = 0;
            }
        }
    }
}
