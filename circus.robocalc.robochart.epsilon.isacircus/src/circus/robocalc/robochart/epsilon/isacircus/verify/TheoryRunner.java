package circus.robocalc.robochart.epsilon.isacircus.verify;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Loads one theory file in Isabelle (session RC_HOL-CSP) and returns the messages about it. Two implementations:
 *  {@link ServerRunner} (the plugin: isabelle server/client, use_theories) and {@link ProcessTheoriesRunner}
 *  (batch: isabelle process_theories). A runner only has a wide safety limit and a memory guard; the proof method
 *  has its own time limit inside the theory (method ddlf_timeout of the library). */
public interface TheoryRunner {

    Result run(Path thy) throws IOException, InterruptedException;

    /** true once the user has asked to stop the whole check (the plugin's Cancel); then no further load is started.
     *  The batch runner has no such request. (14 Dec 2026) */
    default boolean stopRequested() {
        return false;
    }

    class Result {
        public final List<IsaMessage> messages = new ArrayList<>();
        /** true if the load was stopped (safety limit, memory guard, cancellation) or did not finish normally;
         *  then the absence of a DDLF_RESULT line means "not checked", never "failed". */
        public boolean aborted = false;
        public String abortReason = null;
        /** false if Isabelle reported any error in any theory of the load (server: FINISHED ok:false or an error;
         *  batch: exit code not 0 or an error message). */
        public boolean ok = true;
        /** the error messages of the load, all theories, each as "line N: text" (3 Dec 2026). */
        public final List<String> errors = new ArrayList<>();
        /** a remark for the user about this load, or null; e.g. that Cancel was pressed when the load had already
         *  finished (then the load is not aborted and its messages are its full result; 14 Dec 2026). */
        public String note = null;
    }
}
