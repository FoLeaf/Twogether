package app.couplespace.twogether

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegistrationTest {
    @Test fun usernameMatchesTheServerAfterNormalization() {
        assertTrue(validUsername("  Abc.12_- "))
        assertTrue(validUsername("a".repeat(32)))
        assertTrue(validUsername("小鹿"))
        assertTrue(validUsername(" 花园_Ab.2 "))
        assertFalse(validUsername("小🐻"))
        assertFalse(validUsername("花".repeat(33)))
        listOf("ab", ".abc", "a@b.com", "a b", "a".repeat(33)).forEach { assertFalse(validUsername(it)) }
    }

    @Test fun passwordChecksCharactersAndEncodedBytes() {
        assertFalse(validPassword("1234567"))
        assertFalse(validPassword("        "))
        assertTrue(validPassword("花".repeat(24)))
        assertFalse(validPassword("花".repeat(25)))
        assertFalse(validPassword("🌷".repeat(4)))
        assertTrue(validPassword("🌷".repeat(8)))
    }

    @Test fun onlyCompleteMemberIdsCanBeSubmitted() {
        assertTrue(validPartnerUid("a123456789abcde"))
        assertFalse(validPartnerUid("a123456789abcd"))
        assertFalse(validPartnerUid("a123456789abc-e"))
    }
}
