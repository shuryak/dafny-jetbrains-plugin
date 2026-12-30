datatype Reaction = Fresh | Block
datatype Preferences = Preferences(lo: nat, hi: nat, hidden: bool)
datatype Profile = Profile(age: nat, prefs: Preferences)
datatype Pair = Pair(actor: Profile, peer: Profile, mine: Reaction, theirs: Reaction)

predicate Discoverable(a: Profile, b: Profile) {
  !b.prefs.hidden && a.age >= 18 && b.age >= 18 &&
  a.prefs.lo <= b.age <= a.prefs.hi &&
  b.prefs.lo <= a.age <= b.prefs.hi
}

method CheckFeed(p: Pair, count: int) returns (feed: bool, matched: bool)
  ensures feed <==>
    (0 <= count < 30 && Discoverable(p.actor, p.peer) &&
     p.mine == Fresh && p.theirs != Block)
  ensures feed ==>
    (!matched && !p.peer.prefs.hidden && p.actor.age >= 18 && p.peer.age >= 18 &&
     p.actor.prefs.lo <= p.peer.age <= p.actor.prefs.hi &&
     p.peer.prefs.lo <= p.actor.age <= p.peer.prefs.hi)
{
  feed := 0 <= count < 30 && Discoverable(p.actor, p.peer) &&
          p.mine == Fresh && p.theirs != Block;
  matched := false;
}
