# Timed constructs in the untimed output: coverage of Chapter 4 Rules 74-101

4 Dec 2026 (requested by Fang). Extends `docs/SEMANTICS_DIFFERENCES.md` entry 36, which records the decision (Fang,
29 Nov 2026): timed constructs are translated as RoboTool's untimed CSP-M translates them, on every level. This
document checks every rule of the timed semantics (Chapter 4, Section 4.2, Rules 74-101, pp. 57-64 of the August
2022 PDF) against RoboTool's untimed CSP-M and this generator. The English summary for readers outside the project is
`docs/TIMED_CONSTRUCTS_SUMMARY.md`.

Sources: CSP-M generator `UoY-RoboStar/robochart-csp-gen` at a6412b4, paths below relative to
`circus.robocalc.robochart.generator.csp/src/circus/robocalc/robochart/generator/csp/` (`comp/untimed/` is the
compositional untimed generator that RoboTool runs; `untimed/ExpressionGenerator.xtend` is shared by it). This
generator: `RC2Z.eol` on branch `controller-layer`, ee4272a with the change of 4 Dec 2026 (comment above
`hasUntimedCondition`, warning per transition); line numbers are those of the commit that adds this document. RoboChart grammar and validator: RoboTool 1.3
(`circus.robocalc.robochart.textual_3.1.0.202610211110`). CSP-M generated with the standalone entry point of
RoboTool 1.3's generator jar (`circus.robocalc.robochart.generator.csp.Main false false <folder>`, version
3.1.0.202608041330).

## 1. What the language allows (RoboTool's validator)

- Clocks: `clock C` in a state machine, operation or controller; reset `#C` as a statement and on a transition (after
  the trigger: `trigger e #C <{d}`).
- Deadlines: on a transition (`<{d}` after the trigger and resets) and on any basic statement (`s <{d}`, including
  a communication `e <{d}`, `out!x <{d}`).
