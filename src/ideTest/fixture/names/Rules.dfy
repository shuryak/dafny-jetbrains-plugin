module Rules {
  import opened Facts

  function Collect(steps: seq<Fact>, seen: set<Fact>): set<Fact>
    decreases |steps|
  {
    if steps == [] then seen else Collect(steps[1..], seen + {steps[0]})
  }

  predicate Heavy(fact: Fact) { Weight(fact) > 10 && fact.Known? }
}
