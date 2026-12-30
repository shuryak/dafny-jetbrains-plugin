function Absolute(x: int): int
  ensures Absolute(x) >= 0
{
  if x < 0 then -x else x
}

method Check()
{
  assert Absolute(-3) == 3;
}
