import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import circus.robocalc.robochart.epsilon.isacircus.verify.DdlfLegend;
import circus.robocalc.robochart.epsilon.isacircus.verify.DdlfVerifier;
import circus.robocalc.robochart.epsilon.isacircus.verify.ProcessTheoriesRunner;
import circus.robocalc.robochart.epsilon.isacircus.verify.ServerRunner;
import circus.robocalc.robochart.epsilon.isacircus.verify.TheoryRunner;

/**
 * Batch deadlock-freedom check with the same logic as the plugin's Verify (class DdlfVerifier):
 * load, sledgehammer for each remaining subgoal of a failed _ddlf lemma, write-back, recheck, DDLF_RESULT.
 *
 * usage: dev-tools/run.sh DdlfCheck [--out DIR] [--safety SECONDS] [--in-place] THY...
 *   Each THY is copied into DIR/<n>/ (default ddlf-check-out) and checked there, so the input is not changed;
 *   with --in-place the file itself is checked and written back. Isabelle runs one load at a time through
 *   dev-tools/isabelle-run.sh (setsid, recorded process groups, memory guard, safety limit; default 7200 s).
 *   Output: per lemma the verdict and the details on stdout, and a table DIR/summary.tsv.
 *   --server NAME (3 Dec 2026): the plugin's path instead of process_theories: an own isabelle server NAME is started
 *   (never the plugin's server "isabelle"), session_start RC_HOL-CSP, every load by use_theories through ServerRunner
 *   (the class the plugin uses), then session_stop and server -x. Run the whole DdlfCheck under a runner that records
 *   the process groups of all descendants (the server's poly is one of them).
 */
