module Facts {
  datatype Fact = Known(id: nat, age: nat) | Lost

  function Weight(fact: Fact): nat {
    match fact
    case Known(id, years) => years
    case Lost => 0
  }
}
