package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test

class VoicePassphraseTest {
    @Test fun normalizesCaseWhitespaceAndPunctuation() {
        assertEquals("open sesame", VoicePassphraseHasher.normalize("  Open,  Sesame!  "))
        assertEquals("run it now", VoicePassphraseHasher.normalize("run-it_now."))
    }

    @Test fun enforcesLengthBounds() {
        assertFalse(VoicePassphraseHasher.isValid(""))
        assertFalse(VoicePassphraseHasher.isValid("ok"))
        assertFalse(VoicePassphraseHasher.isValid("a".repeat(65)))
        assertTrue(VoicePassphraseHasher.isValid("alpha beta"))
    }

    @Test fun hashesAndVerifiesWithSaltInConstantTime() {
        val salt = VoicePassphraseHasher.newSalt()
        val digest = VoicePassphraseHasher.hash("Alpha Bravo", salt)
        assertTrue(VoicePassphraseHasher.verify("alpha bravo.", salt = salt, expectedHash = digest))
        assertTrue(VoicePassphraseHasher.matchesAny(listOf("wrong phrase", "ALPHA, bravo!"), digest, salt))
        assertFalse(VoicePassphraseHasher.verify("alpha charlie", digest, salt))
        assertFalse(VoicePassphraseHasher.matchesAny(listOf("hello", "world"), digest, salt))
    }

    @Test fun differentSaltsProduceDifferentDigests() {
        val s1 = VoicePassphraseHasher.newSalt()
        val s2 = VoicePassphraseHasher.newSalt()
        val h1 = VoicePassphraseHasher.hash("green lantern", s1)
        val h2 = VoicePassphraseHasher.hash("green lantern", s2)
        assertFalse(h1.contentEquals(h2))
    }

    @Test fun detectsExactDenyCommands() {
        assertTrue(VoicePassphraseHasher.isDenyCommand("Cancel."))
        assertTrue(VoicePassphraseHasher.isDenyCommand("  deny  "))
        assertTrue(VoicePassphraseHasher.isDenyCommand("Never mind!"))
        assertFalse(VoicePassphraseHasher.isDenyCommand("don't cancel it"))
        assertFalse(VoicePassphraseHasher.isDenyCommand("open sesame"))
    }
}
