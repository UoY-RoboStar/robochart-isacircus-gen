# dev-tools

Command-line tools to run the generator without the RoboTool user interface, for regressions and
diagnosis. They compile against the jars of an installed RoboTool and use the same loader class as the
plugin (`circus.robocalc.robochart.epsilon.isacircus.loader.RctLoader`, in the plugin's `src/`).

    dev-tools/build.sh [RoboTool dir]      # default ~/tools/robotool-1.3.2026102101; output in dev-tools/build/
    dev-tools/run.sh <Tool> <arguments>

| Tool | Arguments | What it does |
|---|---|---|
| `LoadRct` | `<file.rct> <project root> [closure\|all]` | loads the model with `RctLoader`; prints how the files were chosen (closure, folder or project fallback), the files read, the event references of the selected file, and ambiguity warnings |
| `GenAll` | `<file.rct> <project root> <erules dir> <circus_metamodel.ecore> <out dir> <tag> [closure\|all\|single] [extra=<dir>] [rcpkg] [alltemplates] [nocheck]` | runs `RC2Z.eol` and `circusM2T_HOLCSP.egl` as the plugin does; writes `<out>/<base>_circus.model` and `<out>/HOLCSP_<base>_<tag>.thy` (theory name `HOLCSP_<base>_<tag>`). `single` loads the selected file alone (the plugin's former behaviour). Before the generation (29 Nov 2026), as the plugin: RoboTool's checks and the reserved names (`docs/RESERVED_NAMES.md`); a refused model prints `CHECK ERROR <file>:<line> <message>` and exits with code 3; `nocheck` skips the checks (development tests only) |
| `ParseCheck` | `<file.eol\|file.egl>...` | parses the files with the Epsilon engine and prints the parse problems |

`GenAll` options: `extra=<dir>` registers every `.ecore` of `<dir>` in the global EPackage registry before running
(RoboTool registers all its metamodels; several, e.g. PRISM, physmod, Circus, have classes with RoboChart's
names); `rcpkg` creates the RC model with the RoboChart package, as the plugin does since 5 Nov 2026; without it
the RC model looks classes up in the global registry. Test of 5 Nov 2026 (Legitimate item 2, 8 extra metamodels
from RoboTool's jars): all variants run; the extra metamodels change only the order of commutative operands.

`closure` (default) is what the plugin does: the selected file, the files of its package and, recursively,
of the imported packages (text scan of the sources under the project root, generated folders such as
`csp-gen/`, `hol-csp_gen/`, `src-gen/` excluded); fallback to the folder, then the project, if references
remain unresolved. `all` reads all source files under the project root.

Example (Legitimate, templates and RC2Z.eol of the working tree):

    G=circus.robocalc.robochart.epsilon.isacircus
    E=~/Git/RoboChart-Deadlock-HOLCSP-AG-dev/robochart-models/dti/enriched
    dev-tools/run.sh GenAll $E/Adaptation_Legitimate.rct $E $G/erules $G/metamodels/circus_metamodel.ecore /tmp/out dev

The generated theory can then be checked with `isabelle process_theories -l RC_HOL-CSP -f <file>.thy`.
By default only the HOL-CSP template is run; with `alltemplates` also `circusM2T.egl`
(`IsaCircus_enriched_<base>_<tag>.thy`) and the per-machine output (3 Dec 2026): `HOLCSP_common_<base>_<tag>.thy` and,
for each state machine `<m>` (owner of its node identifier type), `HOLCSP_trans_core_<m>_<tag>.thy` and
`HOLCSP_stm_core_<m>_<tag>.thy` (the Trans core of the whole model is no longer generated),
on the same Z model, as `CircusM2T.egx` does.
Each template is caught on its own, as in the plugin (`PartialOutput.java` in the plugin's package
`...isacircus.m2t`, compiled by `build.sh`): a template that throws writes the text generated so far, with
`INCOMPLETE` at the beginning and `GENERATOR ERROR` and an `ML` error command at the end, GenAll prints
`INCOMPLETE <file>: <reason>` and ends with exit code 2 after all templates; the other templates still run.
A failure of `RC2Z.eol` stops GenAll as before (no theory).
Warnings of `RC2Z.eol` (attribute `generatorNote` of the Z model, read by `GeneratorNotes.java`; at present the
name clash of functions of imported packages, GG; the exit-action check of composite states was removed on
23 Nov 2026) are printed as lines `GENERATOR WARNING: ...` after the model-to-model step;
they do not stop GenAll.

## DdlfCheck: batch deadlock-freedom check of Trans-core theories

`dev-tools/run.sh DdlfCheck [--out DIR] [--safety SECONDS] [--in-place] THY...` checks generated Trans-core
theories with the same logic as the plugin's Verify (class `verify/DdlfVerifier`): load the theory; for every
`_ddlf` lemma that the method leaves with remaining subgoals, sledgehammer on each subgoal (one extra load of a copy);
write the full suggestions back (`subgoal using … by …`, one per subgoal) and load again; only a DDLF_RESULT PROVED
line counts. Verdicts: DEADLOCK FREE, COUNTEREXAMPLE (nitpick, not potentially spurious, or quickcheck in the
`_findcounterexample` lemma), INCONCLUSIVE (method time limit, method failed, no sledgehammer proof, recheck failed).

- Each THY is copied into `DIR/<n>/` (default `ddlf-check-out`), with the theories it imports from its own folder (e.g. the common theory of a per-machine Trans core; since 15 Dec 2026), and checked there; the input is not changed. With
  `--in-place` the file itself is checked and the proofs are written back into it.
- Isabelle: `isabelle process_theories -l RC_HOL-CSP -O -f THY`, one load at a time, through
  `dev-tools/isabelle-run.sh` (setsid; records the process groups of all descendants and stops exactly those;
  memory guard MEMMIN, default 2500 MB of MemAvailable; safety limit `--safety`, default 7200 s per load). The time
  limit of the proof methods themselves is in the theory (`ddlf_timeout`, RC_HOL-CSP `Proof_Methods`: 60 s for
  `deadlock_free_trans`, 900 s for `find_counterexample`; when the latter is stopped, `ddlf_counterexample_search`
  runs neither nitpick nor quickcheck and the result says "counterexample search timed out").
- Output: per lemma the verdict, the DDLF_RESULT of the first load and of the recheck, the sledgehammer suggestions,
  the lines written back and whether `find_counterexample` was stopped by its time limit; the table
  `DIR/summary.tsv`; the logs in `DIR/logs/` (`<theory>.<n>.log` and `.procs`).
- Needs RC_HOL-CSP with `ddlf_timeout` and `deadlock_free_trans` (AG-dev `Proof_Methods.thy`).
- Legend of the DDLF_ lines (since 15 Dec 2026): at the end of every run DdlfCheck prints the fixed legend below on
  standard output; it is also appended to every log in `DIR/logs/` and, with `--raw FILE`, to FILE. The plugin's
  Verify appends it to its `isabelle_log` file and writes it to `~/.isacircus/compile.log` and the Error Log. The text
  is defined once, in `verify/DdlfLegend.java`; the table here is the same text (keep the two in step).

  The verdicts use only DDLF_EXPECTED, DDLF_RESULT and DDLF_TIMEOUT; the other lines only explain them. `<lemma>`:
  `X_trans_core_ddlf` states that machine X is deadlock free at the level of its transitions,
  `X_trans_core_findcounterexample` searches for a counterexample to the same statement.

  | Line | Meaning and effect on the verdict |
  |---|---|
  | `DDLF_EXPECTED <n>` | The theory has n deadlock-freedom lemmas (one per state machine), so n DDLF_RESULT lines are expected. If fewer arrive, the load stopped early; a lemma without a DDLF_RESULT line is not checked (INCONCLUSIVE). |
  | `DDLF_RESULT <lemma> PROVED` | The lemma is proved and its proof uses no oracle (no sorry). DEADLOCK FREE. |
  | `DDLF_RESULT <lemma> FAILED` | The proof method did not prove the lemma. If no counterexample was found, sledgehammer is tried on the remaining subgoals; if it proves all of them, its proofs are written into the file and the file is loaded again. DEADLOCK FREE if that recheck reports PROVED without any error, COUNTEREXAMPLE if nitpick or quickcheck found a counterexample, otherwise INCONCLUSIVE. |
  | `DDLF_RESULT <lemma> TIMEOUT <time>` | The proof method was stopped by its time limit (60 s); the lemma is not proved and sledgehammer is not tried. COUNTEREXAMPLE if a counterexample was found, otherwise INCONCLUSIVE. |
  | `DDLF_RESULT <lemma> ORACLE <names>` | The lemma was proved only with an oracle such as sorry and does not count as proved. COUNTEREXAMPLE if a counterexample was found, otherwise INCONCLUSIVE. |
  | `DDLF_RESULT <lemma> MISSING` | No theorem of that name, usually because its proof failed and the lemma was not entered. With a "Failed to finish proof" error inside the lemma it is treated as FAILED; otherwise INCONCLUSIVE (or COUNTEREXAMPLE if a counterexample was found). |
  | `DDLF_TIMEOUT <lemma> <time>` | A step with a time limit was stopped by it: for `X_trans_core_ddlf` the proof method (60 s; the lemma then gets TIMEOUT), for `X_trans_core_findcounterexample` `find_counterexample` (900 s; the result says "counterexample search timed out" and no counterexample is available for that machine). |
  | `DDLF: proof method stopped by its time limit (<time>); goal left unchanged` | Warning printed with DDLF_TIMEOUT at the stopped step. Not an error: the load goes on. |
  | `DDLF_CE_SKIPPED <lemma>: counterexample search stopped by its time limit, so nitpick and quickcheck were not run; the result is inconclusive unless sledgehammer proves the deadlock-freedom lemma.` | No counterexample can be reported for this machine. The lemma is INCONCLUSIVE unless it is proved (by the method or by the written-back sledgehammer proofs). |
  | `DDLF_CE_NO_QUICKCHECK <lemma>: only nitpick was run; quickcheck cannot evaluate constants that are only declared (declared in the model without a definition), and the transitions use such constants.` | A counterexample can still come from nitpick; if it finds none, this line does not change the verdict. A comment in the theory names the constants. |

  No DDLF_CE_ line is printed when the deadlock-freedom lemma is already proved: the counterexample search is then
  skipped, because there is nothing to search for.
