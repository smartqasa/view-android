package com.smartqasa.view

import android.media.MediaPlayer
import android.os.Looper
import com.smartqasa.view.assist.ReplySource
import com.smartqasa.view.assist.Speech
import com.smartqasa.view.connection.Session
import com.smartqasa.view.core.Dashboard
import com.smartqasa.view.core.DisplayMode
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okio.BufferedSink
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class PortalReplyStreamTest {
    private val reply = Speech()
    private val players = mutableListOf<MediaPlayer>()
    private val outcomes = mutableListOf<Boolean>()
    private val server = MockWebServer()
    private val tail = CountDownLatch(1)
    private val url = "/api/tts_proxy/voice.mp3"
    private lateinit var session: Session
    @Volatile private var valid = true
    private var starts = 0

    @BeforeTest fun setup() {
        ShadowMediaPlayer.setCreateListener { player, _ -> players.add(player) }
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 50) }
        server.start()
        val site = checkNotNull(Dashboard.forSetup("http://127.0.0.1:" + server.port))
        val home = Configuration(site, DisplayMode(kiosk = Product.kiosk), "fixture", installId = "test")
        session = Session.guarded(home, site) { check(valid) }
    }

    @AfterTest fun cleanUp() {
        reply.stop()
        tail.countDown()
        server.close()
        ShadowMediaPlayer.resetStaticState()
    }

    private fun play(path: String = url) = CoroutineScope(Dispatchers.Main.immediate).launch {
        reply.playReply(session, path, {
            assertEquals(Looper.getMainLooper(), Looper.myLooper())
            assertTrue(players.last().isPlaying)
            starts++
        }, {
            assertEquals(Looper.getMainLooper(), Looper.myLooper())
            outcomes += it
        })
    }

    private fun waitUntil(done: () -> Boolean) {
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done()) {
            check(System.nanoTime() < limit)
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
        }
    }

    private fun delayedBody() {
        server.enqueue(MockResponse.Builder().body(object : MockResponseBody {
            override val contentLength = 6L
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("abc").flush()
                tail.await(8, TimeUnit.SECONDS)
                sink.writeUtf8("def").flush()
            }
        }).build())
    }

    @Test fun startsOnceBeforeEndOfDownloadAndWaitsForBothCompletionSignals() {
        delayedBody()
        reply.volume(35)
        val job = play()
        waitUntil { starts == 1 }
        val player = players.single()
        assertEquals(1L, tail.count)
        assertEquals(.35f, shadowOf(player).leftVolume)
        reply.volume(60)
        assertEquals(.60f, shadowOf(player).leftVolume)
        checkNotNull(shadowOf(player).onPreparedListener).onPrepared(player)
        shadowOf(player).invokeCompletionListener()
        assertTrue(outcomes.isEmpty())
        tail.countDown()
        waitUntil { job.isCompleted }
        assertEquals(listOf(true), outcomes)
        assertEquals(1, starts)
        assertEquals(1, server.requestCount)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(player).state)
    }

    @Test fun stoppingCancelsNetworkAndPlaybackWithoutCompletionOrReplay() {
        delayedBody()
        val job = play()
        waitUntil { starts == 1 }
        val player = players.single()
        val stale = checkNotNull(shadowOf(player).onCompletionListener)
        reply.stop()
        waitUntil { job.isCompleted }
        stale.onCompletion(player)
        assertTrue(outcomes.isEmpty())
        assertTrue(job.isCancelled)
        assertEquals(1L, tail.count)
        assertEquals(1, server.requestCount)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(player).state)
    }

    @Test fun cancellingFromTheSessionInterruptsAnUnfinishedStream() {
        delayedBody()
        val job = play()
        waitUntil { starts == 1 }
        job.cancel()
        waitUntil { job.isCompleted }
        assertTrue(outcomes.isEmpty())
        assertEquals(1L, tail.count)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(players.single()).state)
    }

    @Test fun decoderFailureNeverReplaysOrAuthorizesFollowUp() {
        delayedBody()
        val job = play()
        waitUntil { starts == 1 }
        shadowOf(players.single()).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        waitUntil { job.isCompleted }
        assertEquals(listOf(false), outcomes)
        assertEquals(1L, tail.count)
        assertEquals(1, starts)
        assertEquals(1, server.requestCount)
    }

    @Test fun sessionChangeDuringPreparationNeverStartsPlayback() {
        server.enqueue(MockResponse.Builder().body("reply").build())
        val job = play()
        waitUntil { players.isNotEmpty() }
        valid = false
        waitUntil { job.isCompleted }
        assertEquals(0, starts)
        assertEquals(listOf(false), outcomes)
    }

    @Test fun rejectsOtherOriginsRedirectsAndOversizedResponsesBeforePlayback() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", url).build())
        server.enqueue(MockResponse.Builder().body("x").setHeader("Content-Length", "8388608").build())
        for (path in listOf("https://elsewhere.example" + url, "/api/states", url, url)) {
            val job = play(path)
            waitUntil { job.isCompleted }
        }
        assertEquals(2, server.requestCount)
        assertEquals(List(4) { false }, outcomes)
        assertTrue(players.isEmpty())
    }

    @Test fun unknownLengthRepliesCanBeReadBeforeEofAndSupportSeeks() = streamAndSeek(false)

    @Test fun knownLengthDoesNotInviteDecoderTailSeeksBeforeEof() = streamAndSeek(true)

    private fun streamAndSeek(declared: Boolean) {
        val source = ReplySource()
        val bytes = ByteArray(48_000) { it.toByte() }
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos > 0) tail.await(8, TimeUnit.SECONDS)
                return super.read(b, off, len)
            }
        }
        val download = CompletableFuture.runAsync {
            source.receive(input, if (declared) bytes.size.toLong() else -1L)
        }
        waitUntil { source.ready.isCompleted }
        val sample = ByteArray(5)
        assertEquals(-1L, source.size)
        assertEquals(5, source.readAt(0, sample, 0, 5))
        assertEquals(bytes.take(5), sample.toList())
        val later = CompletableFuture.supplyAsync { source.readAt(47_998, sample, 0, 5) }
        assertFalse(later.isDone)
        tail.countDown()
        download.get(2, TimeUnit.SECONDS)
        assertEquals(2, later.get(2, TimeUnit.SECONDS))
        assertEquals(bytes.size.toLong(), source.size)
        assertEquals(2, source.readAt(47_998, sample, 0, 5))
        assertEquals(-1, source.readAt(48_000, sample, 0, 5))
        assertEquals(2, source.readAt(10, sample, 2, 2))
        assertEquals(listOf(bytes[47_998], bytes[47_999], 10.toByte(), 11.toByte(), 4.toByte()), sample.toList())
        source.close()
    }

    @Test fun closingUnblocksReads() {
        val stalled = ReplySource()
        val read = CompletableFuture.supplyAsync { assertFailsWith<IOException> { stalled.readAt(0, ByteArray(1), 0, 1) } }
        assertFalse(read.isDone)
        stalled.close()
        read.get(2, TimeUnit.SECONDS)
    }

    @Test fun rejectsEmptyTruncatedAndOversizedStreams() {
        for ((bytes, length) in listOf(0 to -1L, 2 to 3L, 3 to 2L, 8_388_608 to -1L)) {
            ReplySource().use {
                assertFailsWith<IllegalStateException> { it.receive(ByteArray(bytes).inputStream(), length) }
            }
        }
    }
}
