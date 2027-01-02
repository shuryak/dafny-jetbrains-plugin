datatype Parcel = Box(weight: nat) | Nothing

function Burden(parcel: Parcel): nat {
  if parcel.Box? then parcel.weight else 0
}

function Doubled(parcel: Parcel): nat { 2 * Burden(parcel) }
