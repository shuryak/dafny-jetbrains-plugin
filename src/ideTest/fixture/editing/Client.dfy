include "Library.dfy"

method Client() {
  var next := Increment(2);
  assert next == 3;
}
