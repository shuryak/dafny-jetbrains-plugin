module Garden {
  datatype Plant = Rose(height: nat) | Fern

  type Season = month: nat | 1 <= month <= 12 witness 1

  const Limit := 5

  trait Keeper {
    method Water(amount: nat) modifies this
  }

  class Robot extends Keeper {
    var tank: nat
    constructor(full: nat) { tank := full; }
    method Water(amount: nat) modifies this {
      tank := if tank > amount then tank - amount else 0;
    }
    predicate Empty() reads this { tank == 0 }
  }

  ghost function Tallest(plants: seq<Plant>): nat {
    if plants == [] then 0 else 1
  }

  lemma Grows(plant: Plant) ensures Limit > 0 { }
}

method Plan() {
  print Garden.Limit;
}
