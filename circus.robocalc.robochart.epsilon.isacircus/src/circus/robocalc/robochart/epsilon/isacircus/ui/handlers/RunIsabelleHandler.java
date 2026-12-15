package circus.robocalc.robochart.epsilon.isacircus.ui.handlers;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;

import circus.robocalc.robochart.epsilon.isacircus.verify.DdlfLegend;
import circus.robocalc.robochart.epsilon.isacircus.verify.DdlfVerifier;
import circus.robocalc.robochart.epsilon.isacircus.verify.ServerRunner;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsole;
import org.eclipse.ui.console.IConsoleManager;
import org.eclipse.ui.console.MessageConsole;
import org.eclipse.ui.console.MessageConsoleStream;
import org.eclipse.ui.handlers.HandlerUtil;

public class RunIsabelleHandler extends AbstractHandler {

    private static final String ISABELLE_NAME = "isabelle";
    private static final int SERVER_PORT = 4711;
    private static final String SESSION_NAME = "RC_HOL-CSP";

    // No kill timeout per load: the proof method has its own time limit inside the theory (ddlf_timeout, 60 s);
    // a load is stopped only by this wide safety limit, by the memory guard or by cancelling.
    private static final long SAFETY_LIMIT_MS = 2 * 3600 * 1000L;   // 2 hours
    private static final long MEMORY_GUARD_MB = 1500;               // stop when MemAvailable falls below this

    // Static state for session reuse across invocations
    private static String isabellePath = null;
    private static String sessionId = null;
    private static boolean serverRunning = false;

    IFile inputFile;

    // ── Entry point ──────────────────────────────────────────────────────────
    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        IStructuredSelection selection = HandlerUtil.getCurrentStructuredSelection(event);
        if (!(selection.getFirstElement() instanceof IFile)) return null;

        inputFile = (IFile) selection.getFirstElement();
        if (!inputFile.getFileExtension().equals("thy")) return null;

