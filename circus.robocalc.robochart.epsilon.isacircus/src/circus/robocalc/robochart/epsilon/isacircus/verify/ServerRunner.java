package circus.robocalc.robochart.epsilon.isacircus.verify;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Plugin runner: use_theories through "isabelle client -n NAME" on a running server with a started session.
 * Only a wide safety limit (default 2 h) and a memory guard (MemAvailable on Linux, default 1500 MB); when either is
 * reached, or the user cancels, the task is cancelled on the server (cancel command).
 * Messages are taken from the FINISHED answer (node of the checked file).
 *
 * What the result says after a stop request (decision of Fang, 14 Dec 2026; before, every load during which a stop
 * was requested was "aborted", also when the server then answered FINISHED with the full result):
 * - "aborted" only when the server really stopped the load: it answered FAILED, or FINISHED with the checked node
 *   cancelled or not consolidated, or the client ended without an answer;
 * - if it answered FINISHED with the node complete, the load had already finished or the cancel did not stop it
 *   (the two cannot be told apart from the answer): the messages are its real result, and the note of the result
 *   says so ("Cancel was pressed, but the load ran to its end ...").
 * The cancel command needs the id of the task, which the server sends in its first answer (OK {"task": ...}); if
 * the stop is requested before that, the cancel is sent as soon as the id is there (before, no cancel was sent then).
 * Measured on 14 Dec 2026 (Isabelle2025-2, own server, session RC_HOL-CSP; scripted client, not the plugin): the
 * server answers the cancel command with OK, but it did not interrupt the running use_theories. A theory with an ML
 * loop of about 6.5 minutes, cancel at 46 s: the loop went on at full speed to its natural end, and FINISHED ok:true
 * with the full result came 367 s after the cancel. A second test, an old generated DTI MakePlan theory, cancel at
 * 77 s: the computation went on (about 285 s of CPU after the cancel) and no answer came within 600 s after the
 * cancel; a control run WITHOUT cancel behaved the same (idle after 410 s of CPU) and got FINISHED ok:false 600 s
 * after the last progress (the theory has a type error, so it is never consolidated, and the server's
 * watchdog_timeout, 600 s by default, ends the task). So there the missing answer is not caused by the cancel.
 * While no answer comes, run() waits: the guard sends one cancel and then ends, so neither the safety limit nor the
 * memory guard acts any more. Killing the server or the session is deliberately not done here (Fang's decision is
 * pending).
 */
public class ServerRunner implements TheoryRunner {

    private final String isabelle;
    private final String serverName;
    private final String sessionId;
    private final long safetyMs;
    private final long memMinMb;
    private final BooleanSupplier cancelled;
    private final Consumer<String> raw;

    public ServerRunner(String isabelle, String serverName, String sessionId, long safetyMs, long memMinMb,
            BooleanSupplier cancelled, Consumer<String> raw) {
        this.isabelle = isabelle;
        this.serverName = serverName;
        this.sessionId = sessionId;
        this.safetyMs = safetyMs;
        this.memMinMb = memMinMb;
        this.cancelled = cancelled;
        this.raw = raw;
    }

