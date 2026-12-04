# Timed constructs in the untimed HOL-CSP / IsaCircus output: summary

4 Dec 2026. Details, with file and line references: `docs/TIMED_CONSTRUCTS_COVERAGE.md`; decision and history:
`docs/SEMANTICS_DIFFERENCES.md` entry 36.

The generator produces the untimed semantics only. RoboChart's timed constructs (clocks, `since`, `sinceEntry`,
`wait`, clock resets, deadlines on transitions and statements) are defined only by the timed semantics of the
reference manual (Chapter 4, Section 4.2, Rules 74-101). Like RoboTool's untimed CSP-M generator, our generator
translates a timed model into an untimed abstraction:

- a transition condition that contains `since(C)` or `sinceEntry(S)` is ignored as a whole (also its other
  conjuncts), with a warning; the variables it reads are still read, as in the CSP-M;
- `wait(e)` (a duration or an interval) and a clock reset `#C` are `Skip`;
- a statement with a deadline, `s <{d}` (including communications such as `e <{d}`), is the statement `s`;
- transition deadlines and transition clock resets are dropped;
- clocks, state clocks and the deadline processes of Rules 75-81 and 84-88 are not generated;
- deadlines and wait durations read no variable.

This abstraction has more behaviours than the timed model (for example, a transition whose clock condition would be
false can be taken). A deadlock-freedom result for such a model holds for the abstraction, not for the timed model.

RoboTool's validator allows `since` and `sinceEntry` only as operands of comparisons in transition conditions;
models that use them elsewhere are refused, by RoboTool and by our generator's checks alike.

We compared all 28 rules against RoboTool's CSP-M generator (robochart-csp-gen a6412b4) and tested five small models
(AG-dev `robochart-models/regression-tests/timed/`). The output agrees with the CSP-M everywhere except one point,
which we keep deliberately:

- If a clock expression sits inside an `if` expression in a transition condition, e.g.
  `if since(C) < 1 then x > 0 else true end`, RoboTool's check for timed conditions (`isClockExp`) does not look
  inside the `if` (nor inside calls, `in`, tuples, sets, sequences or `cat`). The CSP-M then keeps the condition and
  translates `since(C)` as `0`, giving the guard `x > 0`; RoboTool's validator gives no warning either. Our generator
  ignores the whole condition, so the transition has no guard. We take RoboTool's rule ("a condition with a clock
  expression is ignored as a whole") as the intended one and apply it to every such condition; the CSP-M's result
  for the `if` case is a gap of its check, and the untimed part of the manual says nothing about `since`. The
  explanation, with references, is a comment above `hasUntimedCondition` in `RC2Z.eol`.

The generator warns once per ignored condition (one warning per transition, as RoboTool's validator).

The four test models that generate load in Isabelle (full HOL-CSP and the per-machine Trans core). The Trans-core
deadlock-freedom lemma is proved for three of them; for `tm_deadline` it fails with a counterexample, because the
Trans core reads any value of `x` and the only transition from state B has the guard `x >= 0` (a property of the test
model, not of the translation). Note that the difference above matters for such results: in `tm_since_cond` the
lemma is proved with our translation, while had t2's condition been translated as in the CSP-M (guard `x > 0`),
state B would block for `x <= 0` in the same way (this last point is by reasoning; it was not run).
