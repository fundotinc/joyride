package inc.`fun`.joyride.skydive

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.*
import java.nio.ByteBuffer

/** Synthetic pixels only. Exercises the packaged engine, codec and peer on the actual phone. */
class LoopbackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val received = Channel<String>(8)
    private fun DataChannel.listen(open: CompletableDeferred<Unit>, receive: (String) -> Unit) {
        registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}
            override fun onStateChange() { if (state() == DataChannel.State.OPEN) open.complete(Unit) }
            override fun onMessage(buffer: DataChannel.Buffer) = receive(Charsets.UTF_8.decode(buffer.data).toString())
        })
    }
    private fun DataChannel.text(value: String) {
        check(send(DataChannel.Buffer(ByteBuffer.wrap(value.toByteArray()), false)))
    }

    @Test fun accessRefusalCrossesTheEmbeddedBridge(): Unit = runBlocking {
        val outcome = CompletableDeferred<SkydiveCalls.Outcome>()
        val calls = SkydiveCalls(context, {}, { fail("Unexpected session") },
            { outcome.complete(it) }) { _, _, _ -> fail("Unexpected input") }
        try {
            calls.post("start", JSONObject().put("id", "test").put("task", ""))
            calls.post("event", """{"type":"error","error":{"code":"access_denied"}}""")
            assertEquals(SkydiveCalls.Outcome.ACCESS_DENIED, withTimeout(5000) { outcome.await() })
        } finally {
            calls.close()
        }
    }

    @Test fun typedRequestWaitsForReceiptWithoutAnAudioOrVideoDevice(): Unit = runBlocking {
        val prompt = "Open Clock\nSet a timer for 12 minutes"
        val sent = CompletableDeferred<String>()
        val active = CompletableDeferred<Unit>()
        val calls = SkydiveCalls(context, { sent.complete(it) }, { active.complete(Unit) },
            { active.completeExceptionally(IllegalStateException("Session closed")) }) { _, _, _ -> fail("Unexpected input") }
        try {
            calls.post("start", JSONObject().put("id", "test").put("task", prompt))
            calls.post("event", """{"type":"session.created","session":{"id":"test"}}""")
            val request = JSONObject(withTimeout(5000) { sent.await() })
            assertEquals("input.text.append", request.getString("type"))
            assertEquals("typed", request.getString("source"))
            assertEquals(prompt, request.getString("text"))
            assertFalse(active.isCompleted)
            calls.post("event", JSONObject().put("type", "input.accepted").put("delivery", "inference_transport")
                .put("client_event_id", request.getString("event_id")).toString())
            withTimeout(5000) { active.await() }
        } finally {
            calls.close()
        }
    }

    @Test fun phoneFollowUpsSurviveTurnEndAndWaitForTheirOwnReceipt(): Unit = runBlocking {
        for (initial in listOf("", "Open Clock")) {
            val sent = Channel<String>(8)
            val events = Channel<String>(8)
            val calls = SkydiveCalls(context, { sent.trySend(it) }, { events.trySend("active") },
                { events.trySend(it.name) }, { events.trySend("accepted") }) { _, _, _ -> fail("Unexpected input") }
            fun event(json: String) = calls.post("event", json)
            fun accept(request: JSONObject) = event(JSONObject().put("type", "input.accepted")
                .put("delivery", "inference_transport").put("client_event_id", request.getString("event_id")).toString())
            fun command(n: Int, type: String) = event("""{"type":"computer.commands","batch_seq":$n,"updates":[
                {"op":"ready","command_id":"c$n","command":{"type":"computer.$type"}}]}""")
            try {
                withTimeout(20_000) {
                    calls.post("start", JSONObject().put("id", "test").put("task", initial))
                    event("""{"type":"session.created","session":{"id":"test"}}""")
                    if (initial.isNotEmpty()) accept(JSONObject(sent.receive()))
                    assertEquals("active", events.receive())
                    command(1, "stop")
                    assertEquals("computer.command.results", JSONObject(sent.receive()).getString("type"))
                    calls.post("append", "Change the timer to 20 minutes")
                    val request = JSONObject(sent.receive())
                    assertEquals("input.text.append", request.getString("type"))
                    assertEquals("Change the timer to 20 minutes", request.getString("text"))
                    if (initial.isEmpty()) event("""{"type":"input.accepted","delivery":"inference_transport"}""")
                    command(2, "stop")
                    accept(JSONObject(sent.receive()))
                    assertTrue(events.tryReceive().isFailure)
                    accept(request)
                    assertEquals("accepted", events.receive())
                    command(3, "hangup")
                    assertEquals("FINISHED", events.receive())
                }
            } finally { calls.close() }
        }
    }

    @Test fun typedPeerCanAttachAnAudioTrackWithoutRestartingOrRecording() {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val peer = factory.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }, PeerEvents())!!
        peer.setAudioRecording(false)
        peer.setAudioPlayout(false)
        val sender = peer.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
        val source = factory.createAudioSource(MediaConstraints())
        val track = factory.createAudioTrack("mic", source)
        try {
            assertNull(sender.track())
            assertTrue(track.setEnabled(false))
            assertTrue(sender.setTrack(track, false))
            assertEquals("mic", sender.track()?.id())
            assertFalse(track.enabled())
        } finally {
            peer.dispose()
            track.dispose()
            source.dispose()
            factory.dispose()
        }
    }

    @Test fun senderAcceptsBatterySaverAndRestoresNormalRate() {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val peer = factory.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }, PeerEvents())!!
        val source = factory.createVideoSource(true)
        val track = factory.createVideoTrack("screen", source)
        try {
            val sender = peer.addTransceiver(track,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
            for (saving in listOf(false, true, false)) {
                val limits = SessionLimits.forState(false, saving, android.os.PowerManager.THERMAL_STATUS_NONE)
                SkydiveVideo.configure(sender, limits.bitrateBps)
                val params = sender.parameters
                assertEquals(RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION, params.degradationPreference)
                assertEquals(limits.bitrateBps, params.encodings.single().maxBitrateBps)
            }
        } finally {
            peer.dispose()
            track.dispose()
            source.dispose()
            factory.dispose()
        }
    }

    @Test fun webRtcAndCommands(): Unit = runBlocking {
        val started = SystemClock.elapsedRealtime()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val stamp = CompletableDeferred<Long>()
        val decoded = CompletableDeferred<Unit>()
        val epoch = java.util.concurrent.atomic.AtomicLong(7)
        val sizes = Channel<Pair<Int, Int>>(Channel.CONFLATED)
        val pictures = Channel<Pair<Long,Long>>(Channel.CONFLATED)
        val rates = InstrumentationRegistry.getArguments().getString("motion")?.split(",")?.map { it.toInt() }.orEmpty()
        val probe = if (rates.isNotEmpty()) MotionProbe() else null
        val ready = CompletableDeferred<Unit>()
        val sent = Channel<String>(8)
        val calls = SkydiveCalls(context, { sent.trySend(it) }, { ready.complete(Unit) },
            { ready.completeExceptionally(IllegalStateException("Protocol closed")) }) { method, p, ack ->
            when (method) {
                "type_text", "skydive_label" -> received.trySend(p.getString("text"))
                "skydive_ink" -> received.trySend(if (p.optBoolean("clear")) "clear" else p.getJSONArray("xy").toString())
            }
            ack(true)
        }
        val encoder = SkydiveVideo(egl.eglBaseContext, epoch::get, { window, time, w, h ->
            calls.post("frame", JSONObject().put("frame_id", time).put("input_video_capture_ntp_ms", time)
                .put("width", w).put("height", h).put("input_window", window))
            pictures.trySend(window to time)
            stamp.complete(time)
        }, { stamp.completeExceptionally(IllegalStateException("Encoder failed")) })
        assertTrue("No hardware encoder", encoder.supportedCodecs.isNotEmpty())
        val factory = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(HardwareVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        val observer = PeerEvents()
        val receiver = object : PeerEvents() {
            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.addSink {
                    sizes.trySend(it.rotatedWidth to it.rotatedHeight)
                    if (!decoded.complete(Unit)) probe?.received(it)
                }
            }
        }
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }
        val a = factory.createPeerConnection(config, observer)!!
        val b = factory.createPeerConnection(config, receiver)!!
        listOf(a,b).forEach { it.setAudioPlayout(false); it.setAudioRecording(false) }
        val source = factory.createVideoSource(true)
        val track = factory.createVideoTrack("screen", source)
        a.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        val sender = a.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
        SkydiveVideo.configure(sender)
        val init = DataChannel.Init().apply { negotiated = true; id = 0 }
        val client = a.createDataChannel("", init)
        val server = b.createDataChannel("", init)
        val opened = CompletableDeferred<Unit>()
        val messages = Channel<String>(8)
        client.listen(CompletableDeferred()) { calls.post("event", it) }
        server.listen(opened) { messages.trySend(it) }
        try {
            withTimeout(15000L + rates.size * 12000L) {
                val offer = Description().also { a.createOffer(it, MediaConstraints()) }.await()!!
                Description().also { a.setLocalDescription(it, offer) }.await()
                observer.gathered.await()
                Description().also { b.setRemoteDescription(it, a.localDescription) }.await()
                val answer = Description().also { b.createAnswer(it, MediaConstraints()) }.await()!!
                Description().also { b.setLocalDescription(it, answer) }.await()
                receiver.gathered.await()
                calls.post("start", JSONObject().put("id","demo").put("task","type").put("ink",true))
                Description().also { a.setRemoteDescription(it, b.localDescription) }.await()
                opened.await()
                Log.i("Joyride", "Test channel open")
                server.text("""{"type":"session.created","session":{"id":"demo"}}""")
                client.text(sent.receive())
                val request = JSONObject(messages.receive())
                assertEquals("input.text.append", request.getString("type"))
                server.text(JSONObject().put("type","input.accepted").put("delivery","inference_transport")
                    .put("client_event_id",request.getString("event_id")).toString())
                ready.await()
                Log.i("Joyride", "Test typed handshake complete")
                source.capturerObserver.onCapturerStarted(true)
                val frames = launch {
                    while (isActive && !decoded.isCompleted) {
                        val frame = VideoFrame(JavaI420Buffer.allocate(540,1212),0,System.nanoTime())
                        source.capturerObserver.onFrameCaptured(frame)
                        frame.release()
                        delay(67)
                    }
                }
                val time = stamp.await()
                Log.i("Joyride", "Test encoded picture")
                decoded.await()
                frames.cancelAndJoin()
                val first = SystemClock.elapsedRealtime()
                server.text("""{"type":"computer.label.updated","label":"Hello","input_video_capture_ntp_ms":$time}""")
                assertEquals("Hello", received.receive())
                server.text("""{"type":"computer.commands","batch_seq":0,"updates":[{"op":"ready","command_id":"stroke","input_video_capture_ntp_ms":$time,"command":{"type":"computer.ink","tool":"pen","points":["12,123","18,200"],"size":4,"color":"blue"}},{"op":"ready","command_id":"clear","input_video_capture_ntp_ms":$time,"command":{"type":"computer.annotations.clear"}}]}""")
                assertEquals("[12,123,18,200]", received.receive())
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                assertEquals("clear", received.receive())
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                val command = """{"type":"computer.commands","batch_seq":1,"updates":[{"op":"ready","command_id":"1","input_video_capture_ntp_ms":$time,"command":{"type":"computer.text","text":"Café 🚀\nhello"}}]}"""
                server.text(command)
                assertEquals("Café 🚀\nhello", received.receive())
                client.text(sent.receive())
                val result = JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0)
                assertEquals("succeeded", result.getString("status"))
                Log.i("Joyride", "Test first decode ${first-started} ms, command round trip ${SystemClock.elapsedRealtime()-first} ms")
                server.text(command.replace("\"1\"","\"2\"").replace("seq\":1", "seq\":2"))
                client.text(sent.receive())
                assertEquals("skipped", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                if (probe == null) for ((w,h) in listOf(1212 to 540, 540 to 1212)) {
                    calls.post("interrupt")
                    val window = epoch.incrementAndGet()
                    source.adaptOutputFormat(w, h, SkydiveVideo.MAX_FPS)
                    val feed = launch {
                        while (isActive) {
                            val frame = VideoFrame(JavaI420Buffer.allocate(w,h), 0, System.nanoTime())
                            source.capturerObserver.onFrameCaptured(frame)
                            frame.release()
                            delay(67)
                        }
                    }
                    while (sizes.receive() != (w to h)) continue
                    feed.cancelAndJoin()
                    var picture = pictures.receive()
                    while (picture.first != window) picture = pictures.receive()
                    server.text("""{"type":"computer.label.updated","label":"Rotated","input_video_capture_ntp_ms":${picture.second}}""")
                    assertEquals("Rotated", received.receive())
                }
                probe?.run(egl.eglBaseContext, a, source, rates)
            }
        } finally {
            calls.close()
            client.unregisterObserver()
            server.unregisterObserver()
            client.dispose()
            server.dispose()
            a.dispose()
            b.dispose()
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }
}
