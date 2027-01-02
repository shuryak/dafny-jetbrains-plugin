package com.github.shuryak.dafny.names

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InheritanceTest {
    private fun inheritance(vararg files: String): Pair<Inheritance, Map<String, Symbol>> {
        val sources = files.mapIndexed { index, text -> Source("file$index", text) }
        return Inheritance(Names(sources)) to sources.flatMap { it.declarations }.associateBy { it.qualifiedName }
    }
    private fun List<Symbol>.names() = map { it.qualifiedName }.toSet()

    @Test fun traitsLeadToTypesInOtherFiles() {
        val (inheritance, all) = inheritance(
            "module Zoo { trait Animal { const legs: int method Speak() } trait Pet extends Animal { } }",
            """
                module Home {
                  import opened Zoo
                  import Z = Zoo
                  type Alias = Animal
                  class Dog extends Pet { const legs := 4 method Speak() { } method Run() { } }
                  datatype Fish extends Z.Animal = Fish(size: int) { method Speak() { } }
                  class Cat extends Alias { method Speak() { } }
                  class Speaker { method Speak() { } }
                }
            """,
        )
        fun found(name: String) = inheritance.implementations(all.getValue(name)).names()
        assertEquals(setOf("Zoo.Pet", "Home.Dog", "Home.Fish", "Home.Cat"), found("Zoo.Animal"))
        assertEquals(setOf("Home.Dog"), found("Zoo.Pet"))
        assertEquals(setOf("Home.Dog.Speak", "Home.Fish.Speak", "Home.Cat.Speak"), found("Zoo.Animal.Speak"))
        assertEquals(setOf("Home.Dog.legs"), found("Zoo.Animal.legs"))
        for (name in listOf("Home.Dog", "Home.Dog.Speak", "Home.Dog.Run")) assertEquals(emptySet<String>(), found(name))

        fun above(name: String) = inheritance.supers(all.getValue(name)).names()
        // Pet doesn't mention the method, so the link goes past it.
        assertEquals(setOf("Zoo.Animal.Speak"), above("Home.Dog.Speak"))
        assertEquals(setOf("Zoo.Pet"), above("Home.Dog"))
        for (name in listOf("Home.Dog.Run", "Home.Speaker.Speak", "Zoo.Animal.Speak")) {
            assertEquals(emptySet<String>(), above(name))
        }
    }

    @Test fun modulesLeadToTheirRefinements() {
        val (inheritance, all) = inheritance("""
            abstract module Spec { type State predicate Valid(s: State) lemma Safe() }
            module Impl refines Spec { datatype State = On | Off predicate Valid(s: State) { true } }
            module Other { predicate Valid() { true } }
        """)
        fun found(name: String) = inheritance.implementations(all.getValue(name)).names()
        assertEquals(setOf("Impl"), found("Spec"))
        assertEquals(setOf("Impl.State"), found("Spec.State"))
        assertEquals(setOf("Impl.Valid"), found("Spec.Valid"))
        assertEquals(emptySet<String>(), found("Spec.Safe"))
        assertEquals(setOf("Spec.Valid"), inheritance.supers(all.getValue("Impl.Valid")).names())
    }

    @Test fun aDiamondGivesEachDeclarationOnce() {
        val (inheritance, all) = inheritance("""
            trait Top { method M() } trait Left extends Top { } trait Right extends Top { }
            class Bottom extends Left, Right { method M() { } }
        """)
        assertEquals(listOf("Bottom.M"), inheritance.implementations(all.getValue("Top.M")).map { it.qualifiedName })
        assertEquals(listOf("Top.M"), inheritance.supers(all.getValue("Bottom.M")).map { it.qualifiedName })
    }

    @Test fun cyclesEnd() {
        val (inheritance, all) = inheritance("""
            trait A extends B { method M() } trait B extends A { } trait C extends C { method M() } type D = D
            class E extends D { method M() } module F refines F { trait A extends A { method M() } }
        """)
        for (symbol in all.values) {
            inheritance.implementations(symbol)
            inheritance.supers(symbol)
        }
    }

    @Test fun aSetInAContractIsNotABody() {
        val (_, all) = inheritance("""
            trait T {
              method Empty() { } method Default() ensures true { } function Get(): int reads this { 1 }
              method Plain() method Same() ensures s == {} method Frame() modifies {this}
              function Read(): int reads {this}
              var s: set<int>
            }
        """)
        for (name in listOf("Empty", "Default", "Get")) assertTrue(name, all.getValue("T.$name").hasBody)
        for (name in listOf("Plain", "Same", "Frame", "Read")) assertFalse(name, all.getValue("T.$name").hasBody)
    }
}
