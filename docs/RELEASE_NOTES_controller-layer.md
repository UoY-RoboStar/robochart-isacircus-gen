# Release notes: controller layer (DRAFT, branch controller-layer, not released)

Draft started 29 Nov 2026. Controllers, operations and modules (docs/CONTROLLER_PLAN.md) are added here at the
preparation of the merge; the two items below were done on 29 Nov 2026.

## New: the model is checked before anything is generated

The IsaCircus menu command now checks the model first and generates nothing if the model has an error
(`ModelChecks`; details in `docs/RESERVED_NAMES.md`):

- RoboTool's own checks of every file read (the selected file, its package and the imported packages): syntax,
  linking (unresolved names) and the RoboChart validator, the checks that the RoboTool editor shows as markers.
  Before, a model with such errors was translated anyway (the plugin did not run the validator), with
  wrong or incomplete output, or the generation stopped far from the cause.
- The names of the model against the names reserved by the generator: the generator's own names (`share`,
  `terminate`, `aviol`, `gviol`, `SSTOP`, `assume`, `guar`, ...), names with `__` or with `_` at the beginning or
  the end, Isabelle keywords and HOL-CSP names as names of types, enumeration literals and functions (the names
  printed bare), and names that coincide with a generated channel. One list, `ReservedNames.java`.

With an error, a dialog lists the errors (file, line, message) and asks to fix them in RoboTool; the same lines go
to the console (Error Log) and `~/.isacircus/compile.log`. Warnings alone (e.g. RoboTool's "the whole condition is
ignored" for a timed condition) are logged and the generation goes on. A model that cannot be loaded (unresolved
references) now also gets its errors listed with their lines. dev-tools `GenAll` makes the same checks (exit code 3
for a refused model; option `nocheck` for development tests).

## Changed: timed constructs on every level

A transition condition with `since(C)` or `sinceEntry(S)` is ignored as a whole, with a GENERATOR WARNING; `wait`
and the clock reset `#C` are `Skip`; a statement with a deadline is its statement; transition deadlines and clock
resets are ignored. This is RoboTool's untimed CSP-M (docs/SEMANTICS_DIFFERENCES.md entry 36), now for state
machines, controllers and modules alike. Before, a state machine or controller with a timed condition stopped the
generation ("The 'no null' constraint is violated"), and `wait`, `#C` and deadline statements were left out
(GENERATOR_ERROR_missing_action); `sinceEntry` was not recognised at all. A deadlock-freedom result for such a model
is about the untimed abstraction, not about the timed model.

An expression that the generator does not translate (e.g. a set comprehension) is now the marker
`GENERATOR_ERROR_expression_<kind>` on every level (Isabelle stops there, with the kind in the name), instead of
stopping the generation; an untranslated precondition of a function still gives
`GENERATOR_ERROR_untranslated_precondition_<f>`.

## Fixed: models whose definitions are in other files (HH)

