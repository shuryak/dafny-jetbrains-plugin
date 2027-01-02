method Discount(price: int, percent: int) returns (result: int)
  requires price >= 0
  requires 0 <= percent
  requires percent < 1000
  ensures result >= 0
{
  var note := 1;
  result := price * percent;
}
