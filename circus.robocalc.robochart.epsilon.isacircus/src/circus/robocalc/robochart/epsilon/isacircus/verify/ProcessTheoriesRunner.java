package circus.robocalc.robochart.epsilon.isacircus.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Batch runner: runs a command template that loads one theory with isabelle process_theories and writes its output
 * to a log file. The template is a list of words in which {thy}, {log} and {safety} are replaced, e.g.
 *   dev-tools/isabelle-run.sh {log} {safety} isabelle process_theories -l RC_HOL-CSP -O -f {thy}
 * The wrapper script starts the command with setsid, records the process groups of all descendants, applies a
 * memory guard and the safety limit, and writes END/MEMGUARD/DEADLINE lines to {log}.procs (see the script).
 */
public class ProcessTheoriesRunner implements TheoryRunner {

    private final List<String> template;
    private final Path logDir;
    private final long safetySeconds;
    private int count = 0;

    public ProcessTheoriesRunner(List<String> template, Path logDir, long safetySeconds) {
        this.template = template;
        this.logDir = logDir;
        this.safetySeconds = safetySeconds;
    }

    @Override
    public Result run(Path thy) throws IOException, InterruptedException {
        Files.createDirectories(logDir);
        count++;
        String base = thy.getFileName().toString().replaceFirst("\\.thy$", "");
        Path logFile = logDir.resolve(base + "." + count + ".log");
        List<String> cmd = new ArrayList<>();
        // process_theories copies each -f file into a private Draft folder, so a theory imported by plain name from
        // the same folder (the common theory of the per-machine output, 3 Dec 2026) is found only if it is given
        // with -f too: those files are inserted before "-f {thy}", the imported ones first
        List<Path> deps = localImports(thy, new ArrayList<>());
        for (int i = 0; i < template.size(); i++) {
            String w = template.get(i);
            if (w.equals("{thy}") && i > 0 && template.get(i - 1).equals("-f")) {
                for (Path d : deps) {
                    cmd.add(d.toAbsolutePath().toString());
                    cmd.add("-f");
                }
            }
            cmd.add(w.replace("{thy}", thy.toAbsolutePath().toString())
                     .replace("{log}", logFile.toAbsolutePath().toString())
                     .replace("{safety}", String.valueOf(safetySeconds)));
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        int rc = p.waitFor();

        Result res = new Result();
        List<String> lines = Files.exists(logFile)
            ? Files.readAllLines(logFile, StandardCharsets.UTF_8) : new ArrayList<>();
        // 15 Dec 2026 (decision of Fang): the legend of the DDLF_ lines at the end of the log of every load (the file
        // that has the DDLF_ lines); appended after the lines are read, so it is not parsed
        Files.write(logFile, ("\n" + DdlfLegend.TEXT + "\n").getBytes(StandardCharsets.UTF_8),
            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        res.messages.addAll(parse(lines, base));
        if (rc != 0) res.ok = false;
        for (IsaMessage m : parse(lines, null)) {
            if (m.isError()) { res.ok = false; res.errors.add((m.line > 0 ? "line " + m.line + ": " : "") + m.text); }
        }
        for (String l : lines) {
            // batch errors outside a "Kind (line N of ...)" block, e.g. "*** Failed to finish proof" of a forked proof
            if (l.startsWith("*** ") && !res.errors.isEmpty()) break;
            if (l.startsWith("*** ")) { res.ok = false; res.errors.add(l.substring(4)); break; }
        }
        Path procs = logDir.resolve(logFile.getFileName() + ".procs");
        if (Files.exists(procs)) {
            for (String l : Files.readAllLines(procs, StandardCharsets.UTF_8)) {
                if (l.startsWith("CLOCKJUMP")) {
                    res.aborted = true;
                    res.abortReason = l + " (system suspended during the run; result not reliable)";
                }
                if (l.startsWith("MEMGUARD") || l.startsWith("DEADLINE")) {
                    res.aborted = true;
                    res.abortReason = l;
                }
            }
        }
        if (rc == 124 || rc == 137 || rc == 143) {   // timeout / killed
            res.aborted = true;
            if (res.abortReason == null) res.abortReason = "runner exit code " + rc;
        }
        return res;
    }

    private static final Pattern HEADER =
        Pattern.compile("^(\\w+(?: \\w+)?) \\(line (\\d+) of \"([^\"]*)\"\\):\\s*$");
    private static final Pattern IMPORTS = Pattern.compile("(?s)\\bimports\\b(.*?)\\bbegin\\b");
    private static final Pattern NAME = Pattern.compile("\"([^\"]+)\"|([A-Za-z][\\w.'-]*)");

    /** The theories that thy imports by plain name from its own folder, recursively, each before its importers
     *  (public since 15 Dec 2026: dev-tools DdlfCheck --out copies them next to the copy it checks). */
    public static List<Path> localImports(Path thy, List<Path> acc) throws IOException {
        Matcher m = IMPORTS.matcher(new String(Files.readAllBytes(thy), StandardCharsets.UTF_8));
        if (!m.find()) return acc;
        Matcher n = NAME.matcher(m.group(1));
        while (n.find()) {
            String name = n.group(1) != null ? n.group(1) : n.group(2);
            if (name.contains(".") || name.contains("/")) continue;   // session-qualified (RC_HOL-CSP.X, HOL.Real)
            Path dep = thy.toAbsolutePath().getParent().resolve(name + ".thy");
            if (Files.exists(dep) && !acc.contains(dep)) {
                localImports(dep, acc);
                acc.add(dep);
            }
        }
        return acc;
    }

    /** Messages of the batch output: a header "Kind (line N of "file"):" followed by text up to a blank line. Messages
     *  of another theory file (e.g. the imported common theory) get line -1, so that no lemma of thy claims them. */
    static List<IsaMessage> parse(List<String> lines, String base) {
        List<IsaMessage> res = new ArrayList<>();
        String kind = null;
        int line = -1;
        StringBuilder text = null;
        for (String l : lines) {
            Matcher m = HEADER.matcher(l);
            if (m.matches()) {
                if (text != null) res.add(new IsaMessage(kind, line, text.toString()));
                kind = m.group(1).equals("Output") ? "writeln" : m.group(1).toLowerCase();
                line = Integer.parseInt(m.group(2));
                String file = m.group(3);
                if (base != null && !(file.endsWith("/" + base + ".thy") || file.equals(base + ".thy"))) line = -1;
                text = new StringBuilder();
                continue;
            }
            if (text == null) continue;
            if (l.isEmpty()) {
                res.add(new IsaMessage(kind, line, text.toString()));
                text = null;
                continue;
            }
            String t = l.startsWith("*** ") ? l.substring(4) : l.startsWith("### ") ? l.substring(4) : l;
            if (text.length() > 0) text.append("\n");
            text.append(t);
        }
        if (text != null) res.add(new IsaMessage(kind, line, text.toString()));
        return res;
    }
}
