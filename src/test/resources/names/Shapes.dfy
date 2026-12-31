module Shapes {
  export provides Area, Node.next, Node.value, Node.Make, Node.Count, Node.Touch
    reveals Shape, Celsius, Size, Node
  export Sizes reveals Size

  type Size = nat
  newtype Celsius = t: int | -300 < t < 5000 witness 0
  type Even = n: int | n % 2 == 0
  datatype Shape<T> = Circle(radius: Size, tag: T) | Square(side: Size, tag: T) | Dot {
    const sides: int := 4
    predicate Big() { this.Circle? && radius > 10 }
  }
  codatatype Stream<T> = Next(head: T, tail: Stream<T>)

  trait Named {
    ghost var name: string
    method Rename(fresh_name: string) modifies this
  }

  function Area<T>(shape: Shape<T>): nat {
    match shape
    case Circle(r, _) => r * r
    case Square(s, tag) => var side := s; side * s
    case Dot => 0
  }

  class Node<T> {
    var value: T
    var next: Node?<T>
    ghost const id: int
    constructor Make(value: T, id: int) ensures this.value == value {
      this.value := value;
      next := null;
      this.id := id;
    }
    method Touch(again: T) modifies this { value := again; }
    static method Count(limit: nat) returns (total: nat, last: int)
      ensures total == limit
    {
      total := 0;
      last := 0;
      label start:
      while total < limit invariant total <= limit decreases limit - total { total := total + 1; }
      label done: { if total > 3 { break done; } }
    }
  }
}
