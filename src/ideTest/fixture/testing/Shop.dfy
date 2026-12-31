module Shop {
  method Total(prices: seq<int>) returns (sum: int)
  {
    sum := 0;
    for i := 0 to |prices| { sum := sum + prices[i]; }
  }

  method {:test} AddsPrices()
  {
    var sum := Total([1, 2]);
    expect sum == 3;
  }

  method {:test} IsFree?()
  {
    var sum := Total([1]);
    expect sum == 0, "not free";
  }
}
