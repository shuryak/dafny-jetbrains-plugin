include "Scale.dfy"

method Shelve(parcel: Parcel) returns (fits: bool) {
  fits := Burden(parcel) <= 10; // Burden in a comment stays.
}