    @Override
    public Result run(Path thy) throws IOException, InterruptedException {
        Result res = new Result();
        String theory = thy.toAbsolutePath().toString().replaceFirst("\\.thy$", "");
        String fileName = thy.getFileName().toString();
        Process p = new ProcessBuilder(isabelle, "client", "-n", serverName).start();
        final AtomicReference<String> task = new AtomicReference<>(null);
        final AtomicReference<String> stopReason = new AtomicReference<>(null);
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
             BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            w.write("use_theories {\"session_id\": " + quote(sessionId) + ", \"theories\": [" + quote(theory) + "]}\n");
            w.flush();

            long start = System.currentTimeMillis();
            Thread guard = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(2000);
                        if (stopReason.get() == null) {
                            String why = null;
                            if (cancelled.getAsBoolean()) why = "cancelled";
                            else if (System.currentTimeMillis() - start > safetyMs) why = "safety limit " + (safetyMs / 1000) + " s";
                            else {
                                long avail = memAvailableMb();
                                if (avail >= 0 && avail < memMinMb) why = "memory guard: MemAvailable " + avail + " MB < " + memMinMb + " MB";
                            }
                            if (why != null) stopReason.set(why);
                        }
                        // the cancel needs the task id; if it is not there yet, wait for it (14 Dec 2026)
                        if (stopReason.get() != null && task.get() != null) {
                            if (raw != null) raw.accept("cancel " + task.get() + " (" + stopReason.get() + ")");
                            cancelTask(task.get());
                            return;
                        }
                    }
                } catch (InterruptedException e) { /* finished */ }
            });
            guard.setDaemon(true);
            guard.start();

            String line;
            String finished = null;
            while ((line = r.readLine()) != null) {
                if (raw != null) raw.accept(line.length() > 200000 ? line.substring(0, 200000) + " ..." : line);
                if (line.startsWith("OK ") && task.get() == null && line.contains("\"task\"")) {
                    Object o = MiniJson.parse(line.substring(3));
                    if (o instanceof Map) task.set(String.valueOf(((Map<?, ?>) o).get("task")));
                } else if (line.startsWith("FINISHED ")) {
                    finished = line.substring(9);
                    break;
                } else if (line.startsWith("FAILED ")) {
                    res.aborted = true;
                    res.abortReason = "use_theories failed";
                    break;
                }
            }
            guard.interrupt();
            String why = stopReason.get();
            if (finished == null) {
                // FAILED (res.aborted already set) or the client ended without an answer: the load was stopped
                if (!res.aborted) { res.aborted = true; res.abortReason = "no FINISHED answer"; }
                if (why != null) res.abortReason = why + " (the server stopped the load: " + res.abortReason + ")";
                return res;
            }
            boolean complete = collect(MiniJson.parse(finished), fileName, res);
            if (why != null) {
                if (!complete) {
                    res.aborted = true;
                    res.abortReason = why + " (the server stopped the load: the checked theory was not finished)";
                } else {
                    // Not "Cancel was pressed when the load had already finished" alone: measured on 14 Dec 2026,
                    // the server's cancel did not interrupt a running load, which then ran to its end and answered
                    // FINISHED ok:true long after the cancel; both cases end here and cannot be told apart.
                    res.note = (why.equals("cancelled") ? "Cancel was pressed" : "The stop (" + why + ") was requested")
                        + ", but the load ran to its end (it had already finished, or the server's cancel did not"
                        + " interrupt it); this is its full result.";
                }
            }
        } finally {
            p.destroy();
            purge(theory);
        }
        return res;
    }

    /** Removes the theory from the session again, so that the next load reads the (changed) file afresh and the
     *  memory of the copies is given back. Best effort. */
    private void purge(String theory) {
        try {
            Process c = new ProcessBuilder(isabelle, "client", "-n", serverName).start();
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                w.write("purge_theories {\"session_id\": " + quote(sessionId) + ", \"theories\": [" + quote(theory) + "]}\n");
                w.flush();
                String l;
                while ((l = r.readLine()) != null) {
                    if (raw != null) raw.accept("purge_theories: " + l);
                    // the first OK is the server's greeting (with isabelle_id); the answer comes after it
                    if (l.startsWith("OK") && !l.contains("isabelle_id") || l.startsWith("ERROR") || l.startsWith("FAILED")) break;
                }
            }
            c.destroy();
        } catch (Exception e) { /* best effort */ }
    }

    /** Takes the errors and the messages of the checked file from the FINISHED answer. Returns false if the node of
     *  the checked file is missing or its status says cancelled or not consolidated (the load did not run to its end;
     *  status fields of use_theories, 14 Dec 2026). */
    @SuppressWarnings("unchecked")
    private static boolean collect(Object finished, String fileName, Result res) {
        if (!(finished instanceof Map)) return false;
        Object okv = ((Map<String, Object>) finished).get("ok");
        if (Boolean.FALSE.equals(okv)) res.ok = false;
        Object errs = ((Map<String, Object>) finished).get("errors");
        if (errs instanceof List) {
            for (Object e : (List<Object>) errs) {
                if (!(e instanceof Map)) continue;
                Map<String, Object> em = (Map<String, Object>) e;
                Object pos = em.get("pos");
                String where = "";
                if (pos instanceof Map && ((Map<String, Object>) pos).get("line") instanceof Double) {
                    Object f = ((Map<String, Object>) pos).get("file");
                    String fn = f == null ? "" : String.valueOf(f).replaceFirst(".*/", "") + " ";
                    where = fn + "line " + ((Double) ((Map<String, Object>) pos).get("line")).intValue() + ": ";
                }
                res.errors.add(where + String.valueOf(em.get("message")));
                res.ok = false;
            }
        }
        Object nodes = ((Map<String, Object>) finished).get("nodes");
        if (!(nodes instanceof List)) return false;
        boolean complete = false;
        for (Object n : (List<Object>) nodes) {
            Map<String, Object> node = (Map<String, Object>) n;
            String name = String.valueOf(node.get("node_name"));
            if (!name.endsWith("/" + fileName) && !name.equals(fileName)) continue;
            Object st = node.get("status");
            complete = !(st instanceof Map)
                || (!Boolean.TRUE.equals(((Map<String, Object>) st).get("canceled"))
                    && !Boolean.FALSE.equals(((Map<String, Object>) st).get("consolidated")));
            Object msgs = node.get("messages");
            if (!(msgs instanceof List)) continue;
            for (Object m : (List<Object>) msgs) {
                Map<String, Object> msg = (Map<String, Object>) m;
                int line = -1;
                Object pos = msg.get("pos");
                if (pos instanceof Map && ((Map<String, Object>) pos).get("line") instanceof Double) {
                    line = ((Double) ((Map<String, Object>) pos).get("line")).intValue();
                }
                res.messages.add(new IsaMessage(String.valueOf(msg.get("kind")), line, String.valueOf(msg.get("message"))));
            }
        }
        return complete;
    }

    @Override
    public boolean stopRequested() {
        return cancelled.getAsBoolean();
    }

    private void cancelTask(String id) {
        try {
            Process c = new ProcessBuilder(isabelle, "client", "-n", serverName).start();
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8))) {
                w.write("cancel {\"task\": " + quote(id) + "}\n");
                w.flush();
            }
            c.waitFor();
        } catch (Exception e) { /* best effort */ }
    }

    /** MemAvailable in MB from /proc/meminfo, or -1 where there is none. */
    static long memAvailableMb() {
        try {
            for (String l : Files.readAllLines(Paths.get("/proc/meminfo"))) {
                if (l.startsWith("MemAvailable:")) return Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024;
            }
        } catch (Exception e) { /* not Linux */ }
        return -1;
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
