package org.ymiros.thor;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Small QMP client for the QEMU monitor socket.
 *
 * The launcher uses it to take screen dumps and to send key and stylus
 * events. One reader thread parses JSON lines and wakes the caller that waits
 * for a command result.
 */
final class QemuMonitor {
    private static final long COMMAND_TIMEOUT_MS = 10000;

    private final LocalSocket socket;
    private final BufferedReader reader;
    private final BufferedWriter writer;
    private final Map<String, Pending> pending = new HashMap<>();
    private final Thread readerThread;
    private int nextId = 1;
    private volatile boolean closed;

    private static final class Pending {
        JSONObject response;
        String error;
        boolean done;
    }

    private QemuMonitor(LocalSocket socket) throws IOException {
        this.socket = socket;
        this.reader = new BufferedReader(new InputStreamReader(
                socket.getInputStream(), StandardCharsets.UTF_8));
        this.writer = new BufferedWriter(new OutputStreamWriter(
                socket.getOutputStream(), StandardCharsets.UTF_8));
        this.readerThread = new Thread(this::readLoop, "qmp-reader");
        this.readerThread.setDaemon(true);
        this.readerThread.start();
    }

    static QemuMonitor connect(String path) throws IOException {
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(
                    path, LocalSocketAddress.Namespace.FILESYSTEM));
            QemuMonitor monitor = new QemuMonitor(socket);
            monitor.command("qmp_capabilities", null);
            return monitor;
        } catch (IOException error) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw error;
        }
    }

    /** Sends one command and waits for its result. */
    JSONObject command(String execute, JSONObject arguments) throws IOException {
        String id;
        synchronized (this) {
            if (closed) {
                throw new IOException("QMP monitor is closed");
            }
            id = "c" + nextId++;
        }
        JSONObject request = new JSONObject();
        try {
            request.put("execute", execute);
            request.put("id", id);
            if (arguments != null) {
                request.put("arguments", arguments);
            }
        } catch (JSONException error) {
            throw new IOException("cannot build QMP command", error);
        }
        Pending waiter = new Pending();
        synchronized (this) {
            if (closed) {
                throw new IOException("QMP monitor is closed");
            }
            pending.put(id, waiter);
        }
        try {
            writeLine(request.toString());
        } catch (IOException error) {
            synchronized (this) {
                pending.remove(id);
            }
            throw error;
        }
        synchronized (waiter) {
            long deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS;
            while (!waiter.done) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    waiter.wait(left);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        synchronized (this) {
            pending.remove(id);
        }
        synchronized (waiter) {
            if (!waiter.done) {
                throw new IOException("QMP command timed out: " + execute);
            }
            if (waiter.error != null) {
                throw new IOException("QMP error: " + waiter.error);
            }
            return waiter.response;
        }
    }

    /** Sends one command without waiting for the result. */
    void send(String execute, JSONObject arguments) {
        JSONObject request = new JSONObject();
        try {
            request.put("execute", execute);
            if (arguments != null) {
                request.put("arguments", arguments);
            }
        } catch (JSONException error) {
            return;
        }
        try {
            writeLine(request.toString());
        } catch (IOException ignored) {
        }
    }

    private synchronized void writeLine(String line) throws IOException {
        if (closed) {
            throw new IOException("QMP monitor is closed");
        }
        try {
            writer.write(line);
            writer.write('\n');
            writer.flush();
        } catch (IOException error) {
            closed = true;
            throw error;
        }
    }

    private void readLoop() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                JSONObject message;
                try {
                    message = new JSONObject(line);
                } catch (JSONException error) {
                    continue;
                }
                if (!message.has("id") || message.isNull("id")) {
                    continue;
                }
                String id = message.optString("id", null);
                if (id == null) {
                    continue;
                }
                Pending waiter;
                synchronized (this) {
                    waiter = pending.get(id);
                }
                if (waiter == null) {
                    continue;
                }
                synchronized (waiter) {
                    if (message.has("error")) {
                        JSONObject detail = message.optJSONObject("error");
                        waiter.error = detail != null
                                ? detail.optString("desc", "unknown error")
                                : "unknown error";
                    } else {
                        waiter.response = message.optJSONObject("return");
                    }
                    waiter.done = true;
                    waiter.notifyAll();
                }
            }
        } catch (IOException ignored) {
        } finally {
            markClosed();
        }
    }

    void close() {
        markClosed();
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private void markClosed() {
        closed = true;
        synchronized (this) {
            for (Pending waiter : pending.values()) {
                synchronized (waiter) {
                    if (!waiter.done) {
                        waiter.error = "QMP monitor closed";
                        waiter.done = true;
                        waiter.notifyAll();
                    }
                }
            }
            pending.clear();
        }
    }
}