public class DdlfCheck {
    public static void main(String[] args) throws Exception {
        Path out = Paths.get("ddlf-check-out");
        long safety = 7200;
        boolean inPlace = false;
        String server = null;
        Path rawLog = null;
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out": out = Paths.get(args[++i]); break;
                case "--safety": safety = Long.parseLong(args[++i]); break;
                case "--in-place": inPlace = true; break;
                case "--server": server = args[++i]; break;
                case "--raw": rawLog = Paths.get(args[++i]); break;
                default: files.add(Paths.get(args[i]));
            }
        }
        if (files.isEmpty()) {
            System.err.println("usage: DdlfCheck [--out DIR] [--safety SECONDS] [--in-place] THY...");
            System.exit(2);
        }
        String script = System.getProperty("ddlf.runner",
            Paths.get(System.getProperty("ddlf.devtools", "dev-tools"), "isabelle-run.sh").toString());
        List<String> template = Arrays.asList("bash", script, "{log}", "{safety}",
            "isabelle", "process_theories", "-l", "RC_HOL-CSP", "-O", "-f", "{thy}");
        Files.createDirectories(out);
        Path summary = out.resolve("summary.tsv");
        List<String> rows = new ArrayList<>();
        rows.add("file\tlemma\tverdict\tfirst_load\trecheck\tsledgehammer\tsuggestions\twritten_back\tcounterexample_search_timeout\tdetail");
        String sessionId = null;
        if (server != null) sessionId = startServer(server);
        int idx = 0;
        for (Path f : files) {
            idx++;
            Path thy = f;
            if (!inPlace) {
                Path dir = out.resolve(String.valueOf(idx));
                Files.createDirectories(dir);
                thy = dir.resolve(f.getFileName());
                Files.copy(f, thy, StandardCopyOption.REPLACE_EXISTING);
                // the theories it imports from its own folder (e.g. the common theory HOLCSP_common_<model>_<ts> of a
                // per-machine Trans core) go with it, else the copy does not load (15 Dec 2026, decision of Fang;
                // before, only the file itself was copied)
                for (Path dep : ProcessTheoriesRunner.localImports(f, new ArrayList<>())) {
                    Files.copy(dep, dir.resolve(dep.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            System.out.println("== " + f);
            long t0 = System.currentTimeMillis();
            TheoryRunner runner = server == null ? new ProcessTheoriesRunner(template, out.resolve("logs"), safety)
                : new ServerRunner("isabelle", server, sessionId, safety * 1000, 2500, () -> false, rawSink(rawLog));
            DdlfVerifier v = new DdlfVerifier(runner, s -> System.out.println(s));
            DdlfVerifier.Report rep = v.verify(thy);
            System.out.print(DdlfVerifier.format(rep));
            // how the DEADLOCK FREE lemmas were proved and the written-back lines: the log part (the plugin writes it
            // to the Error Log and compile.log, not into the result; decision of Fang, 14 Dec 2026)
            String proofLog = DdlfVerifier.proofLog(rep, thy.toString());
            if (!proofLog.isEmpty()) System.out.print("   log:\n" + proofLog.replaceAll("(?m)^", "   "));
            for (String n : rep.notes) System.out.println("   note: " + n);
            System.out.println("   loads: " + rep.loads + ", " + (System.currentTimeMillis() - t0) / 1000 + " s"
                + (rep.fileChanged ? ", file written back: " + thy : ""));
            for (DdlfVerifier.LemmaReport lr : rep.lemmas.values()) {
                rows.add(f + "\t" + lr.name + "\t" + lr.verdict + "\t" + lr.firstStatus + "\t"
                    + (lr.recheckStatus == null ? "" : lr.recheckStatus) + "\t" + (lr.sledgehammerUsed ? "yes" : "no")
                    + "\t" + String.join(" | ", lr.suggestions.stream().map(s -> s == null ? "-" : s).toArray(String[]::new))
                    + "\t" + String.join(" | ", lr.writtenBack.stream().map(String::trim).toArray(String[]::new))
                    + "\t" + (lr.counterexampleTimeout == null ? "" : lr.counterexampleTimeout)
                    + "\t" + lr.detail);
            }
            Files.write(summary, rows, StandardCharsets.UTF_8);
        }
        if (server != null) stopServer(server, sessionId);
        // 15 Dec 2026 (decision of Fang): the legend of the DDLF_ lines (DdlfLegend, the one definition) at the end of
        // the output of every run: standard output and, with --raw, the raw server log; the per-load logs of
        // process_theories get it from ProcessTheoriesRunner
        System.out.println();
        System.out.println(DdlfLegend.TEXT);
        if (rawLog != null) rawSink(rawLog).accept("\n" + DdlfLegend.TEXT);
    }

    /** --raw FILE: every line of the server's answers is appended to FILE (server path only). */
    static java.util.function.Consumer<String> rawSink(Path f) {
        if (f == null) return s -> { };
        return s -> {
            try {
                Files.write(f, java.util.Collections.singletonList(s), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException e) { /* ignore */ }
        };
    }

    /** Starts the isabelle server NAME and the session RC_HOL-CSP; returns the session id. */
    static String startServer(String name) throws Exception {
        Process srv = new ProcessBuilder("isabelle", "server", "-n", name).redirectErrorStream(true).start();
        java.io.BufferedReader sr = new java.io.BufferedReader(new java.io.InputStreamReader(srv.getInputStream()));
        String l = sr.readLine();
        System.out.println("server: " + l);
        Process c = new ProcessBuilder("isabelle", "client", "-n", name).redirectErrorStream(true).start();
        java.io.BufferedWriter w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(c.getOutputStream()));
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream()));
        w.write("session_start {\"session\": \"RC_HOL-CSP\"}\n"); w.flush();
        String sid = null;
        while ((l = r.readLine()) != null) {
            if (l.startsWith("FINISHED")) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"session_id\":\"([^\"]+)\"").matcher(l);
                if (m.find()) sid = m.group(1);
                break;
            }
            if (l.startsWith("FAILED") || l.startsWith("ERROR")) throw new IllegalStateException("session_start: " + l);
        }
        w.close();
        c.destroy();   // the client is a JVM of its own; the session stays in the server
        c.waitFor();
        System.out.println("session: " + sid);
        return sid;
    }

    static void stopServer(String name, String sid) throws Exception {
        Process c = new ProcessBuilder("isabelle", "client", "-n", name).redirectErrorStream(true).start();
        java.io.BufferedWriter w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(c.getOutputStream()));
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream()));
        w.write("session_stop {\"session_id\": \"" + sid + "\"}\n"); w.flush();
        String l;
        while ((l = r.readLine()) != null) if (l.startsWith("FINISHED") || l.startsWith("FAILED")) break;
        w.close();
        c.destroy();
        c.waitFor();
        new ProcessBuilder("isabelle", "server", "-n", name, "-x").inheritIO().start().waitFor();
        System.out.println("server " + name + " stopped");
    }
}
