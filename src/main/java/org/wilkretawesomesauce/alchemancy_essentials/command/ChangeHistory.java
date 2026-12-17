package org.wilkretawesomesauce.alchemancy_essentials.command;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

final class ChangeHistory {
    private static final int MAX_HISTORY = 100;
    private static final Deque<Change> UNDO = new ArrayDeque<>();
    private static final Deque<Change> REDO = new ArrayDeque<>();

    private ChangeHistory() {
    }

    record Change(String description, Runnable undo, Runnable redo) {
    }

    static void push(Change change) {
        UNDO.push(change);
        while (UNDO.size() > MAX_HISTORY)
            UNDO.removeLast();
        REDO.clear();
    }

    static Change undo() {
        if (UNDO.isEmpty())
            return null;

        Change change = UNDO.pop();
        change.undo().run();
        REDO.push(change);
        return change;
    }

    static Change redo() {
        if (REDO.isEmpty())
            return null;

        Change change = REDO.pop();
        change.redo().run();
        UNDO.push(change);
        return change;
    }

    // Oldest first.
    static List<Change> chronological() {
        List<Change> reversed = List.copyOf(UNDO);
        return reversed.reversed();
    }
}
