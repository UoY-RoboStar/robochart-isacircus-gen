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
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Plugin runner: use_theories through "isabelle client -n NAME" on a running server with a started session.
 * Only a wide safety limit (default 2 h) and a memory guard (MemAvailable on Linux, default 1500 MB); when either is
 * reached, or the user cancels, the task is cancelled on the server (cancel command) and the result is "aborted".
 * Messages are taken from the FINISHED answer (node of the checked file).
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
        final String[] task = {null};
        final String[] stopReason = {null};
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
             BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            w.write("use_theories {\"session_id\": " + quote(sessionId) + ", \"theories\": [" + quote(theory) + "]}\n");
            w.flush();

            long start = System.currentTimeMillis();
            Thread guard = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(2000);
                        String why = null;
                        if (cancelled.getAsBoolean()) why = "cancelled";
                        else if (System.currentTimeMillis() - start > safetyMs) why = "safety limit " + (safetyMs / 1000) + " s";
                        else {
                            long avail = memAvailableMb();
                            if (avail >= 0 && avail < memMinMb) why = "memory guard: MemAvailable " + avail + " MB < " + memMinMb + " MB";
                        }
                        if (why != null) {
                            stopReason[0] = why;
                            if (task[0] != null) cancelTask(task[0]);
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
                if (line.startsWith("OK ") && task[0] == null && line.contains("\"task\"")) {
                    Object o = MiniJson.parse(line.substring(3));
                    if (o instanceof Map) task[0] = String.valueOf(((Map<?, ?>) o).get("task"));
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
            if (stopReason[0] != null) {
                res.aborted = true;
                res.abortReason = stopReason[0];
            }
            if (finished == null) {
                if (!res.aborted) { res.aborted = true; res.abortReason = "no FINISHED answer"; }
                return res;
            }
            collect(MiniJson.parse(finished), fileName, res);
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

    @SuppressWarnings("unchecked")
    private static void collect(Object finished, String fileName, Result res) {
        if (!(finished instanceof Map)) return;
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
        if (!(nodes instanceof List)) return;
        for (Object n : (List<Object>) nodes) {
            Map<String, Object> node = (Map<String, Object>) n;
            String name = String.valueOf(node.get("node_name"));
            if (!name.endsWith("/" + fileName) && !name.equals(fileName)) continue;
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