A model that uses definitions of other files (an interface, a record or enumeration type, a state machine referenced
by a controller) is now translated with the definitions it references, and only with those. Before, the referenced
files were absorbed only for a model with a module, so such a model stopped in M2M ("Called feature 'name' on
undefined object", "Called method 'FQN' on undefined object"): a state machine requiring an interface of another
file with a variable without initial value; a variable of a record type of another file whose field type is in a
third file (AgriRobot UVCController.rct, Controller.rct); a controller whose state machines are all in another file
(AgriRobot Modeswitcher.rct). And in a model with a module, the types and functions of every absorbed file were
declared, used or not. The output of models without references to other files is unchanged.

Required constants (JJ, fixed 29 Nov 2026, 204b98e): the constants of the required interfaces of a state machine
are declared as consts, each name once (a constant that a controller declares and a machine requires is declared by
the controller only). Before, a state machine without controller that requires a constant did not load (the LRE models
`LRE/lre_beh.rct` and `LRE_2D_coordToPair/lre_beh.rct`, neither of which is the ITP input; the ITP LRE model is
`Test1/lre_beh_complete.rct`: "Extra variables on rhs" in the fixrec of Trans). Now LRE/lre_beh.rct (not ITP) loads (HOL-CSP; the Trans core up to
its deadlock-freedom lemma, which is not proved, as expected for guards over real numbers and constants); LRE_2D_coordToPair/lre_beh.rct (not the ITP input)
gets past Trans and stopped at ncCoreBehaviour on a different issue (QQ, fixed, below). Full regression: all other
models unchanged.

Write synchronisation of a required variable in a flat machine (QQ, fixed 30 Nov 2026): when a node writes a
required variable that a guard reads, ncCoreBehaviour uses `setL_v` (Rule 41); it was declared only for machines
with a composite state (OO) and printed without its value. Now `setL_v` and `setR_v` of a required variable are
declared when the output uses them (docs/SEMANTICS_DIFFERENCES.md entry 27). The write synchronisation agrees with
RoboTool's CSP-M. Full regression: only LRE_2D_coordToPair/lre_beh.rct (not the ITP input) changes; its HOL-CSP theory now loads.

Known limitations: a model with very many channels may not load in Isabelle on a machine with 15 GB (AgriRobot.rct,
996 channel constructors: killed by the OOM killer).

Statement sequences (item 4, 30 Nov 2026, decision of Fang; docs/SEMANTICS_DIFFERENCES.md entry 37): a sequence and
a statement in parentheses have no context of their own, as in RoboTool's CSP-M; each statement reads its own
variables. Before, the variables of the whole sequence were read first (on a transition inside an extra
`assume True`) and again by each statement. Only reads and assumes are removed (models with sequences whose
statements read variables: GasAnalysis, LRE, DTI MakePlan, the AgriRobot publisher, several regression models); the
ITP Trans-core configurations give the results of the paper as before.

## Fixed: Verify (deadlock-freedom check of the Trans core)

Three problems of Verify in the version released on main (`RunIsabelleHandler`, plugin 1.0.0.202611271208 and
earlier), found on 1 Dec 2026 (test of the case split and of Verify on the AgriRobot Executive and the ITP models):

1. The sledgehammer proof was cut at `by `: `extractTryThis` took the text from "by " on, so a suggestion
   `using Mode.exhaust by blast` was written back as `by blast` and its facts were lost (on the AgriRobot Executive
   the written-back `by blast` does not prove the goal).
2. After writing the sledgehammer proof back into the file, Verify reported DEADLOCK FREE without loading the file
   again, so a written-back proof that fails was reported as a success.
3. Only the first `_ddlf` lemma of the file and only its first remaining subgoal were handled; the other lemmas
   (one per state machine) and the other subgoals were not.

Now (`verify/DdlfVerifier`, shared by the plugin and the batch tool `dev-tools` `DdlfCheck`): every `_ddlf` lemma
and every remaining subgoal is handled; the full "Try this:" proof is taken (with its `using …` part); after the
write-back the file is loaded again and only a DDLF_RESULT PROVED line counts (lines of a lemma that is not proved
are taken back). The verdict per lemma is DEADLOCK FREE, COUNTEREXAMPLE (nitpick, not potentially spurious, or
quickcheck in the lemma's `_findcounterexample`) or INCONCLUSIVE (everything else).

Time limit (decision of Fang, 2 Dec 2026): the proof method of each lemma (and `find_counterexample`) runs under
`ddlf_timeout` (RC_HOL-CSP `Proof_Methods`, 60 s; loading the definitions is not limited); a method stopped by it is
reported as TIMEOUT, verdict INCONCLUSIVE, and sledgehammer is not tried. The whole Verify run has only a wide safety
limit (2 h) and a memory guard (stops when MemAvailable falls below 1500 MB); the check runs on the Isabelle server
started by the plugin and is stopped through the server's `cancel` command. Before, each load of the theory had a
fixed time limit and the process was killed.

Fixes of 3 Dec 2026 (Fang's RoboTool test of plugin 1.0.0.202612022207):

- On the Isabelle server (the plugin's path) a lemma whose proof fails is not entered at all ("Bad context for
  command lemma -- using reset state"), so its DDLF_RESULT was MISSING and Verify reported INCONCLUSIVE without trying
  sledgehammer (Executive exec) or described a counterexample as "lemma not found" (ex10). A MISSING lemma with a
  "Failed to finish proof" error in its lines is now FAILED with that number of subgoals, as on the batch path; both
  paths were checked to give the same verdicts and the same write-back (Executive, ex10, ex12).
- Isabelle not found when RoboTool is started from the desktop (PATH of the desktop session): Verify now looks for
  `isabelle` in this order: the setting (file `~/.isacircus/isabelle_path` with the path of `.../bin/isabelle` on its
  first line, or the environment variable `ISACIRCUS_ISABELLE`, or `-Disacircus.isabelle=<path>` after `-vmargs` in
  `eclipse.ini`), RoboTool's PATH, the PATH of a login shell, then `Isabelle<version>/bin/isabelle` in the home folder,
  `~/Isabelle`, `/opt`, `/usr/local`, `~/Applications` (releases before release candidates). If none is found, the
  message says where it looked and where to set the path. The console shows the executable used (TASK 1).
- Batch path (dev-tools DdlfCheck): the common theory that a per-machine file imports is given to process_theories too.

Fixes of the evening of 3 Dec 2026 (Fang's RoboTool test of plugin 1.0.0.202612031256, Executive exec):

- The recheck after the write-back saw the new text of the theory followed by the old one ("Illegal theory header" at
  line 89 of an 88-line file, then "missing theory context" for every command), on the server path: the Isabelle
  server keeps the text of a theory after `purge_theories`, and loading the same file again with a changed text does
  not replace it. Every load (first load, sledgehammer, recheck) is now made on a fresh copy
  `<file>_ddlf_<tag><time>.thy` next to the file, deleted afterwards, so no name is loaded twice; the real file is
  written once, at the end, with the proofs that passed the recheck. Reading and writing keep the line endings of the
  generated file (before, every `\r\n` became `\n`).
- Rule of Fang: if the recheck load reports any error (server `ok:false` or an error message, batch exit code not 0),
  no written-back lemma counts as proved, whatever its DDLF_RESULT line says: verdict INCONCLUSIVE, the proof is not
  written into the file, the first errors are reported. Before, only the DDLF_RESULT line was looked at, so the
  garbled recheck above still gave DEADLOCK FREE (the conclusion happened to be right). Checked on both paths with the
  per-machine Executive exec: as generated, recheck `ok:true`, DEADLOCK FREE, file changed by the one `subgoal` line;
  with a broken lemma added, INCONCLUSIVE and the file unchanged; a second Verify of the written-back file proves it
  in the first load.

## Changed: the Trans core is generated per state machine (3 Dec 2026)

Decisions of Fang of 2 and 3 Dec 2026 (design and checks: `docs/TRANS_CORE_AND_PER_MACHINE.md`). In `hol-csp_gen/`, besides the full HOL-CSP (unchanged):

- `HOLCSP_common_<model>_<time>.thy`: the types, enumerations, records, constants and functions of the model, once.
  The discrete cpo instances of `int`, `nat`, `bool`, `real`, `char` are in the library
  (`RC_HOL-CSP.Discrete_Cpo_Instances`, AG-dev), not in the generated theory.
- for each state machine (`<machine>` = its FQN): `HOLCSP_trans_core_<machine>_<time>.thy`, its Trans core (its Transc
  paragraphs, their two lemmas each and the DDLF block; lemma names as before), and `HOLCSP_stm_core_<machine>_<time>.thy`,
  its stm core: the node identifiers, the nodes, Trans, composeNodes and ncCoreBehaviour of the machine (for composite
  states also the inner levels), without memory and without controller. Both import the common theory. Each has a
  `chan_event` with only the channels its paragraphs use (Executive: Trans core 14 and 19 constructors, stm core 30
  and 25). Event names as in the full HOL-CSP (for a machine of a controller, the connection names of the controller).
- The Trans core of the whole model (`HOLCSP_trans_core_<model>_<time>.thy`, all machines in one file) is no longer
  generated. Verify is run on the Trans core of each machine.

How the paragraphs are sorted: RC2Z records for every paragraph the component it belongs to (new optional attribute
`owner` of `Para` in `circus_metamodel.ecore`, documented there; templates `circusM2T_HOLCSP_common.egl`,
`circusM2T_HOLCSP_machine_trans_core.egl`, `circusM2T_HOLCSP_stm_core.egl`, module `splitByMachine.eol`; three rules in
`CircusM2T.egx`, one application per machine). Not supported yet: an stm core whose nodes call an operation (the
theory stops with a `GENERATOR ERROR` naming the operation's paragraph).

## Changed: assume scope in the Trans core (3 Dec 2026)

Decision of Fang, 2 Dec 2026 (design, equality proof and checks: `docs/TRANS_CORE_AND_PER_MACHINE.md`). In Transc, the assume of a statement of a transition action now covers the rest of the transition (the
later statements and `enter_tgt -> Transc(tgt)`), as `assume(I, Trans(n), Body)` of the ITP 2026 paper, and an input
trigger `e?x` is followed by `assume True (Transc n) ((SSTOP /\ guar True (set_x!x -> Skip)) ; ...)`. With True the
meaning is unchanged; after a violated invariant the transition no longer continues. Only the Trans core: Trans, the
nodes and the full HOL-CSP are unchanged. The IsaCircus output also prints the Transc paragraphs, so they change there.

## Changes of 14 Dec 2026

- Documentation of the timed constructs (comment above `hasUntimedCondition` in RC2Z.eol,
  `docs/TIMED_CONSTRUCTS_COVERAGE.md`): RoboTool's validator has its own `isClockExp`, line by line the same as the CSP
  generator's but a separate function, and gives no warning for a clock expression under an `if` expression either
  (checked with RoboTool 1.3's validator on the test `tm_since_cond`: warnings for t1 and t3 only). The validator's
  check that `since`/`sinceEntry` is an operand of a comparison is now only a type check; its former restriction to
  comparisons with a constant is commented out. No change of the output.
- Verify result: a lemma that is proved is shown as `DEADLOCK FREE: <lemma>` with the single line `proved`, the same
  whether the proof method proved it in the first load or the sledgehammer proofs written into the file did (after
  the recheck); the result no longer says which. How each lemma was proved, the sledgehammer suggestions and the
  lines written into the file are written to the log: the Eclipse Error Log, `~/.isacircus/compile.log` and the
  run's file in `isabelle_log/` (dev-tools DdlfCheck prints them after the result, under `log:`). The text of the
  other verdicts (COUNTEREXAMPLE, INCONCLUSIVE) is unchanged.
- Cancel of Verify: the result says "Cancelled" only when Isabelle really stopped the load. If the server answers
  with the finished load, the real result is shown, with the note that Cancel was pressed but the load ran to its end
  (it had already finished, or the cancel did not interrupt it). A Cancel pressed before the server has given the
  load its task id is now sent as soon as the id arrives (before, it was not sent at all). After Cancel, sledgehammer
  and the recheck are not run. Known limitation (measured with Isabelle2025-2): the server accepts the cancel but
  does not interrupt a load that is running: the load runs to its end and its result is shown (with the note above).
  A theory with an error is never finished in the server's sense; the server answers only after 600 s without
  progress (its watchdog), with or without Cancel, and the Verify job waits until then.
- GENERATOR WARNING in the HOL-CSP theories (decision of Fang, 14 Dec 2026; no separate warning file): a transition
  condition that is ignored because it contains a clock expression is now named, one comment
  `(* GENERATOR WARNING: <the text of the dialog> *)` per transition, at the beginning of the full HOL-CSP theory and
  of the stm core and the Trans core of the machine, and again before the definition of the machine's `Trans` (in
  the Trans core: `Transc`). The IsaCircus theory prints it before `Trans`, now also for a machine inside a
  controller (before, a controller model had the warning in no theory). Only comments are added; the definitions are
  unchanged. The dialog shows the same texts as before, one per line.
- Counterexample search of the Trans-core theories (decisions of Fang, 15 Dec 2026; needs RC_HOL-CSP with
  `ddlf_counterexample_search`, AG-dev trigger-fqn-naming 0b00a9b or later): `find_counterexample` now has a time
  limit of its own, 900 s, instead of sharing the 60 s of the proof method. If it is stopped by that limit, nitpick
  and quickcheck are not run (before, they ran on the unchanged process-level goal: quickcheck stopped with an error,
  nitpick could exhaust the memory); Verify reports "counterexample search timed out" and, unless the lemma is
  proved, INCONCLUSIVE. When the transitions use a constant that is only declared (no definition in the model),
  only nitpick is run, not quickcheck (a comment in the theory names the constants): quickcheck stopped with "No code
  equations for ...", and that error made Verify discard a proof found by sledgehammer. The rule that a recheck
  with any error does not count is unchanged.
- Fixed: Verify failed on every model with a GENERATOR WARNING (since 14 Dec 2026): the theory began with
  `*)theory ...` on one line, and the copy that Verify loads was not renamed. The keyword `theory` now starts its own
  line, and Verify also renames a theory whose keyword follows a comment on the same line. dev-tools `DdlfCheck --out`
  now also copies the theories of the same directory that the checked theory imports (e.g. `HOLCSP_common_...`).
- No counterexample search for a proved machine (decision of Fang, 15 Dec 2026; needs RC_HOL-CSP with
  `ddlf_find_counterexample`, AG-dev trigger-fqn-naming 4185d1c or later): when the deadlock-freedom lemma
  `X_trans_core_ddlf` is proved, the findcounterexample lemma runs neither `find_counterexample` nor nitpick nor
  quickcheck, and prints nothing. This is
  decided in each load: in Verify, the first load searches as before when the proof method did not prove the lemma,
  the recheck after sledgehammer's proofs are written back skips the search. When the lemma is not proved the
  behaviour is unchanged; the verdicts of Verify are unchanged.
- DDLF_ lines and their legend (decision of Fang, 15 Dec 2026; needs RC_HOL-CSP AG-dev trigger-fqn-naming with the
  same change): the theory prints only the DDLF_ lines that a verdict depends on or that explain an inconclusive one;
  the two counterexample-search lines are now complete sentences (`DDLF_CE_SKIPPED <lemma>: counterexample search
  stopped by its time limit, so nitpick and quickcheck were not run; ...`, `DDLF_CE_NO_QUICKCHECK <lemma>: only
  nitpick was run; ...`); nothing is printed when the search is skipped for a proved lemma or finds no subgoal. At
  the end of every run, Verify appends a fixed "Legend of the DDLF_ lines" (every DDLF_ line, what it means and how it
  affects the verdict) to its `isabelle_log` file and writes it to `~/.isacircus/compile.log` and the Error Log;
  dev-tools DdlfCheck prints it on standard output and appends it to its logs. The verdicts are unchanged.

## Known limitations

- IsaCircus output of a model with two or more controllers or with a module: all action paragraphs are in the
  locale of the last controller, the locales of the others are empty (defect 10 of docs/CONTROLLER_PLAN.md). The
  HOL-CSP and Trans-core theories are not affected: they contain every controller.
- Very large models: see the section on HH above.
- Models that need more memory than a 15 GB machine has: AgriRobot `Modeswitcher.rct` (a controller with five
  machines) generates, but neither its HOL-CSP nor its Trans-core theory loads on a 15 GB machine. The memory guard
  stopped both (HOL-CSP at 12.3 GB after 774 s near the fixrec of the Trans of one machine, Trans core at 12.6 GB after
  405 s after its datatype declarations; 30 Nov 2026). Loading it needs a machine with more memory; it is not loaded
  on the 15 GB workstation any more. Likewise AgriRobot.rct (module, 996 channel constructors: killed by the OOM
  killer).
