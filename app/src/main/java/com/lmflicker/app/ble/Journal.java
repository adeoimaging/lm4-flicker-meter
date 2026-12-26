package com.lmflicker.app.ble;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Журнал связи: последние события, чтобы разбирать сбои на конкретном приборе. */
public final class Journal {
    /** Больше через «Поделиться» Android не передаст. */
    private static final int LIMIT = 120_000;
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
    private int size;

    public synchronized void add(String text) {
        String line = time.format(new Date()) + "  " + text;
        lines.add(line);
        size += line.length() + 1;
        while (size > LIMIT) size -= lines.removeFirst().length() + 1;
    }

    public synchronized String text() { return String.join("\n", lines); }
}
