package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.NvidiaPhoneTask
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NvidiaCoreTest {
    @Test fun allRequestedModelsAreKeptAndCatalogFiltersUnavailableIds() {
        val ids = NvidiaRouter.requested.map { it.id }
        assertEquals(11, ids.distinct().size)
        val catalog = JSONObject().put("data", JSONArray().put(JSONObject().put("id", ids[3]))
            .put(JSONObject().put("id", ids[8])).put(JSONObject().put("id", "arbitrary/unknown")))
        val available = NvidiaRouter.catalog(catalog)!!
        assertEquals(listOf(ids[8], ids[3]), NvidiaRouter.ordered(NvidiaRouter.Input.TEXT, available, ids[8]).map { it.id })
        assertEquals(emptyList<NvidiaRouter.Candidate>(), NvidiaRouter.ordered(NvidiaRouter.Input.TEXT, emptySet(), null))
        assertEquals(11, NvidiaRouter.ordered(NvidiaRouter.Input.TEXT, null, null).size)
    }
    @Test fun imageOnlyUsesKnownVisionModelsAndPrivateContentIsNeverRepeated() {
        val vision = NvidiaRouter.ordered(NvidiaRouter.Input.IMAGE, null, null)
        assertEquals(setOf("nvidia/nemotron-3.5-super-vl-120b-a12b", "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"),
            vision.map { it.id }.toSet())
        assertTrue(NvidiaRouter.ordered(NvidiaRouter.Input.IMAGE, setOf("z-ai/glm-5.3-flash"), null).isEmpty())
        assertEquals(1, NvidiaRouter.attempts(NvidiaRouter.Input.IMAGE, null, null, false).size)
        assertEquals(1, NvidiaRouter.attempts(NvidiaRouter.Input.TEXT, null, null, true).size)
    }
    @Test fun authQuotaAndModelAvailabilityHaveDistinctPolicies() {
        assertEquals(NvidiaRouter.Failure.AUTH, NvidiaRouter.failure(401))
        assertEquals(NvidiaRouter.Failure.AUTH, NvidiaRouter.failure(403))
        assertEquals(NvidiaRouter.Failure.THROTTLE, NvidiaRouter.failure(429))
        assertEquals(NvidiaRouter.Failure.UNAVAILABLE, NvidiaRouter.failure(404))
        assertEquals(NvidiaRouter.Failure.SERVER, NvidiaRouter.failure(503))
        assertEquals(NvidiaRouter.Failure.STOP, NvidiaRouter.failure(302))
    }
    @Test fun emptyOrReasoningOnlyOutputsDoNotLookSuccessful() {
        fun wrap(content: Any) = JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content))))
        assertNull(NvidiaRouter.output(JSONObject()))
        assertNull(NvidiaRouter.output(wrap(JSONObject.NULL)))
        assertNull(NvidiaRouter.output(wrap("<think>not a final reply</think>")))
        assertEquals("answer", NvidiaRouter.output(wrap("<think>internal</think>answer")))
        assertEquals("answer", NvidiaRouter.output(wrap(" answer ")))
        assertEquals("hello", NvidiaRouter.output(wrap(JSONArray().put(JSONObject().put("text", "hello")))))
    }
    @Test fun localHistoryIsBoundedAndIgnoresUntrustedRolesAndNonText() {
        val bad = JSONArray().put(JSONObject().put("role", "system").put("content", "unsafe"))
            .put(JSONObject().put("role", "assistant").put("content", "orphan"))
            .put(JSONObject().put("role", "user").put("content", "hi"))
            .put(JSONObject().put("role", "assistant").put("content", JSONObject()))
            .put(JSONObject().put("role", "assistant").put("content", "hello"))
        val clean = NvidiaCore.sanitizedHistory(bad)
        assertEquals(2, clean.length())
        assertEquals("hi", clean.getJSONObject(0).getString("content"))
        assertEquals("hello", clean.getJSONObject(1).getString("content"))
        val many = JSONArray()
        repeat(40) { many.put(JSONObject().put("role", if (it % 2 == 0) "user" else "assistant").put("content", "x".repeat(1500))) }
        assertTrue(NvidiaCore.sanitizedHistory(many).length() <= 12)
    }
    @Test fun localPhoneCommandsAreExplicitAndOneStep() {
        assertEquals(NvidiaPhoneTask.App.YOUTUBE, NvidiaPhoneTask.parse("youtub open karo")?.app)
        assertEquals(NvidiaPhoneTask.App.PHOTOS, NvidiaPhoneTask.parse("photo chalao")?.app)
        assertEquals(NvidiaPhoneTask.App.CALCULATOR, NvidiaPhoneTask.parse("कैलकुलेटर खोलो")?.app)
        assertEquals(NvidiaPhoneTask.Kind.SCROLL_DOWN, NvidiaPhoneTask.parse("scroll down")?.kind)
        assertEquals("Play", NvidiaPhoneTask.parse("tap Play")?.label)
        assertEquals(NvidiaPhoneTask.Kind.BACK, NvidiaPhoneTask.parse("go back")?.kind)
        listOf("open https://youtube.com", "open com.android.settings", "open youtube and upload", "open youtube?",
            "what does open youtube mean", "'open youtube'", "open youtube\nlaunch gmail",
            "tap send", "tap approve", "tap buy", "tap delete", "tap install", "tap permission", "tap 123456",
            "tap पासवर्ड", "tap transfer", "tap agree", "tap subscribe", "tap upload", "tap https://test.com").forEach {
            assertNull(it, NvidiaPhoneTask.parse(it))
        }
        val command = NvidiaPhoneTask.parse("open YouTube")!!
        assertTrue(command.used.compareAndSet(false, true))
        assertFalse(command.used.compareAndSet(false, true))
    }
    @Test fun cancellationBeforeWorkerStartNeverEntersHistoryReadOrTransportGate() {
        val reservation = NvidiaCore.reserveRequest()
        val ready = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val historyReads = java.util.concurrent.atomic.AtomicInteger()
        val requestStarts = java.util.concurrent.atomic.AtomicInteger()
        val worker = java.util.concurrent.FutureTask {
            ready.countDown()
            check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
            NvidiaCore.whileReserved(reservation) { historyReads.incrementAndGet() }
            NvidiaCore.consumeReservation(reservation) { requestStarts.incrementAndGet() }
        }
        Thread(worker, "test-delayed-nvidia-worker").start()
        try {
            assertTrue(ready.await(3, java.util.concurrent.TimeUnit.SECONDS))
            NvidiaCore.cancel()
            release.countDown()
            assertNull(worker.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, historyReads.get())
            assertEquals(0, requestStarts.get())
        } finally {
            release.countDown()
            NvidiaCore.cancel()
        }
    }

    @Test fun reservationIsOpaqueOneUseAndCannotSurviveProviderSwitchOrNewSend() {
        val old = NvidiaCore.reserveRequest()
        val current = NvidiaCore.reserveRequest()
        try {
            assertNull(NvidiaCore.whileReserved(old) { "old history" })
            assertNull(NvidiaCore.consumeReservation(old) { "old network" })
            assertNull(NvidiaCore.consumeReservation(NvidiaCore.Reservation()) { "forged" })
            assertEquals("current history", NvidiaCore.whileReserved(current) { "current history" })
            assertEquals("one actual start", NvidiaCore.consumeReservation(current) { "one actual start" })
            assertNull(NvidiaCore.consumeReservation(current) { "duplicate start" })
            assertNull(NvidiaCore.whileReserved(current) { "stale history" })
        } finally { NvidiaCore.cancel() }
    }

    @Test fun stopBetweenHistorySnapshotAndNetworkStartInvalidatesTheSameReservation() {
        val reservation = NvidiaCore.reserveRequest()
        try {
            assertEquals("already approved snapshot", NvidiaCore.whileReserved(reservation) { "already approved snapshot" })
            NvidiaCore.cancel()
            assertNull(NvidiaCore.consumeReservation(reservation) { "must not transmit snapshot" })
        } finally { NvidiaCore.cancel() }
    }

    @Test fun phoneTapsNeedExactPerAppSafeNavigationLabelNotJustABenignLookingButton() {
        listOf("OK", "Yes", "Join", "Rent", "Start", "Continue", "Next", "Done", "Share", "Sign in",
            "Open", "Allow", "Free trial", "Try now", "Watch and buy", "हो", "हाँ", "ठीक है", "Proceed").forEach {
            assertNull(it, NvidiaPhoneTask.parse("tap " + it))
            assertNull(it, NvidiaCore.parseProposal(JSONObject().put("command", "tap " + it).toString()))
        }
        assertTrue(NvidiaPhoneTask.safeActionLabel("com.google.android.youtube", "Search"))
        assertTrue(NvidiaPhoneTask.safeActionLabel("com.android.calculator2", "7"))
        assertFalse(NvidiaPhoneTask.safeActionLabel("com.google.android.youtube", "7"))
        assertFalse(NvidiaPhoneTask.safeActionLabel("com.google.android.calculator", "Play"))
        assertFalse(NvidiaPhoneTask.safeActionLabel("com.whatsapp", "Search"))
        assertFalse(NvidiaPhoneTask.safeActionLabel("com.google.android.apps.maps", "Start"))
        listOf("open YouTube Music", "open com.google.android.youtube", "open https://youtube.com",
            "open unknown app", "open YouTube; open Gmail", "open YouTube then tap Search").forEach {
            assertNull(it, NvidiaPhoneTask.parse(it))
        }
    }

    @Test fun modelTextIsNotAnExecutableCommandWithoutStrictOneStepValidation() {
        assertNull(NvidiaCore.parseProposal("open youtube"))
        assertNull(NvidiaCore.parseProposal("""{"command":"open youtube","extra":true}"""))
        assertNull(NvidiaCore.parseProposal("""{"command":"open youtube"} injected"""))
        assertNull(NvidiaCore.parseProposal("""{"command":"tap send"}"""))
        assertNull(NvidiaCore.parseProposal("""{"command":"open youtube and upload"}"""))
        assertEquals("open youtube", NvidiaCore.parseProposal("""{"command":"open youtube"}"""))
    }
}
