abstract module Plan {
  import S = Shapes
  import opened Shapes
  type Reason(==)
  datatype Step = Step(known: set<Size>, wanted: Shape<bool>) | Skip(reason: Reason)
  function Decide(steps: seq<Step>, limit: Size): Step
    requires |steps| > 0
    decreases |steps|
  function Run(steps: seq<Step>, seen: set<Size>): set<Size>
    decreases |steps|
  {
    if steps == [] then seen
    else if steps[0].Step? then Run(steps[1..], seen + steps[0].known)
    else Run(steps[1..], seen)
  }
  lemma Kept(steps: seq<Step>, seen: set<Size>)
    ensures seen <= Run(steps, seen)
    ensures forall size :: size in seen ==> size in Run(steps, seen)
}

module Core refines Plan {
  import Reasons
  type Reason = Reasons.Reason
  function Decide(steps: seq<Step>, limit: Size): Step {
    var first := steps[0];
    if first.Skip? && first.reason == Reasons.Late then Skip(first.reason) else first
  }
  lemma Kept(steps: seq<Step>, seen: set<Size>) {
    if steps != [] { Kept(steps[1..], if steps[0].Step? then seen + steps[0].known else seen); }
  }
}

module Reasons {
  datatype Reason = Late | Lost(where_: string)
}

module Use {
  import S = Shapes
  import opened Shapes
  const Limit: nat := 3

  method Main() {
    var node := new Node<int>.Make(1, 2);
    var a, b := Node<int>.Count(limit := Limit);
    var circle: S.Shape<bool> := S.Circle(3, true);
    var moved := circle.(radius := 4);
    node.value := circle.radius;
    node.Touch(again := moved.radius);
    var (first, second) := (1, 2);
    var numbers := map k: int | 0 <= k < 5 :: k * 2;
    var f := (x: int) => x + first;
    var arr := new int[5](index => index);
    for i := 0 to arr.Length { print arr[i], second, a, b; }
    forall j | 0 <= j < 5 ensures j in numbers { }
    if x :| x in numbers && x > 2 { print x; }
    calc { f(1); { Same(1); } f(1); }
    match circle {
      case Circle(inner, t) => print inner, t;
      case Square(_, _) => print moved;
      case Dot =>
    }
    var radius := 5;
    var again := radius;
    { var radius := radius + again; print radius; }
  }
  lemma Same(n: int) ensures n == n { }
  opaque function Hidden(q: int): int { q }
  lemma Shown() { reveal Hidden(); }
  function Twice(z: int): (result: int) ensures result == z + z { z + z } by method { result := z * 2; }
  iterator Iter(top: int) yields (item: int) { item := top; yield; }
  twostate predicate Grew(n: S.Node<int>) reads n { old(n.value) <= n.value }
  ghost function Large(shapes: set<Shape<bool>>): set<Size> {
    set shape | shape in shapes && shape.Circle? && shape.radius > 3 :: shape.radius
  }
}
