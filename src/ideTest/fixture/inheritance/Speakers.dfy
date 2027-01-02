trait Speaker {
  method Speak() returns (volume: int)
    ensures volume > 0
}

class Loud extends Speaker {
  constructor() { }
  method Speak() returns (volume: int)
    ensures volume > 0
  {
    volume := 10;
  }
}