- `wait(e)`, where e is a duration or an interval `[a, b]` (a RangeExp).
- `since(C)` (ClockExp) and `sinceEntry(S)` (StateClockExp) ONLY in a transition condition, and only as an operand
  of a comparison. Source of this (read on 14 Dec 2026: robochart-textual dcde897, `RoboChartValidator.xtend`): the
  check `clockExpOnlySupportedComparator` (lines 1654-1667) now calls only the type check `checkClockExpWellTyped`
  (lines 1697-1791): the direct parent of the clock expression must be `<`, `<=`, `>`, `>=` or `=` ("Unsupported use
  of timed expression" otherwise) and the other operand of type nat or real ("Timed expression being compared should
  be of type nat or real" otherwise). The former restriction, `clockExpOnlySupported` (the other operand must be a
  constant; a warning "Timed expression is not constant" otherwise), is commented out there ("No longer needed in
  revised form of TE4"). So the comparison is still required, by the type check; a comparison with a non-constant
  operand is no longer warned about. (Before 14 Dec 2026 this item was written from the validator's method names
  and the messages of the tests only.) In a statement they are errors ("Timed expression not allowed
  in action", `statementNoTimedExpressions`), as under `in` or in an assignment ("Unsupported use of timed
  expression", `clockExpOnlySupported`). Test `tm_since_invalid.rct`: RoboTool's generator refuses it (exit 2), this
  generator's checks refuse it with the same messages (GenAll exit 3). So the only places where a clock expression
  reaches a translator are transition conditions.

## 2. Rule by rule

Marks: = same as the CSP-M; ≠ differs from the CSP-M; — not translated by either (untimed abstraction).

| Rule | Manual (timed semantics) | RoboTool untimed CSP-M | This generator (RC2Z.eol) | |
|---|---|---|---|---|
| 74 Controllers | As Rule 19; a required operation is `SStop △ (Stop_U □ oCall → Skip)` | Rule 19: `oCall -> SKIP` (`CControllerGenerator.xtend` 80, `UndefinedOperations` 160) | Rule 19 (`createControllerAsProcessPara` 2180) | = (no timed construct; `Stop_U` exists only in tock-CSP) |
| 75 Stateful | As Rule 29, plus `clocks(stm.clocks)` in parallel, synchronised and hidden on `clockSync` (`get_C`, `clockReset.C`) | Rule 29 without clocks (`CStateMachineGenerator.xtend` `compileStateful` 313-330); no clock channel | Rule 29 without clocks (2903, 2922); `stm.clocks` is never read | = — |
| 76 Node container | `ncBehaviour` in parallel with the state clocks of `sinceEntry` (`entered`, `get_S`) | Rule 39: `ncBehaviour` only | Rule 39/40 (4732) | = — |
| 77 Core behaviour | As Rule 41 with `composeTimedNodes` | Rule 41 (`CStateGenerator.xtend` `NCCoreBehaviour_rule` 80-108) | Rule 41 (`ncCoreBehaviour` 4759) | = |
| 78 Composition of nodes | `nodeD(n, transitions of n)` in place of `[[n]]` | Rule 52 (`composeNodes_rule` 110-139) | Rule 52 (`composeNodes` 5700) | = |
| 79 Node with deadline | A state with transition deadlines in parallel with `stateDeadlines` | not generated | not generated | = — |
| 80 Transition deadlines of a state | Parallel composition of `transitionDeadline(t)` | not generated | not generated | = — |
| 81 Transition deadline | `Wait(t.deadline); UStop` while the condition holds, re-evaluated each time unit | transition deadline not read (no `deadline` in `comp/untimed`) | not translated; its variables enter `vars(t)` (Rule 49, `vars` 4919-4939), used only for the write synchronisation of composite states (4093) | = in the output tested (tm_deadline: no read of `d`); `vars(t)` follows the manual's text, the CSP-M uses all variables there (`nodeVars`, `CStateGenerator.xtend` 445-450), not tested with a composite state |
| 82 Transitions | As Rule 53, with the timeout `▷1` so that conditions with `since` are re-evaluated each time unit | Rule 53 (`CTransitionGenerator.xtend` 341) | Rule 53 (`createTransitionsAsActionPara` 5994), Trans core Rule 53-1 | = |
| 83 A transition | As Rule 54, plus `clockResets(t)` after the trigger; the condition may contain `since`/`sinceEntry` | condition replaced by `true` when `isClockExp` (`CTransitionGenerator.xtend` 49-51; `isClockExp`, `CGeneratorUtils.xtend` 714-778, descends only through comparison, logical and arithmetic operators, `not`, negation and parentheses); a clock expression it does not find is translated as `0` (`untimed/ExpressionGenerator.xtend` 409-419, log message only) | condition ignored as a whole when it contains a ClockExp or StateClockExp ANYWHERE (`hasTimedExpr` 6444, `eAllContents`), with one GENERATOR WARNING per transition (`hasUntimedCondition`, 6418; before, one per container and source state; used in `createTransitionAsCircusAction` 6507, 6532 and `createTransitionAsCircusAction4TransCore` 6587, 6613); the variables of the ignored condition are still read at the head of Trans, as in the CSP-M | ≠ for a clock expression under an `if` expression: see Section 3 (kept) |
| 84 Clock resets of a transition | `SStop △ clockReset.C → (SStop △ Skip)` | not read | not read | = — |
| 85-88 Clocks | `Memory(x)` per clock and per state (`sinceEntry`), incremented each time unit | not generated | not generated | = — |
| 89-91 readState, readStateAtomic, readStateA | As Rules 62-64 with `Stop_U □` before each read | Rules 62-64 (`CStatementGenerator.xtend` `readState` 436-445) | Rules 62-64 (`readState` 7516, `readStateAtomic` 7535, `readStateA` 7551) | = |
| 92 Assignment | `SStop △ (Stop_U □ set_x!e → Skip)` | Rule 66 (`CStatementGenerator.xtend` 90) | Rule 66 (`createAssignmentStmtAsAction` 7996) | = |
| 93 Statements | dispatch on the kind of statement | `compileStatement` dispatch | `createStmtAsAction` 7949 | = |
| 94 Statement deadline (Statement) | `[[s.stmt]] △ (Wait(d); Stop_U)`, declared `TimedCSPProcess`, no read of the deadline's variables (see 2.1) | the statement only (`CStatementGenerator.xtend` 264-266), the deadline's variables not read | the statement only (`createStmtAsAction` 7984-7988); its context reads `usedVariables(s.stmt)` only (`usedVariables` 5624, `usedVariablesModel` 3581, `vars` 5007; `Shared2LocalVariablesAndConstInStmt` 1147 still visits the deadline, which only renames shared variables) | = (tm_stm, tm_deadline: `e <{2}`, `out!x <{d}`, `x = x + 1 <{3}`) |
| 95-98 wait | `wait(e)`: `SStop △ Wait(e)`; for an interval `SStop △ ⊓ n : e • Wait(n)` | `SKIP` (278-280), the duration's variables not read | `Skip` (7976) | = (tm_deadline: `wait([1,3])`, `wait(d)`, `wait([1,d])`, no read of `d`) |
| 99 Clock reset (Statement) | `SStop △ clockReset.C → Skip`, declared `TimedCSPProcess` (see 2.1) | `SKIP` (282-284) | `Skip` (7981) | = |
| 100 Deadline over statements | `readState(usedVariables(d), [[s.stmt]] △ Wait(d); UStop)`, declared `CSPProcess`, with the reads of the deadline's variables (see 2.1) | as Rule 94 | as Rule 94 | = — |
| 101 Clock reset | the body of Rule 99, declared `CSPProcess` (see 2.1) | as Rule 99 | as Rule 99 | = |

Remark: Rule 82's `vtguards` uses `vars`, Rule 77's uses `usedVariables`.

### 2.1 Rules 94 and 100, 99 and 101

Each pair gives two rules for the same statement. Hypothesis (Fang, 4 Dec 2026): one rule of each pair is for the
untimed semantics (a CSP process), the other for the timed semantics (a tock-CSP process). Checked against the
manual's source (`chapter4.tex`, both pairs added in commit 0ff97e3, 2 Aug 2021) and the two CSP-M generators:

- In the manual all four rules are in Section 4.2.5 (timed statements); their labels are
  `semantics:Statement:timed:Deadline` (94), `semantics:Statement:ClockReset:timed` (99),
  `semantics:Statement:timed:TimedStatement` (100) and `semantics:Statement:timed:ClockReset` (101). The bodies of all
  four use timed constructs (`Wait`, `Stop_U`/`UStop`, the channel `clockReset` of the clocks of Rule 75). They differ
  in the declared type (94, 99: `TimedCSPProcess`; 100, 101: `CSPProcess`) and, for 94 and 100, in the reads of the
  deadline's variables. The untimed statements (Section 4.1.7, Rules 61-73) have no rule for a TimedStatement, a
  ClockReset or a Wait.
- RoboTool's timed CSP-M (`comp/timed/CTimedStatementGenerator.xtend`): a TimedStatement is
  `readState(usedV(deadline), Deadline(stmt, d))` (lines 90-98; `Deadline = EndBy`, `lib/semantics/timed/core_timed.csp`
  48), which is the form of Rule 100 (with the reads); a ClockReset is `share__choice(clockReset.C -> SKIP)` (lines
  57-58), the body of Rules 99 and 101.
- RoboTool's untimed CSP-M (`comp/untimed/CStatementGenerator.xtend`): a TimedStatement is its statement (264-266),
  a ClockReset `SKIP` (282-284), which is neither rule of either pair.

So the hypothesis is not confirmed by these sources: none of the four rules is the untimed translation, and the timed
CSP-M follows Rule 100 for a deadline and Rules 99/101 for a clock reset. Not recorded as a problem of the manual; the
question (why two rules, and what the type `CSPProcess` of Rules 100 and 101 means) is open for the authors of the
manual.

## 3. Differences found

1. Clock expression under an `if` expression in a transition condition (`tm_since_cond`, t2): the CSP-M's
   `isClockExp` does not look inside the `if` expression, keeps the condition and reads `since(C)` as `0` (guard
   `x > 0`); this generator ignores the whole condition (no guard). KEPT (Fang, 4 Dec 2026: the CSP-M's rule is
   "a condition with a clock expression is ignored", applied here to every such condition; the CSP-M's result is a
   gap of `isClockExp`). Full explanation, CSP-M references and consequence: comment above `hasUntimedCondition` in
   `RC2Z.eol`.
2. Warning per transition: until 4 Dec 2026 the GENERATOR WARNING was merged for two transitions from the same
   source state; now one per transition, as RoboTool's validator (decision of Fang, 4 Dec 2026). Where it appears:
   comment above `hasUntimedCondition` in `RC2Z.eol`.
3. `vars(t)` (Rule 49) includes the variables of a transition deadline, as the manual writes; this affects only the
   write synchronisation of a composite state (`setL_x` for x in `vars(nc.nodes) ∩ vtguards`), where the CSP-M
   uses all variables of the machine. Not tested; recorded for completeness.

No other difference: everything else of Rules 74-101 is either the untimed rule in both generators or not translated
by either.

## 4. Tests (AG-dev `robochart-models/regression-tests/timed/`, 4 Dec 2026, controller-layer ee4272a)

| Model | Content | CSP-M (RoboTool 1.3 generator) | This generator |
|---|---|---|---|
| `tm_stm.rct` (29 Nov) | clock, `wait(1)`, `#C` on a transition and as an action, `since(C) > 2 /\ x > 0`, `sinceEntry(B) >= 1`, `x = x + 1 <{3}` | generates | generates, one warning; Isabelle loads: see below |
| `tm_ctl.rct` (29 Nov) | controller; `wait(2)`, `since(K) < 5`, `#K` | generates | generates, one warning |
| `tm_deadline.rct` (new) | transition deadlines `<{3}` (with `#C`) and `<{d}`; `e <{2}`, `out!x <{d}`; `wait([1,3])`, `wait(d)`, `wait([1,d])` | generates; no deadline, no read of `d`; the three waits `SKIP;SKIP;SKIP` | generates, no warning; the same (no `get_d` outside the memory; `Skip ; Skip ; Skip`) |
| `tm_since_cond.rct` (new) | `not (since(C) > 1)`; `if since(C) < 1 then x > 0 else true end`; `sinceEntry(A) >= n \/ x > 0` with `#C` | generates; t1, t3 `true`; t2 `if (0<1) then (x>0) else true` | generates, one warning per transition (t1, t2, t3; before 4 Dec 2026 t1 and t3 merged); t1, t2, t3 without guard (Section 3.1); `n` and `x` read at the head of Trans as in the CSP-M |
| `tm_since_invalid.rct` (new) | `since`/`sinceEntry` in an if statement, an assignment, an output and under `in` | refused (validator errors) | refused by the checks (GenAll exit 3), same messages |

Isabelle loads of the HOL-CSP and of the per-machine Trans core (common theory and `HOLCSP_trans_core_<machine>`):
see `docs/SEMANTICS_DIFFERENCES.md` entry 36.