        org.eclipse.core.runtime.jobs.Job job =
            new org.eclipse.core.runtime.jobs.Job("Isabelle Verification") {
                @Override
                protected org.eclipse.core.runtime.IStatus run(
                        org.eclipse.core.runtime.IProgressMonitor monitor) {
                    try {
                        runVerification(monitor);
                    } catch (Exception e) {
                        return new org.eclipse.core.runtime.Status(
                            org.eclipse.core.runtime.IStatus.ERROR,
                            "circus.robocalc.robochart.epsilon.isacircus",
                            "Isabelle verification failed: " + e.getMessage(), e);
                    }
                    return org.eclipse.core.runtime.Status.OK_STATUS;
                }
            };
        job.setUser(true);
        job.schedule();
        return null;
    }

    // ── Main verification logic ───────────────────────────────────────────────
    private void runVerification(org.eclipse.core.runtime.IProgressMonitor monitor)
            throws IOException, InterruptedException {

        MessageConsole console = getOrCreateConsole("Isabelle Verification");
        MessageConsoleStream out = console.newMessageStream();
        showConsole(console);
        console.clearConsole();

        String thyAbsPath = new File(inputFile.getLocationURI()).getAbsolutePath();
        String theoryPath = thyAbsPath.endsWith(".thy")
            ? thyAbsPath.substring(0, thyAbsPath.length() - 4) : thyAbsPath;
        String thyFileName = theoryPath.substring(theoryPath.lastIndexOf("/") + 1);

        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
        String projectDir = new File(inputFile.getProject().getLocationURI()).getAbsolutePath();
        String logDir = projectDir + "/isabelle_log";
        new File(logDir).mkdirs();
        String logPath = logDir + "/" + thyFileName + "_" + timestamp + ".log";

        PrintWriter logWriter = null;
        try {
            logWriter = new PrintWriter(new FileWriter(logPath, StandardCharsets.UTF_8));
            DualOutput dual = new DualOutput(out, logWriter);

            if (monitor.isCanceled()) { dual.println("⛔ Cancelled."); return; }
            if (isabellePath == null) {
                dual.println("TASK 1: Detecting Isabelle path...");
                isabellePath = findIsabelleExecutable();
                dual.println("✅ Isabelle detected at: " + isabellePath);
            } else {
                dual.println("TASK 1: Isabelle path already known: " + isabellePath);
            }

            if (monitor.isCanceled()) { dual.println("⛔ Cancelled."); return; }
            if (!serverRunning) {
                dual.println("\nTASK 2: Starting Isabelle server...");
                startIsabelleServer(isabellePath, dual);
                dual.println("\nTASK 3: Checking if Isabelle server is running...");
                boolean running = checkIsabelleServer(isabellePath, dual);
                if (!running) throw new IOException("Isabelle server is not running.");
                dual.println("✅ Isabelle server is running.");
                serverRunning = true;
            } else {
                dual.println("\nTASK 2 & 3: Isabelle server already running.");
            }

            if (monitor.isCanceled()) { dual.println("⛔ Cancelled."); return; }
            if (sessionId == null) {
                dual.println("\nTASK 4: Connecting to Isabelle client...");
                startIsabelleClient(isabellePath, dual);
                dual.println("\nTASK 5: Starting " + SESSION_NAME + " session...");
                sessionId = sendCommandAndGetSessionId(
                    "{\"session\": \"" + SESSION_NAME + "\"}", "session_start", dual);
                dual.println("✅ Session started. Session ID: " + sessionId);
            } else {
                dual.println("\nTASK 4 & 5: Reusing existing session: " + sessionId);
            }

            if (monitor.isCanceled()) { dual.println("⛔ Cancelled."); return; }
            dual.println("\nTASK 6: Running Theory File...");
            runTheoryFile(theoryPath, thyAbsPath, dual, monitor);

            dual.println("\nLog saved to: " + logPath);
            // 15 Dec 2026 (decision of Fang): the fixed legend of the DDLF_ lines (DdlfLegend, the one definition) at
            // the end of the logs of every Verify run: the run's isabelle_log file (the DDLF_ lines are in the raw
            // server answers written there), and ~/.isacircus/compile.log with the Error Log (one entry). Not in the
            // Console: the Console shows the result, not the DDLF_ lines.
            dual.logOnly("\n" + DdlfLegend.TEXT);
            CompileLog.info("Verify " + thyAbsPath + " finished (log " + logPath + ").\n" + DdlfLegend.TEXT);
            try {
                inputFile.getProject().refreshLocal(IResource.DEPTH_INFINITE, null);
            } catch (Exception e) { /* ignore */ }

        } catch (IOException e) {
            if (logWriter != null) logWriter.println("ERROR: " + e.getMessage());
            sessionId = null;
            serverRunning = false;
            throw e;
        } finally {
            if (logWriter != null) logWriter.close();
            try { out.close(); } catch (IOException e) { /* ignore */ }
        }
    }

    // ── Run the deadlock-freedom check (shared with the batch tool dev-tools DdlfCheck) ──────
    //
    // All _ddlf lemmas of the file, one verdict each (DdlfVerifier):
    //   DEADLOCK FREE   DDLF_RESULT PROVED, by the method or after the write-back of sledgehammer's proofs
    //                   (one "subgoal <full suggestion>" line per remaining subgoal) and a recheck; the result shows
    //                   only "proved" in both cases, the way it was proved and the written lines are logged;
    //   COUNTEREXAMPLE  not proved, and nitpick (not "potentially spurious") or quickcheck found a counterexample in
    //                   the lemma X_findcounterexample of the same machine;
    //   INCONCLUSIVE    everything else (the method's time limit of 60 s inside the theory, method failed,
    //                   sledgehammer found nothing, recheck not PROVED: the written lines are taken back, ...).
    // Isabelle loads have no kill timeout of their own, only a wide safety limit and a memory guard.
    private void runTheoryFile(String theoryPath, String thyAbsPath,
            DualOutput dual, org.eclipse.core.runtime.IProgressMonitor monitor)
            throws IOException, InterruptedException {

        dual.println("➡ Checking: " + thyAbsPath);
        ServerRunner runner = new ServerRunner(isabellePath, ISABELLE_NAME, sessionId,
            SAFETY_LIMIT_MS, MEMORY_GUARD_MB, monitor::isCanceled, dual::logOnly);
        DdlfVerifier verifier = new DdlfVerifier(runner, dual::println);
        DdlfVerifier.Report report = verifier.verify(Paths.get(thyAbsPath));

        // 14 Dec 2026 (decision of Fang): "Cancelled" only when the server really stopped a load (DdlfVerifier
        // Report.stopped); if the loads had already finished, the result below is the real one and its notes say that
        // Cancel was pressed after the end of the load
        if (monitor.isCanceled() && report.stopped) { dual.println("⛔ Cancelled: the server stopped the load."); }
        dual.println("\n========== VERIFICATION RESULT ==========");
        if (report.lemmas.isEmpty()) {
            dual.println("⚠️  No _ddlf lemma and no DDLF_RESULT line found: nothing was checked.");
        }
        for (String line : DdlfVerifier.format(report).split("\n")) {
            String l = line;
            if (l.startsWith("DEADLOCK FREE")) l = "✅ " + l;
            else if (l.startsWith("COUNTEREXAMPLE")) l = "🔍 " + l;
            else if (l.startsWith("INCONCLUSIVE")) l = "❓ " + l;
            dual.println(l);
        }
        if (report.expected >= 0 && report.expected != report.lemmas.size()) {
            dual.println("⚠️  DDLF_EXPECTED " + report.expected + ", lemmas reported: " + report.lemmas.size());
        }
        // How the DEADLOCK FREE lemmas were proved (method or written-back sledgehammer lines) and which lines were
        // written into the file: log only, not in the result (decision of Fang, 14 Dec 2026; DdlfVerifier, point 6).
        String proofLog = DdlfVerifier.proofLog(report, thyAbsPath);
        if (!proofLog.isEmpty()) {
            dual.logOnly(proofLog);
            CompileLog.info("Verify " + thyAbsPath + ":\n" + proofLog);
        }
        for (String n : report.notes) dual.println("ℹ️  " + n);
        dual.println("Isabelle loads: " + report.loads);
        dual.println("==========================================\n");
    }

    // ── Shutdown ──────────────────────────────────────────────────────────────
    public static void shutdown() {
        try {
            if (sessionId != null && isabellePath != null) {
                stopSessionStatic();
                sessionId = null;
            }
            if (serverRunning && isabellePath != null) {
                stopIsabelleServerStatic();
                serverRunning = false;
            }
        } catch (IOException e) { /* ignore */ }
    }

    private static void stopSessionStatic() throws IOException {
        Process process = new ProcessBuilder(isabellePath, "client", "-n", ISABELLE_NAME).start();
        try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(process.getOutputStream()));
             BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
            writer.write("session_stop {\"session_id\": \"" + sessionId + "\"}\n");
            writer.flush();
            String response;
            while ((response = reader.readLine()) != null) {
                if (response.contains("\"ok\":true")) break;
            }
        }
    }

    private static void stopIsabelleServerStatic() throws IOException {
        ProcessBuilder pb = new ProcessBuilder(isabellePath, "server",
            "-n", ISABELLE_NAME, "-x");
        pb.redirectErrorStream(true);
        Process process = pb.start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            while (reader.readLine() != null) { /* consume */ }
        }
    }

    // ── Find Isabelle executable ──────────────────────────────────────────────
    /* 3 Dec 2026 (Fang's RoboTool test): started from the desktop icon, RoboTool does not have the PATH of the
       user's shell, and "which isabelle" failed ("Isabelle not found in PATH"). Now, in this order:
       1. the setting: the Java system property isacircus.isabelle (a line -Disacircus.isabelle=<path> after -vmargs
          in RoboTool's eclipse.ini), the environment variable ISACIRCUS_ISABELLE, or the first line of the file
          ~/.isacircus/isabelle_path; each is the path of the isabelle executable (…/bin/isabelle);
       2. isabelle in RoboTool's PATH;
       3. isabelle in the PATH of a login shell (bash -lc "command -v isabelle"), which reads the user's profile;
       4. common install locations, bin/isabelle in the folders Isabelle<version> of the home folder, of ~/Isabelle,
          of /opt, of /usr/local and of ~/Applications (Isabelle<version>.app, macOS); releases before release
          candidates, then the newest name first. The console names the executable found (TASK 1).
       If none is found, the error says where to set the path. */
    static final String SETTING_FILE = System.getProperty("user.home") + "/.isacircus/isabelle_path";

    private String findIsabelleExecutable() throws IOException {
        java.util.List<String> tried = new java.util.ArrayList<>();
        String[] settings = { System.getProperty("isacircus.isabelle"), System.getenv("ISACIRCUS_ISABELLE"), readSettingFile() };
        String[] settingNames = { "system property isacircus.isabelle", "environment variable ISACIRCUS_ISABELLE", SETTING_FILE };
        for (int i = 0; i < settings.length; i++) {
            if (settings[i] == null || settings[i].trim().isEmpty()) continue;
            File f = new File(settings[i].trim());
            if (f.isFile() && f.canExecute()) return f.getAbsolutePath();
            throw new IOException("The Isabelle path set in the " + settingNames[i] + " (" + settings[i].trim()
                + ") is not an executable file. Set the path of .../Isabelle<version>/bin/isabelle there.");
        }
        boolean win = System.getProperty("os.name").toLowerCase().contains("win");
        String p = firstLine(new ProcessBuilder(win ? "where" : "which", "isabelle"));
        if (p != null) return p;
        tried.add("PATH");
        if (!win) {
            p = firstLine(new ProcessBuilder("bash", "-lc", "command -v isabelle"));
            if (p != null && new File(p).isFile()) return p;
            tried.add("PATH of a login shell");
        }
        String home = System.getProperty("user.home");
        java.util.List<File> candidates = new java.util.ArrayList<>();
        for (String[] dirPat : new String[][] { { home, "Isabelle" }, { home + "/Isabelle", "Isabelle" },
                { "/opt", "Isabelle" }, { "/usr/local", "Isabelle" }, { home + "/Applications", "Isabelle" } }) {
            File[] ds = new File(dirPat[0]).listFiles((d, n) -> n.startsWith(dirPat[1]));
            if (ds == null) continue;
            // releases before release candidates (Isabelle2025-RC3 would otherwise come before Isabelle2025-2),
            // then the newest name first
            java.util.Arrays.sort(ds, (x, y) -> {
                boolean rx = x.getName().contains("-RC"), ry = y.getName().contains("-RC");
                if (rx != ry) return rx ? 1 : -1;
                return y.getName().compareTo(x.getName());
            });
            for (File d : ds) {
                File exe = new File(d, "bin/isabelle");
                if (exe.isFile() && exe.canExecute()) candidates.add(exe);
            }
            tried.add(dirPat[0] + "/" + dirPat[1] + "*/bin/isabelle");
        }
        if (!candidates.isEmpty()) return candidates.get(0).getAbsolutePath();
        throw new IOException("Isabelle not found (looked in: " + String.join(", ", tried) + "). Set the path of the "
            + "isabelle executable (.../Isabelle<version>/bin/isabelle) in one of: the file " + SETTING_FILE
            + " (one line), the environment variable ISACIRCUS_ISABELLE, or a line -Disacircus.isabelle=<path> after "
            + "-vmargs in RoboTool's eclipse.ini; then run Verify again.");
    }

    private static String readSettingFile() {
        try {
            java.util.List<String> ls = java.nio.file.Files.readAllLines(new File(SETTING_FILE).toPath());
            return ls.isEmpty() ? null : ls.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstLine(ProcessBuilder pb) {
        try {
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String path = reader.readLine();
                process.waitFor();
                if (path != null && !path.trim().isEmpty()) return path.trim();
            }
        } catch (Exception e) { /* not found */ }
        return null;
    }

    // ── Start Isabelle server ─────────────────────────────────────────────────
    private void startIsabelleServer(String isabellePath, DualOutput out) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(isabellePath, "server",
            "-n", ISABELLE_NAME, "-p", String.valueOf(SERVER_PORT));
        pb.redirectErrorStream(true);
        Process process = pb.start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                out.println("⬅ [Isabelle Server] " + line);
                if (line.startsWith("server")) {
                    out.println("✅ Isabelle server started successfully.");
                    break;
                }
            }
        }
    }

    // ── Check Isabelle server ─────────────────────────────────────────────────
    private boolean checkIsabelleServer(String isabellePath, DualOutput out) throws IOException {
        Process process = new ProcessBuilder(isabellePath, "server", "-l").start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line = reader.readLine();
            if (line == null) return false;
            out.println("⬅ [Isabelle Server Check] " + line);
            return line.contains(ISABELLE_NAME);
        }
    }

    // ── Start Isabelle client ─────────────────────────────────────────────────
    private void startIsabelleClient(String isabellePath, DualOutput out) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(isabellePath, "client", "-n", ISABELLE_NAME);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("OK")) {
                    out.println("✅ Isabelle client connected successfully.");
                    break;
                }
            }
        }
    }

    // ── Send session_start and get session ID ─────────────────────────────────
    private String sendCommandAndGetSessionId(String jsonPayload, String command,
            DualOutput out) throws IOException {
        Process process = new ProcessBuilder(isabellePath, "client", "-n", ISABELLE_NAME).start();
        try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(process.getOutputStream()));
             BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {

            String fullCommand = command + " " + jsonPayload + "\n";
            writer.write(fullCommand);
            writer.flush();
            out.println("➡ Sent: " + fullCommand.trim());

            String response;
            String sid = null;
            while ((response = reader.readLine()) != null) {
                out.println("⬅ [Session Raw] " + response);
                if (response.contains("FINISHED") && response.contains("\"session_id\"")) {
                    out.println("⬅ [Session Start] FINISHED");
                    sid = response.split("\"session_id\":\"")[1].split("\"")[0];
                    break;
                } else if (response.contains("FAILED")) {
                    out.println("⬅ [Session Start] FAILED: " + response);
                    break;
                } else if (response.contains("\"message\"")) {
                    try {
                        String message = response.split("\"message\":\"")[1].split("\"")[0];
                        out.println("⬅ [Session Start] " + message);
                    } catch (Exception e) { /* ignore */ }
                }
            }
            if (sid == null) throw new IOException("Failed to retrieve session_id.");
            return sid;
        }
    }

    // ── DualOutput: Console + log file ───────────────────────────────────────
    private static class DualOutput {
        private final MessageConsoleStream console;
        private final PrintWriter log;
        DualOutput(MessageConsoleStream console, PrintWriter log) {
            this.console = console;
            this.log = log;
        }
        void println(String msg) {
            try { console.println(msg); } catch (Exception e) { /* ignore */ }
            log.println(msg);
            log.flush();
        }
        void logOnly(String msg) {
            log.println(msg);
            log.flush();
        }
    }

    // ── Eclipse Console helpers ───────────────────────────────────────────────
    private MessageConsole getOrCreateConsole(String name) {
        IConsoleManager manager = ConsolePlugin.getDefault().getConsoleManager();
        for (IConsole c : manager.getConsoles()) {
            if (name.equals(c.getName()) && c instanceof MessageConsole)
                return (MessageConsole) c;
        }
        MessageConsole c = new MessageConsole(name, null);
        manager.addConsoles(new IConsole[]{c});
        return c;
    }

    private void showConsole(MessageConsole console) {
        ConsolePlugin.getDefault().getConsoleManager().showConsoleView(console);
    }
}
