module Accounts {
  datatype Account = Account(id: nat, enabled: bool)

  predicate Active(a: Account) {
    a.id > 0 && a.enabled
  }

  function Enable(a: Account): Account
    requires a.id > 0
    ensures Active(Enable(a))
    ensures Enable(a).id == a.id
  {
    Account(a.id, true)
  }

  method CheckAccount() {
    var before := Account(42, false);
    var after := Enable(before);
    assert Active(after);
    assert after.id == 42;
  }
}
