package circus.robocalc.robochart.epsilon.isacircus.verify;

/**
 * The legend of the DDLF_ lines (15 Dec 2026, decision of Fang): a fixed text that Verify (plugin) and dev-tools
 * DdlfCheck append at the end of the logs they write, the same in every run whatever lines occurred, so that a reader
 * of a log can understand every DDLF_ line without the code. Defined only here; dev-tools/README.md has the same table
 * (keep the two in step).
 *
 * The lines come from two places: the generated Trans-core theories (DDLF_EXPECTED, DDLF_RESULT; templates
 * circusM2T_HOLCSP_trans_core.egl and circusM2T_HOLCSP_machine_trans_core.egl) and the methods of RC_HOL-CSP
 * Proof_Methods that they use (DDLF_TIMEOUT and the warning "DDLF: ..." of ddlf_timeout; DDLF_CE_SKIPPED and
 * DDLF_CE_NO_QUICKCHECK of ddlf_counterexample_search). Every line that any of them prints is listed. Lines that
 * are no longer printed (DDLF_CE_NOT_NEEDED, DDLF_CE_NO_SUBGOAL, removed on 15 Dec 2026 because they do not affect
 * the verdict) are not listed. When a DDLF_ line is added or changed there, change this text and the README.
 */
public final class DdlfLegend {
    private DdlfLegend() { }

    public static final String TEXT = String.join("\n",
        "========== Legend of the DDLF_ lines ==========",
        "While a Trans-core theory is loaded, Isabelle prints lines that start with DDLF_. The deadlock-freedom check",
        "reads DDLF_EXPECTED, DDLF_RESULT and DDLF_TIMEOUT to decide its verdicts; the other lines only explain them.",
        "This legend is the same in every run; a line listed here need not occur in this run. <lemma> is the name of",
        "a lemma of the theory: X_trans_core_ddlf states that state machine X is deadlock free at the level of its",
        "transitions, X_trans_core_findcounterexample searches for a counterexample to the same statement.",
        "",
        "DDLF_EXPECTED <n>",
        "  The theory contains n deadlock-freedom lemmas (one per state machine), so n DDLF_RESULT lines are expected.",
        "  If fewer arrive, the load stopped early; a lemma without a DDLF_RESULT line is not checked (INCONCLUSIVE).",
        "DDLF_RESULT <lemma> PROVED",
        "  The deadlock-freedom lemma is proved and its proof uses no oracle (no sorry). Verdict: DEADLOCK FREE.",
        "DDLF_RESULT <lemma> FAILED",
        "  The proof method did not prove the lemma. If no counterexample was found, sledgehammer is tried on the",
        "  remaining subgoals; if it proves all of them, its proofs are written into the file and the file is loaded",
        "  again. Verdict: DEADLOCK FREE if that recheck reports PROVED without any error, COUNTEREXAMPLE if nitpick or",
        "  quickcheck found a counterexample, otherwise INCONCLUSIVE.",
        "DDLF_RESULT <lemma> TIMEOUT <time>",
        "  The proof method was stopped by its time limit (60 s) and the lemma is not proved; sledgehammer is not",
        "  tried. Verdict: COUNTEREXAMPLE if a counterexample was found, otherwise INCONCLUSIVE.",
        "DDLF_RESULT <lemma> ORACLE <names>",
        "  The lemma was proved only with the help of an oracle such as sorry, so it does not count as proved.",
        "  Verdict: COUNTEREXAMPLE if a counterexample was found, otherwise INCONCLUSIVE.",
        "DDLF_RESULT <lemma> MISSING",
        "  The theory has no theorem of that name, usually because its proof failed and the lemma was not entered.",
        "  If the load also reports \"Failed to finish proof\" inside the lemma, it is treated as FAILED; otherwise the",
        "  verdict is INCONCLUSIVE (or COUNTEREXAMPLE if a counterexample was found).",
        "DDLF_TIMEOUT <lemma> <time>",
        "  A step with a time limit was stopped by it. For X_trans_core_ddlf it is the proof method (60 s); the lemma",
        "  then gets DDLF_RESULT ... TIMEOUT. For X_trans_core_findcounterexample it is find_counterexample (900 s); the",
        "  result then says \"counterexample search timed out\" and no counterexample is available for that machine.",
        "DDLF: proof method stopped by its time limit (<time>); goal left unchanged",
        "  A warning printed together with DDLF_TIMEOUT, at the step that was stopped. It is not an error: the load",
        "  goes on with the next lemma.",
        "DDLF_CE_SKIPPED <lemma>: counterexample search stopped by its time limit, so nitpick and quickcheck were",
        "    not run; the result is inconclusive unless sledgehammer proves the deadlock-freedom lemma.",
        "  find_counterexample was stopped by its time limit (see DDLF_TIMEOUT), so no counterexample can be reported",
        "  for this machine. The deadlock-freedom lemma is INCONCLUSIVE unless it is proved (by the method or by the",
        "  written-back sledgehammer proofs).",
        "DDLF_CE_NO_QUICKCHECK <lemma>: only nitpick was run; quickcheck cannot evaluate constants that are only",
        "    declared (declared in the model without a definition), and the transitions use such constants.",
        "  A counterexample can still come from nitpick; if nitpick finds none, the verdict does not change because",
        "  of this line. A comment in the theory before the search names the constants.",
        "",
        "No DDLF_CE_ line is printed when the deadlock-freedom lemma is already proved: then the counterexample search",
        "is skipped, because there is nothing to search for.",
        "===============================================");
}
