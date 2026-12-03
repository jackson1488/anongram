package com.anongram.app.features.auth

import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomQuizIndicesTest {

    @Test
    fun picks4UniqueIndicesInRange1To24AndNotConstant() {
        val observedSets = mutableSetOf<List<Int>>()
        repeat(40) {
            val indices = Bip39DictionaryRuEn.pickRandomQuizIndices(4)
            assertEquals(4, indices.size)
            assertEquals(4, indices.toSet().size)
            assertTrue(indices.all { it in 1..24 })
            observedSets.add(indices)
        }
        assertTrue("Expected non-constant random draws, got: $observedSets", observedSets.size > 5)
        assertTrue(observedSets.none { it == listOf(3, 7) })
    }
}
