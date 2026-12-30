method Increment(x: int) returns (y: int)
  ensures y == x + 1
{
  y := x + 1;
}

method Local() {
  var numbers := new int[3];
      var total := Increment(1);
  numbers[5] := total;
}
