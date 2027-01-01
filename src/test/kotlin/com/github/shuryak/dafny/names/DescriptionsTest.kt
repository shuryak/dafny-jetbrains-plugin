package com.github.shuryak.dafny.names

import org.junit.Assert.assertEquals
import org.junit.Test

class DescriptionsTest {
    private val source = Source("main", """
        // Not about the module.

        module Shop {
          const Limit: int := 5 // beside
          /**
           * Price of an item.
           * In cents.
           */
          ghost function Price<T>(item: T, count: nat := 1): (total: int) requires count > 0 { 1 }
          // One.
          // Two.
          method {:test} Sell(x: int) returns (ok: bool, rest: seq<int>) { var sum: int := x; }
          datatype Item<T> = Known(id: nat) | Lost { predicate Ok() }
          type Small = x: int | x < 9
          class Cart extends object { var total: int }
        }
    """.trimIndent())

    private fun named(name: String): Symbol = source.declared.values.first { it.name == name }

    @Test fun headersLeaveOutBodiesAndContracts() {
        val expected = mapOf(
            "Shop" to "module Shop",
            "Limit" to "const Limit: int",
            "Price" to "function Price<T>(item: T, count: nat := 1): (total: int)",
            "Sell" to "method {:test} Sell(x: int) returns (ok: bool, rest: seq<int>)",
            "sum" to "sum: int",
            "Item" to "datatype Item<T> = Known(id: nat) | Lost",
            "Known" to "Known(id: nat): Item",
            "id" to "id: nat",
            "Small" to "type Small = x: int | x < 9",
            "Cart" to "class Cart extends object",
            "total" to "var total: int",
        )
        assertEquals(expected, expected.keys.associateWith { named(it).header })
    }

    @Test fun documentationIsTheCommentAbove() {
        assertEquals("Price of an item.\nIn cents.", named("Price").documentation)
        assertEquals("One.\nTwo.", named("Sell").documentation)
        for (name in listOf("Shop", "Limit", "Item")) assertEquals(name, "", named(name).documentation)
    }
}
