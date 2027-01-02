include "Speakers.dfy"

class Quiet extends Speaker {
  constructor() { }
  method Speak() returns (volume: int)
    ensures volume > 0
  {
    volume := 1;
  }
}

method Ask(speaker: Speaker) {
  var heard := speaker.Speak();
}
