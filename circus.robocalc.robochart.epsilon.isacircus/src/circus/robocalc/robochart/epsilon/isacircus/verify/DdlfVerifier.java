package circus.robocalc.robochart.epsilon.isacircus.verify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deadlock-freedom check of a generated Trans-core theory, shared by the plugin (Verify) and the batch tool
 * (dev-tools DdlfCheck). Eclipse-independent.
 *
 * Flow:
 *  1. Load the whole theory. Every generated lemma X_ddlf is proved by
 *     apply (ddlf_timeout X_ddlf (deadlock_free_trans P_def: ...)) followed by done; the theory prints
 *     DDLF_EXPECTED n and one line DDLF_RESULT name PROVED|ORACLE|FAILED|TIMEOUT|MISSING per lemma.
 *     Only these lines decide: a lemma without a line is "not checked".
 *  2. For every FAILED lemma without a definite counterexample in the first load (see 5) whose done failed with "Failed to finish proof ... goal (N subgoals)": one load of a
 *     copy in which that done is replaced by N lines "sledgehammer [provers = ...] k" (k = 1..N) and oops.
 *     Provers cvc5, vampire, e (decision of Fang, 2 Dec 2026, for memory: with seven provers ex10 reached the
 *     memory guard). The first suggestion per subgoal is taken in full (including its "using ..." part).
 *  3. If every remaining subgoal of a lemma got a suggestion, its done is replaced in the real file by one line
 *     "subgoal <suggestion>" per subgoal and done; the file is loaded again and only DDLF_RESULT PROVED counts.
 *     The lines of a lemma that is not PROVED in this recheck are taken back.
 *  4. A DDLF_TIMEOUT line of an X_findcounterexample lemma (find_counterexample stopped by its time limit, 900 s
 *     since 15 Dec 2026) is reported with the X_ddlf lemma as "counterexample search timed out": since 15 Dec 2026
 *     (decision of Fang) the generated lemma then runs neither nitpick nor quickcheck (ddlf_counterexample_search of
 *     RC_HOL-CSP prints DDLF_CE_SKIPPED), so there is no counterexample and, unless the lemma is proved, the verdict
 *     is INCONCLUSIVE.
 *     Since 15 Dec 2026 (decision of Fang) the X_findcounterexample lemma does no work at all when X_ddlf is proved
 *     in the same load (ddlf_find_counterexample; since a later decision of the same day it prints nothing): in the
 *     first load when the method proves it, in the recheck when the written-back lines prove it. The verdicts below
 *     are unchanged: a counterexample is only looked at for a lemma that is not proved.
 *     The verdicts use only DDLF_EXPECTED, DDLF_RESULT and DDLF_TIMEOUT (patterns EXPECTED, RESULT, TIMEOUT) and the
 *     nitpick/quickcheck messages; the DDLF_CE_ lines of ddlf_counterexample_search only explain them to a reader
 *     (all DDLF_ lines: DdlfLegend, appended to the logs of Verify and DdlfCheck).
 *  5. Verdict per lemma: DEADLOCK_FREE (PROVED by the method, or after write-back and recheck), COUNTEREXAMPLE
 *     (not proved, and nitpick (not "potentially spurious") or quickcheck found a counterexample in the lemma
 *     X_findcounterexample of the same machine), INCONCLUSIVE (everything else: method time limit, method
 *     failed, sledgehammer found nothing, recheck failed, oracle, missing, not checked).
 *  6. Result text (format) and log (proofLog), decision of Fang, 14 Dec 2026: a DEADLOCK_FREE lemma is shown only
 *     as "proved", the same whether the method proved it in the first load or the written-back sledgehammer lines
 *     did after the recheck; the result does not tell the two apart. How it was proved (first-load and recheck
 *     status, sledgehammer suggestions, written-back lines, the file that was changed) goes to the log only:
 *     proofLog gives that text, the plugin writes it to the Error Log and ~/.isacircus/compile.log (and to the
 *     run's isabelle_log file), dev-tools DdlfCheck prints it after the result. The text of the other verdicts
 *     (COUNTEREXAMPLE, INCONCLUSIVE) is unchanged: they keep the statuses, suggestions and details in the result.
 */
public class DdlfVerifier {

    public static final String SLEDGEHAMMER =
        "sledgehammer [provers = \"cvc5 vampire e\"]";

    public enum Verdict { DEADLOCK_FREE, COUNTEREXAMPLE, INCONCLUSIVE }

    /** Result for one X_ddlf lemma. */
    public static class LemmaReport {
        public final String name;
        public Verdict verdict = Verdict.INCONCLUSIVE;
        /** DDLF_RESULT status of the first load (PROVED, FAILED, TIMEOUT, ORACLE, MISSING, NOT_CHECKED). */
        public String firstStatus = "NOT_CHECKED";
        /** status of the recheck after write-back, or null if there was none. */
        public String recheckStatus = null;
        public int remainingSubgoals = -1;
        public boolean sledgehammerUsed = false;
        /** suggestions per subgoal (null where sledgehammer found none). */
        public final List<String> suggestions = new ArrayList<>();
        /** lines written into the file (empty if none, or if taken back). */
        public final List<String> writtenBack = new ArrayList<>();
        public String detail = "";
        public String counterexample = null;
        /** time of DDLF_TIMEOUT of the matching X_findcounterexample lemma (find_counterexample stopped by its
         *  time limit), or null. */
        public String counterexampleTimeout = null;

        LemmaReport(String name) { this.name = name; }
    }

    public static class Report {
        public final Map<String, LemmaReport> lemmas = new LinkedHashMap<>();
        public int expected = -1;
        public int loads = 0;
        public boolean fileChanged = false;
        /** true if a load was stopped (the server answered FAILED, or the theory was not finished). */
        public boolean stopped = false;
        /** remarks of the loads for the user, e.g. "Cancel was pressed when the load had already finished" (14 Dec
         *  2026); printed after the result. */
        public final List<String> notes = new ArrayList<>();
    }

    private final TheoryRunner runner;
    private final Consumer<String> log;

    public DdlfVerifier(TheoryRunner runner, Consumer<String> log) {
        this.runner = runner;
        this.log = log;
    }

    // ── lemma structure of the file ─────────────────────────────────────────────────────────────────────

    private static final Pattern LEMMA = Pattern.compile("^\\s*(?:lemma|theorem)\\s+(\\w+)\\s*:");
    private static final Pattern RESULT = Pattern.compile("DDLF_RESULT\\s+(\\S+)\\s+(\\S+)(.*)");
    private static final Pattern EXPECTED = Pattern.compile("DDLF_EXPECTED\\s+(\\d+)");
    private static final Pattern TIMEOUT = Pattern.compile("DDLF_TIMEOUT\\s+(\\S+)\\s+(.*)$");
    private static final Pattern SUBGOALS = Pattern.compile("goal \\((\\d+) subgoals?\\)");

    /** A lemma of the file: name, first line, last line of its range (1-based, inclusive), line of its done. */
    static class Lemma {
        final String name;
        final int first;
        int last;
        int doneLine = -1;
        Lemma(String name, int first) { this.name = name; this.first = first; }
        boolean contains(int line) { return line >= first && line <= last; }
    }

    static Map<String, Lemma> lemmas(List<String> lines) {
        Map<String, Lemma> res = new LinkedHashMap<>();
        Lemma cur = null;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            Matcher m = LEMMA.matcher(lines.get(i));
            if (m.find()) {
                if (cur != null) cur.last = i;
                cur = new Lemma(m.group(1), i + 1);
                res.put(cur.name, cur);
                continue;
            }
            if (cur == null) continue;
            if (t.equals("end") || t.startsWith("ML ") || t.startsWith("ML\\")) {
                cur.last = i;
                cur = null;
            } else if (t.equals("done")) {
                cur.doneLine = i + 1;
            }
        }
        if (cur != null) cur.last = lines.size();
        return res;
    }

    static Lemma lemmaAt(Map<String, Lemma> lemmas, int line) {
        for (Lemma l : lemmas.values()) if (l.contains(line)) return l;
        return null;
    }

    static String baseName(String qualified) {
        int i = qualified.lastIndexOf('.');
        return i < 0 ? qualified : qualified.substring(i + 1);
    }

    // ── one load: DDLF lines, failed-to-finish subgoal counts, counterexamples ─────────────────────────────

    static class Load {
        int expected = -1;
        final Map<String, String> status = new LinkedHashMap<>();
        final Map<String, Integer> subgoals = new LinkedHashMap<>();
        final Map<String, String> counterexample = new LinkedHashMap<>();
        /** lemma (base name) -> time, from the DDLF_TIMEOUT lines of ddlf_timeout */
        final Map<String, String> timeouts = new LinkedHashMap<>();
        boolean aborted;
        String abortReason;
        /** false if Isabelle reported any error in the load; errors: their texts (3 Dec 2026) */
        boolean ok = true;
        final List<String> errors = new ArrayList<>();
    }

    /** notes and stops of the loads of the current verify run (copied into its Report) */
    private final List<String> loadNotes = new ArrayList<>();
    private boolean loadStopped = false;

    private void noteOf(String what, TheoryRunner.Result r) {
        if (r.note != null) loadNotes.add(what + ": " + r.note);
        if (r.aborted) loadStopped = true;
    }

    private Load load(Path thy, Map<String, Lemma> lemmas) throws IOException, InterruptedException {
        TheoryRunner.Result r = runner.run(thy);
        noteOf(thy.getFileName().toString().contains("_ddlf_r") ? "recheck" : "first load", r);
        Load ld = new Load();
        ld.aborted = r.aborted;
        ld.abortReason = r.abortReason;
        ld.ok = r.ok;
        ld.errors.addAll(r.errors);
        for (IsaMessage msg : r.messages) {
            for (String l : msg.text.split("\n")) {
                Matcher e = EXPECTED.matcher(l);
                if (e.find()) ld.expected = Integer.parseInt(e.group(1));
                Matcher m = RESULT.matcher(l);
                if (m.find()) ld.status.put(baseName(m.group(1)), m.group(2));
                Matcher to = TIMEOUT.matcher(l);
                if (to.find()) ld.timeouts.put(baseName(to.group(1)), to.group(2).trim());
            }
            Lemma at = lemmaAt(lemmas, msg.line);
            if (at == null) continue;
            if (msg.isError() && msg.text.contains("Failed to finish proof")) {
                Matcher g = SUBGOALS.matcher(msg.text);
                if (g.find()) ld.subgoals.put(at.name, Integer.parseInt(g.group(1)));
            }
            boolean nitpick = msg.text.contains("Nitpick found a counterexample")
                && !msg.text.contains("potentially spurious");
            boolean quickcheck = msg.text.contains("Quickcheck found a counterexample");
            if ((nitpick || quickcheck) && !ld.counterexample.containsKey(at.name)) {
                ld.counterexample.put(at.name, msg.text.trim());
            }
        }
        // The server path (isabelle server, PIDE) does not enter a lemma whose proof fails: the next command reports
        // "Bad context for command lemma -- using reset state" and the theorem does not exist, so DDLF_RESULT says
        // MISSING; process_theories enters it (forked proof) and DDLF_RESULT says FAILED. A MISSING lemma with a
        // "Failed to finish proof" error in its lines is therefore FAILED, with the subgoal count of that error
        // (found in Fang's RoboTool test of 3 Dec 2026: Executive exec INCONCLUSIVE, ex10 described as MISSING).
        for (Map.Entry<String, String> e : ld.status.entrySet()) {
            if (e.getValue().equals("MISSING") && ld.subgoals.containsKey(e.getKey())) e.setValue("FAILED");
        }
        return ld;
    }

    // ── sledgehammer suggestions ──────────────────────────────────────────────────────────────────────────

    private static final Pattern TRY = Pattern.compile("Try this:\\s*(.*)$");
    private static final Pattern TIMING = Pattern.compile("\\s*\\((?:>\\s*)?[0-9.]+\\s*(?:ms|s)(?:,[^)]*)?\\)\\s*$");

    /** The full one-line proof of a "Try this:" line, without the timing in parentheses at the end. */
    static String suggestion(String line) {
        Matcher m = TRY.matcher(line);
        if (!m.find()) return null;
        String s = TIMING.matcher(m.group(1).trim()).replaceFirst("").trim();
        if (s.startsWith("by ") || s.startsWith("by(") || s.startsWith("using ")) return s;
        return null;   // Isar proofs and anything else: not written back
    }

    // ── main entry ───────────────────────────────────────────────────────────────────────────────────────

    public Report verify(Path thy) throws IOException, InterruptedException {
        Report rep = new Report();
        loadNotes.clear();
        loadStopped = false;
        List<String> original = readLines(thy);
        Map<String, Lemma> lemmas = lemmas(original);
        for (Lemma l : lemmas.values()) {
            if (l.name.endsWith("_ddlf")) rep.lemmas.put(l.name, new LemmaReport(l.name));
        }

        log.accept("Load 1: " + thy.getFileName());
        Load first = loadCopy(thy, original, lemmas, "l");
        rep.loads++;
        rep.expected = first.expected;
        if (first.aborted) log.accept("  load stopped: " + first.abortReason);
        for (String n : first.status.keySet()) {
            if (!rep.lemmas.containsKey(n)) rep.lemmas.put(n, new LemmaReport(n));
        }
        for (LemmaReport lr : rep.lemmas.values()) {
            String st = first.status.get(lr.name);
            lr.firstStatus = st == null ? "NOT_CHECKED" : st;
            log.accept("  " + lr.name + ": " + lr.firstStatus);
        }
        if (first.expected >= 0 && first.status.size() < first.expected) {
            log.accept("  only " + first.status.size() + " of " + first.expected + " DDLF_RESULT lines");
        }

        // lemmas for sledgehammer
        Map<String, Integer> toHammer = new LinkedHashMap<>();
        for (LemmaReport lr : rep.lemmas.values()) {
            switch (lr.firstStatus) {
                case "PROVED":
                    lr.verdict = Verdict.DEADLOCK_FREE;
                    lr.detail = "proved";
                    break;
                case "TIMEOUT":
                    lr.detail = "proof method stopped by its time limit";
                    break;
                case "FAILED": {
                    String ce = first.counterexample.get(ceName(lr.name));
                    if (ce != null) {
                        // a definite counterexample (nitpick, not potentially spurious, or quickcheck) in the first
                        // load: no sledgehammer (decision of Fang, 2 Dec 2026)
                        lr.verdict = Verdict.COUNTEREXAMPLE;
                        lr.detail = "counterexample found in the first load; sledgehammer not run";
                        break;
                    }
                    Integer n = first.subgoals.get(lr.name);
                    Lemma l = lemmas.get(lr.name);
                    if (n != null && l != null && l.doneLine > 0) {
                        lr.remainingSubgoals = n;
                        toHammer.put(lr.name, n);
                    } else {
                        lr.detail = "proof method failed (no remaining subgoals reported)";
                    }
                    break;
                }
                case "ORACLE":
                    lr.detail = "theorem depends on an oracle (sorry or similar)";
                    break;
                case "MISSING":
                    lr.detail = "lemma not found in the theory";
                    break;
                default:
                    lr.detail = first.aborted ? "not checked (load stopped: " + first.abortReason + ")"
                                              : "not checked (no DDLF_RESULT line)";
            }
        }

        // after Cancel no further load is started (14 Dec 2026): the first load's result stands, the lemmas that would
        // need sledgehammer stay INCONCLUSIVE
        if (!toHammer.isEmpty() && !first.aborted && runner.stopRequested()) {
            for (String name : toHammer.keySet()) {
                rep.lemmas.get(name).detail = "sledgehammer not run: Cancel was pressed";
            }
        } else if (!toHammer.isEmpty() && !first.aborted) {
            hammerAndWriteBack(thy, original, lemmas, toHammer, rep);
        }

        // counterexamples (from the first load: X_findcounterexample runs nitpick and quickcheck in every load)
        for (LemmaReport lr : rep.lemmas.values()) {
            String cname = ceName(lr.name);
            lr.counterexampleTimeout = first.timeouts.get(cname);
            String ce = first.counterexample.get(cname);
            if (ce == null) continue;
            lr.counterexample = ce;
            if (lr.verdict != Verdict.DEADLOCK_FREE) {
                lr.verdict = Verdict.COUNTEREXAMPLE;
            } else {
                lr.detail += "; WARNING: a counterexample was also reported (" + cname + ")";
            }
        }
        rep.notes.addAll(loadNotes);
        rep.stopped = loadStopped;
        return rep;
    }

    /** The findcounterexample lemma that belongs to a _ddlf lemma (same machine). */
    static String ceName(String ddlf) {
        String b = ddlf.endsWith("_ddlf") ? ddlf.substring(0, ddlf.length() - "_ddlf".length()) : ddlf;
        return b + "_findcounterexample";
    }

    private void hammerAndWriteBack(Path thy, List<String> original, Map<String, Lemma> lemmas,
            Map<String, Integer> toHammer, Report rep) throws IOException, InterruptedException {

        // copy with sledgehammer lines; the theory name follows the file name
        String base = thy.getFileName().toString().replaceFirst("\\.thy$", "");
        String copyName = base + "_ddlf_sh" + System.currentTimeMillis();   // never the name of an earlier load
        Path copy = thy.resolveSibling(copyName + ".thy");
        List<String> sh = new ArrayList<>();
        Map<Integer, String[]> shLine = new LinkedHashMap<>();   // copy line -> {lemma, k}
        for (int i = 0; i < original.size(); i++) {
            String line = original.get(i);
            Lemma owner = null;
            for (Lemma l : lemmas.values()) if (l.doneLine == i + 1 && toHammer.containsKey(l.name)) owner = l;
            if (owner == null) {
                sh.add(line);
                continue;
            }
            int n = toHammer.get(owner.name);
            for (int k = 1; k <= n; k++) {
                sh.add("  " + SLEDGEHAMMER + " " + k);
                shLine.put(sh.size(), new String[]{owner.name, String.valueOf(k)});
            }
            sh.add("  oops");
        }
        sh = renamed(sh, copyName);
        writeLines(copy, sh);
        log.accept("Load 2 (sledgehammer, " + shLine.size() + " subgoal(s) of " + toHammer.size() + " lemma(s)): "
            + copy.getFileName());
        TheoryRunner.Result r;
        try {
            r = runner.run(copy);
        } finally {
            Files.deleteIfExists(copy);
        }
        rep.loads++;
        noteOf("sledgehammer load", r);

        Map<String, String[]> found = new LinkedHashMap<>();   // lemma -> suggestions
        for (Map.Entry<String, Integer> e : toHammer.entrySet()) found.put(e.getKey(), new String[e.getValue()]);
        for (IsaMessage msg : r.messages) {
            String[] at = shLine.get(msg.line);
            if (at == null) continue;
            String[] arr = found.get(at[0]);
            int k = Integer.parseInt(at[1]);
            if (arr[k - 1] != null) continue;
            for (String l : msg.text.split("\n")) {
                String s = suggestion(l);
                if (s != null) { arr[k - 1] = s; break; }
            }
        }

        // write back the lemmas whose subgoals all have a suggestion
        Map<String, List<String>> writeBack = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : found.entrySet()) {
            LemmaReport lr = rep.lemmas.get(e.getKey());
            lr.sledgehammerUsed = true;
            boolean all = true;
            for (int k = 0; k < e.getValue().length; k++) {
                String s = e.getValue()[k];
                lr.suggestions.add(s);
                log.accept("  " + lr.name + " subgoal " + (k + 1) + ": " + (s == null ? "no proof found" : s));
                if (s == null) all = false;
            }
            if (r.aborted) {
                lr.detail = "sledgehammer load stopped: " + r.abortReason;
            } else if (!all) {
                lr.detail = "sledgehammer found no proof for some remaining subgoal";
            } else {
                List<String> lines = new ArrayList<>();
                for (String s : e.getValue()) lines.add("  subgoal " + s);
                lines.add("  done");
                writeBack.put(lr.name, lines);
            }
        }
        if (writeBack.isEmpty()) return;
        if (runner.stopRequested()) {
            // Cancel pressed: the suggestions are not rechecked and not written into the file (14 Dec 2026)
            for (String name : writeBack.keySet()) {
                rep.lemmas.get(name).detail = "sledgehammer found proofs, not rechecked and not written back: Cancel was pressed";
            }
            return;
        }

        List<String> written = apply(original, lemmas, writeBack);
        log.accept("Load 3 (recheck after write-back of " + writeBack.size() + " lemma(s)): " + thy.getFileName());
        Load re = loadCopy(thy, written, lemmas(written), "r");
        rep.loads++;
        // Rule of Fang (3 Dec 2026): if the recheck load reports any error (server ok:false or an error message, batch
        // exit code not 0), no written-back lemma counts as proved, whatever its DDLF_RESULT line says; the lines are
        // not written into the file and the errors are reported. Before, only the DDLF_RESULT line was looked at, and
        // a recheck whose text the server had garbled after the end of the lemma still gave DEADLOCK FREE.
        String recheckErrors = null;
        if (!re.ok || !re.errors.isEmpty()) {
            List<String> first3 = re.errors.subList(0, Math.min(3, re.errors.size()));
            recheckErrors = (re.errors.isEmpty() ? "Isabelle reported the load as failed" : String.join(" | ", first3))
                + (re.errors.size() > 3 ? " | ... (" + re.errors.size() + " errors)" : "");
            log.accept("  recheck reported errors: " + recheckErrors);
        }

        Map<String, List<String>> keep = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : writeBack.entrySet()) {
            LemmaReport lr = rep.lemmas.get(e.getKey());
            String st = re.status.get(lr.name);
            lr.recheckStatus = st == null ? "NOT_CHECKED" : st;
            log.accept("  " + lr.name + ": " + lr.recheckStatus + " after write-back");
            if (re.aborted) {
                lr.detail = "recheck stopped: " + re.abortReason + " (lines not written back)";
            } else if (recheckErrors != null) {
                lr.detail = "recheck after write-back reported errors (lines not written back): " + recheckErrors;
            } else if ("PROVED".equals(st)) {
                lr.verdict = Verdict.DEADLOCK_FREE;
                lr.detail = "proved";
                lr.writtenBack.addAll(e.getValue());
                keep.put(lr.name, e.getValue());
            } else {
                lr.detail = "recheck after write-back: " + lr.recheckStatus + " (lines not written back)";
            }
        }
        if (!keep.isEmpty()) writeLines(thy, apply(original, lemmas, keep));
        rep.fileChanged = !keep.isEmpty();
    }

    /** Every load is made on a fresh copy of the text, <file>_ddlf_<tag><time>.thy next to the file (its theory
     *  renamed accordingly), deleted afterwards (3 Dec 2026). Reason: the Isabelle server keeps the text of a theory
     *  after purge_theories; loading the same file again with a changed text gave the new text followed by the old
     *  one ("Illegal theory header" at the line after the end of the file; Fang's RoboTool test, Executive exec,
     *  recheck after the write-back). A name is never loaded twice, so no purged node is reused; the real file is
     *  only written, never loaded by the server. */
    private Load loadCopy(Path thy, List<String> lines, Map<String, Lemma> lemmas, String tag)
            throws IOException, InterruptedException {
        String base = thy.getFileName().toString().replaceFirst("\\.thy$", "");
        String name = base + "_ddlf_" + tag + System.currentTimeMillis();
        Path copy = thy.resolveSibling(name + ".thy");
        writeLines(copy, renamed(lines, name));
        try {
            return load(copy, lemmas);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /** The theory header: the keyword theory at the start of a line, or after the end of a comment on the same line
     *  (15 Dec 2026, decision of Fang). The HOL-CSP theories generated from 14 Dec 2026 (GENERATOR WARNING comments at
     *  the beginning) until the template fix of 15 Dec 2026 have the last comment and the header on one line
     *  ("... *)\rtheory X"; lines are split at \n only, see readLines); before this change, only a line starting with
     *  "theory " was renamed, so the copy kept the old theory name and every load of it failed ("Bad theory name"). */
    private static final Pattern HEADER = Pattern.compile("^(\\s*|.*?\\*\\)\\s*)theory\\s+\\S+");

    /** The lines with the theory name of the header (the first line matching HEADER) replaced by name; used for the
     *  copies of the first load and the recheck and for the sledgehammer copy. */
    static List<String> renamed(List<String> lines, String name) {
        List<String> out = new ArrayList<>(lines);
        for (int i = 0; i < out.size(); i++) {
            Matcher m = HEADER.matcher(out.get(i));
            if (m.find()) {
                out.set(i, m.group(1) + "theory " + name + out.get(i).substring(m.end()));
                break;
            }
        }
        return out;
    }

    /** The lines of a file split at \n only, each keeping a \r before it (the generated theories have \r\n in some
     *  lines). Files.readAllLines/Files.write turned every \r\n into \n, so the written-back file differed from the
     *  loaded one in more than the inserted lines (3 Dec 2026, Fang's RoboTool test: on the server path the recheck
     *  then saw the new text followed by the old one). writeLines joins them with \n, so a file read and written
     *  back unchanged is byte-identical. */
    static List<String> readLines(Path f) throws IOException {
        String t = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
        List<String> res = new ArrayList<>(java.util.Arrays.asList(t.split("\n", -1)));
        return res;
    }

    static void writeLines(Path f, List<String> lines) throws IOException {
        Files.write(f, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    /** The original lines with the done line of each given lemma replaced by the given lines. */
    static List<String> apply(List<String> original, Map<String, Lemma> lemmas, Map<String, List<String>> rep) {
        Map<Integer, List<String>> byLine = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : rep.entrySet()) byLine.put(lemmas.get(e.getKey()).doneLine, e.getValue());
        List<String> out = new ArrayList<>();
        for (int i = 0; i < original.size(); i++) {
            List<String> r = byLine.get(i + 1);
            if (r == null) out.add(original.get(i)); else out.addAll(r);
        }
        return out;
    }

    /** Text of the result, one block per lemma. A DEADLOCK_FREE lemma is one line "proved" (see 6 above); how it
     *  was proved is in proofLog. */
    public static String format(Report rep) {
        StringBuilder sb = new StringBuilder();
        for (LemmaReport lr : rep.lemmas.values()) {
            String v = lr.verdict == Verdict.DEADLOCK_FREE ? "DEADLOCK FREE"
                     : lr.verdict == Verdict.COUNTEREXAMPLE ? "COUNTEREXAMPLE" : "INCONCLUSIVE";
            sb.append(v).append(": ").append(lr.name).append("\n");
            if (lr.verdict == Verdict.DEADLOCK_FREE) {
                sb.append("   proved\n");
                continue;
            }
            sb.append("   first load: ").append(lr.firstStatus);
            if (lr.recheckStatus != null) sb.append("; recheck: ").append(lr.recheckStatus);
            sb.append("; ").append(lr.detail).append("\n");
            if (lr.sledgehammerUsed) {
                for (int k = 0; k < lr.suggestions.size(); k++) {
                    String s = lr.suggestions.get(k);
                    sb.append("   sledgehammer, subgoal ").append(k + 1).append(": ")
                      .append(s == null ? "no proof found" : s).append("\n");
                }
            }
            if (!lr.writtenBack.isEmpty()) {
                sb.append("   written back:\n");
                for (String l : lr.writtenBack) sb.append("     ").append(l.trim()).append("\n");
            }
            if (lr.counterexampleTimeout != null) {
                sb.append("   counterexample search timed out: find_counterexample stopped by its time limit (")
                  .append(lr.counterexampleTimeout).append("); nitpick and quickcheck not run\n");
            }
            if (lr.counterexample != null) {
                sb.append("   ").append(lr.counterexample.replace("\n", "\n   ")).append("\n");
            }
        }
        return sb.toString();
    }

    /** For the log only (see 6 above): how each DEADLOCK_FREE lemma was proved, the sledgehammer suggestions and
     *  the lines written back into the file. Empty if no lemma is DEADLOCK_FREE. */
    public static String proofLog(Report rep, String file) {
        StringBuilder sb = new StringBuilder();
        for (LemmaReport lr : rep.lemmas.values()) {
            if (lr.verdict != Verdict.DEADLOCK_FREE) continue;
            sb.append(lr.name).append(": first load ").append(lr.firstStatus);
            if (lr.recheckStatus != null) sb.append(", recheck after write-back ").append(lr.recheckStatus);
            sb.append(lr.writtenBack.isEmpty() ? ", proved by the method\n"
                                               : ", proved by the written-back sledgehammer proofs\n");
            for (int k = 0; k < lr.suggestions.size(); k++) {
                String s = lr.suggestions.get(k);
                sb.append("   sledgehammer, subgoal ").append(k + 1).append(": ")
                  .append(s == null ? "no proof found" : s).append("\n");
            }
            if (!lr.writtenBack.isEmpty()) {
                sb.append("   written back into ").append(file).append(":\n");
                for (String l : lr.writtenBack) sb.append("     ").append(l.trim()).append("\n");
            }
        }
        return sb.toString();
    }
}
