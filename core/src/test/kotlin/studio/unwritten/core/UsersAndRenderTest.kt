package studio.unwritten.core

import kotlinx.coroutines.test.runTest
import studio.unwritten.core.model.*
import studio.unwritten.core.render.*
import studio.unwritten.core.users.*
import studio.unwritten.core.visual.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class MemUsers : UserRepository {
    val p = mutableListOf<UserProfile>(); val u = mutableListOf<UsageRecord>()
    override suspend fun profiles() = p.toList()
    override suspend fun save(p: UserProfile) { this.p.removeAll { it.id == p.id }; this.p += p }
    override suspend fun delete(id: String) { p.removeAll { it.id == id } }
    override suspend fun addUsage(r: UsageRecord) { u += r }
    override suspend fun usage(userId: String?, fromMillis: Long, toMillis: Long) = u.filter { (userId == null || it.userId == userId) && it.at in fromMillis until toMillis }
}

class UsersAndRenderTest {
    @Test fun quotasAdminUnlimitedAndFiveProfiles() = runTest {
        val um = UserManager(MemUsers())
        val admin = um.ensureAdmin()
        assertNull(admin.monthlyVideoQuota)
        val u = um.create("Maria", quota = 2, pin = "1234")
        assertTrue(um.verifyPin(u, "1234")); assertFalse(um.verifyPin(u, "9999"))
        repeat(2) { um.record(u.id, null, UsageKind.VIDEO_STARTED) }
        assertIs<QuotaDecision.Denied>(um.check(u.id))
        repeat(50) { um.record(admin.id, null, UsageKind.VIDEO_STARTED) }
        assertIs<QuotaDecision.Allowed>(um.check(admin.id))
        um.setQuota(admin, u.id, 30)
        assertEquals(28, (um.check(u.id) as QuotaDecision.Allowed).remaining)
        assertFailsWith<IllegalArgumentException> { um.setQuota(admin, u.id, null) }
        um.create("B"); um.create("C"); um.create("D")
        assertFailsWith<IllegalArgumentException> { um.create("E") }
    }

    /** Records frames instead of encoding; can be told to crash at a given frame. */
    class FakeEncoderFactory(var crashAtSegmentFrame: Pair<Int, Long>? = null) : EncoderFactory {
        override val description = "fake"
        var segmentsOpened = 0
        override fun create(out: File, width: Int, height: Int, fps: Int, bitrate: Int): FrameEncoder {
            val seg = segmentsOpened++
            return object : FrameEncoder {
                var frames = 0
                override fun drawFrame(frameIndex: Long, draw: (Canvas2D) -> Unit) {
                    if (crashAtSegmentFrame?.let { it.first == seg && it.second == frameIndex } == true) throw IllegalStateException("simulated encoder crash")
                    frames++
                }
                override fun finish() { out.writeBytes(ByteArray(2048) { 1 }) }
                override fun close() {}
            }
        }
    }

    @Test fun segmentedRenderResumesAfterCrash() = runTest {
        val dir = Files.createTempDirectory("render").toFile()
        val muxer = object : Muxer { override fun concatAndMux(segments: List<File>, audioWav: File, out: File, fps: Int) { out.writeBytes(ByteArray(8192)) } }
        val f = FakeEncoderFactory(crashAtSegmentFrame = 2 to 10L)
        val job = RenderJob(File(dir, "w"), File(dir, "out.mp4"), 64, 36, 10, 1000, 95.0, File(dir, "a.wav"), "hash", segmentSec = 30)
        val e = assertFailsWith<ProductionException> { SegmentedRenderer(f, muxer).render(job, { _, _ -> }) {} }
        assertEquals(ErrorCodes.RENDER_ENCODER, e.error.code)
        assertEquals(3, f.segmentsOpened)
        val f2 = FakeEncoderFactory()
        SegmentedRenderer(f2, muxer).render(job, { _, _ -> }) {}
        assertEquals(2, f2.segmentsOpened, "segments 0 and 1 were reused from the checkpoint")
        assertTrue(job.output.exists())
    }
}
