// Returns the next integer.
method Increment(x: int) returns (y: int)
  ensures y == x + 1
{
  y := x + 1;
}

// Follows from the contract of Increment.
method FirstCaller() {
  var value := Increment(1);
  assert value == 2;
}

// Fails because Increment(2) returns 3, not 4.
method SecondCaller() {
  FirstCaller();
  var value := Increment(2);
  assert value == 4;
}

// Dafny warns about assume because nothing proves it.
method UncheckedAssumption(x: int) {
  assume x >= 0;
  assert x >= 0;
}
