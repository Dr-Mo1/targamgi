// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.translation

import com.couchsubs.mobile.core.TranslationDialogue
import org.junit.Assert.*
import org.junit.Test

class ArabicDialogueTest {
    @Test fun speakerListenerGenderAndContinuation() {
        val context = listOf(AiRequest.ContextLine("We need to", "نحتاج أن", "Lucia"))
        val message = AiRequest.userMessage(listOf("and go, Jason!"), context, target = "ar", speaker = "Lucia")
        assertTrue(message.contains("Speaker is a woman."))
        assertTrue(message.contains("Listener (Jason) is a man."))
        assertTrue(message.contains("continues the previous one"))
        assertFalse(AiRequest.userMessage(listOf("and go"), context, target = "ar", speaker = "Jason").contains("continues the previous one"))
        assertFalse(AiRequest.userMessage(listOf("and go"), context, target = "tr", speaker = "Lucia").contains("Speaker:"))
    }
    @Test fun listenerIsInferredFromContext() {
        // Same cases as gender_exam.py self_check_infer_listener.
        assertEquals("Listener: Lucia (a woman)", AiRequest.inferListener(listOf("Lucia"), "Jason"))
        assertEquals("Listener: Jason (a man)", AiRequest.inferListener(listOf("Jason", "Lucia"), "Lucia"))
        assertEquals("Listeners: Real Dimez (women)", AiRequest.inferListener(listOf("Real Dimez"), "Jason"))
        assertEquals("Listener: Andy (gender unknown, use neutral wording)", AiRequest.inferListener(listOf("Andy", null), "Lucia"))
        assertEquals("Listener: unknown, use neutral wording", AiRequest.inferListener(listOf("Jason", "Jason"), "Jason"))
        assertEquals("Listener: unknown, use neutral wording", AiRequest.inferListener(emptyList(), "Jason"))
        assertEquals("Listener: unknown, use neutral wording", AiRequest.inferListener(listOf("Lucia"), null))
        assertEquals("Listener: unknown, use neutral wording", AiRequest.inferListener(listOf("Lucia"), "  "))
        assertEquals("Listener: Dre'Quan (a man)", AiRequest.inferListener(listOf("Dre’Quan"), "Lucia"))
        assertEquals("Listener: Jason (a man)", AiRequest.inferListener(listOf("LUCIA", "Jason"), "lucia"))
        assertEquals("Listener: Brian (a man)", AiRequest.inferListener(listOf(null, "", "Brian", "Lucia"), "Lucia"))
        // In the message: inferred only when the line does not name its listener.
        val context = listOf(AiRequest.ContextLine("Where are you?", null, "Lucia"))
        assertTrue(AiRequest.userMessage(listOf("Right here."), context, target = "ar", speaker = "Jason")
            .contains("Listener: Lucia (a woman)"))
        assertFalse(AiRequest.userMessage(listOf("Right here, Cal."), context, target = "ar", speaker = "Jason")
            .contains("Listener: Lucia"))
    }
    @Test fun scopeIsRestoredOnErrorAndNestedFallback() {
        assertNull(TranslationDialogue.currentSpeaker)
        TranslationDialogue.withSpeaker("Lucia") {
            try { TranslationDialogue.withSpeaker("Jason") { throw IllegalStateException() } } catch (_: IllegalStateException) {}
            assertEquals("Lucia", TranslationDialogue.currentSpeaker)
        }
        assertNull(TranslationDialogue.currentSpeaker)
    }
}
