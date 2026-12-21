package com.documentplatform.jobs;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** The log lines of one class while a test runs (System.Logger goes to java.util.logging here). */
final class LogCapture extends Handler implements AutoCloseable {

    private final Logger logger;
    private final List<String> lines = new CopyOnWriteArrayList<>();

    LogCapture(Class<?> of) {
        logger = Logger.getLogger(of.getName());
        logger.addHandler(this);
        logger.setLevel(Level.ALL);
    }

    List<String> lines() {
        return lines;
    }

    String all() {
        return String.join("\n", lines);
    }

    @Override
    public void publish(LogRecord r) {
        String text = r.getMessage();
        Object[] p = r.getParameters();
        if (p != null) {
            text = java.text.MessageFormat.format(text, p);
        }
        lines.add(r.getLevel() + " " + text + (r.getThrown() != null ? " THROWN " + r.getThrown() : ""));
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
