function Square(x: int): int { x * x }

lemma {:axiom} Trusted(x: int)
  ensures Square(x) >= 0

method Shift(x: int, limit: int) returns (y: int)
  requires x > 0
  requires limit > 10
  ensures y > 0
{
  y := x + 1;
}

method Never(x: int)
  requires x > 0 && x < 0
{
  assert x == 5;
}
