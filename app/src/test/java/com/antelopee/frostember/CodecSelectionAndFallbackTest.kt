package com.antelopee.frostember

import com.antelopee.frostember.codec.CodecSelectionPolicy
import com.antelopee.frostember.codec.EncoderCandidate
import com.antelopee.frostember.codec.IntBounds
import com.antelopee.frostember.codec.VideoEncoderProfileResolver
import com.antelopee.frostember.data.AudioSourceOption
import com.antelopee.frostember.data.ResolutionOption
import com.antelopee.frostember.data.VideoCodecOption
import com.antelopee.frostember.service.PauseTimestampTracker
import com.antelopee.frostember.service.RecordingStorageHelper
import com.antelopee.frostember.service.softClipSample
import com.antelopee.frostember.util.BitrateAdvisor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CodecSelectionAndFallbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `av1 software encoder is rejected while hardware surface av1 is accepted on API 34+`() {
        val swOnlyCandidates = listOf(
            EncoderCandidate(
                name = "c2.android.av1.encoder",
                mimeType = "video/av01",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isAlias = false,
                supportsSurfaceInput = true
            ),
            EncoderCandidate(
                name = "c2.qti.avc.encoder",
                mimeType = "video/avc",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isAlias = false,
                supportsSurfaceInput = true
            )
        )

        val swReport = CodecSelectionPolicy.inspectCapabilities(swOnlyCandidates, apiLevel = 35)
        assertFalse(swReport.av1HardwareSupported)
        assertFalse(swReport.isAv1Usable)

        val swResolved = CodecSelectionPolicy.resolveEffectiveCodec(
            VideoCodecOption.AV1,
            swOnlyCandidates,
            apiLevel = 35
        )
        assertTrue(swResolved.downgraded)
        assertEquals(VideoCodecOption.H264, swResolved.effective)
        assertEquals("c2.qti.avc.encoder", swResolved.preferredCodecName)

        val hwCandidates = swOnlyCandidates + EncoderCandidate(
            name = "c2.qti.av1.encoder",
            mimeType = "video/av01",
            isHardwareAccelerated = true,
            isSoftwareOnly = false,
            isAlias = false,
            supportsSurfaceInput = true
        )
        val api33Report = CodecSelectionPolicy.inspectCapabilities(hwCandidates, apiLevel = 33)
        assertFalse(api33Report.av1ApiSupported)
        assertFalse(api33Report.isAv1Usable)

        val api34Resolved = CodecSelectionPolicy.resolveEffectiveCodec(
            VideoCodecOption.AV1,
            hwCandidates,
            apiLevel = 34
        )
        assertFalse(api34Resolved.downgraded)
        assertEquals(VideoCodecOption.AV1, api34Resolved.effective)
        assertEquals("c2.qti.av1.encoder", api34Resolved.preferredCodecName)
    }

    @Test
    fun `hevc software only encoder downgrades to hardware h264`() {
        val candidates = listOf(
            EncoderCandidate(
                name = "c2.android.hevc.encoder",
                mimeType = "video/hevc",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isAlias = false,
                supportsSurfaceInput = true
            ),
            EncoderCandidate(
                name = "omx.google.hevc.encoder",
                mimeType = "video/hevc",
                isHardwareAccelerated = false,
                isSoftwareOnly = true,
                isAlias = false,
                supportsSurfaceInput = true
            ),
            EncoderCandidate(
                name = "c2.exynos.avc.encoder",
                mimeType = "video/avc",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isAlias = false,
                supportsSurfaceInput = true
            )
        )

        val report = CodecSelectionPolicy.inspectCapabilities(candidates, apiLevel = 34)
        assertFalse(report.hevcHardwareSupported)
        assertTrue(report.h264HardwareSupported)

        val resolved = CodecSelectionPolicy.resolveEffectiveCodec(
            VideoCodecOption.HEVC,
            candidates,
            apiLevel = 34
        )
        assertTrue(resolved.downgraded)
        assertEquals(VideoCodecOption.H264, resolved.effective)
        assertEquals("c2.exynos.avc.encoder", resolved.preferredCodecName)
        assertNotNull(resolved.reasonMessage)
    }

    @Test
    fun `encoder missing surface color format and legacy software blacklist are rejected`() {
        val noSurfaceHw = EncoderCandidate(
            name = "c2.vendor.av1.encoder",
            mimeType = "video/av01",
            isHardwareAccelerated = true,
            isSoftwareOnly = false,
            isAlias = false,
            supportsSurfaceInput = false
        )
        assertFalse(CodecSelectionPolicy.isStrictHardwareSurfaceEncoder(noSurfaceHw, "video/av01", apiLevel = 34))

        val aliasHw = EncoderCandidate(
            name = "OMX.qcom.video.encoder.avc",
            mimeType = "video/avc",
            isHardwareAccelerated = true,
            isSoftwareOnly = false,
            isAlias = true,
            supportsSurfaceInput = true
        )
        assertFalse(CodecSelectionPolicy.isStrictHardwareSurfaceEncoder(aliasHw, "video/avc", apiLevel = 34))

        for (badName in listOf("c2.google.av1.encoder", "omx.ffmpeg.hevc", "vendor.foo.sw.enc", "omx.google.h264")) {
            val c = EncoderCandidate(
                name = badName,
                mimeType = "video/avc",
                isHardwareAccelerated = true,
                isSoftwareOnly = false,
                isAlias = false,
                supportsSurfaceInput = true
            )
            assertFalse(
                "Expected software blacklist rejection for $badName",
                CodecSelectionPolicy.isStrictHardwareSurfaceEncoder(c, "video/avc", apiLevel = 28)
            )
        }
    }

    @Test
    fun `runtime fallback chain builds ordered AV1 to HEVC to H264 plan`() {
        val fullHw = listOf(
            EncoderCandidate("c2.qti.av1.encoder", "video/av01", true, false, false, true),
            EncoderCandidate("c2.qti.hevc.encoder", "video/hevc", true, false, false, true),
            EncoderCandidate("c2.qti.avc.encoder", "video/avc", true, false, false, true)
        )
        val fullChain = CodecSelectionPolicy.buildRuntimeFallbackChain(VideoCodecOption.AV1, fullHw, apiLevel = 34)
        assertEquals(
            listOf(
                VideoCodecOption.AV1 to "c2.qti.av1.encoder",
                VideoCodecOption.HEVC to "c2.qti.hevc.encoder",
                VideoCodecOption.H264 to "c2.qti.avc.encoder"
            ),
            fullChain.map { it.codec to it.preferredCodecName }
        )

        val noHevc = fullHw.filterNot { it.mimeType == "video/hevc" }
        val skipHevcChain = CodecSelectionPolicy.buildRuntimeFallbackChain(VideoCodecOption.AV1, noHevc, apiLevel = 34)
        assertEquals(
            listOf(
                VideoCodecOption.AV1 to "c2.qti.av1.encoder",
                VideoCodecOption.H264 to "c2.qti.avc.encoder"
            ),
            skipHevcChain.map { it.codec to it.preferredCodecName }
        )

        val api33Chain = CodecSelectionPolicy.buildRuntimeFallbackChain(VideoCodecOption.AV1, fullHw, apiLevel = 33)
        assertEquals(
            listOf(
                VideoCodecOption.HEVC to "c2.qti.hevc.encoder",
                VideoCodecOption.H264 to "c2.qti.avc.encoder"
            ),
            api33Chain.map { it.codec to it.preferredCodecName }
        )
    }

    @Test
    fun `profile resolver enforces 64px superblock alignment and clamps to supported bounds`() {
        val widthBounds = IntBounds(320, 1280)
        val heightBounds = IntBounds(320, 1920)

        assertEquals(1280, VideoEncoderProfileResolver.clampAlignedDimension(1312, widthBounds, alignment = 64))
        assertEquals(320, VideoEncoderProfileResolver.clampAlignedDimension(100, widthBounds, alignment = 64))

        val specPhaseC = VideoEncoderProfileResolver.resolve(
            requestedWidth = 2160,
            requestedHeight = 3840,
            requestedFps = 120,
            widthAlignment = 64,
            heightAlignment = 64,
            supportedWidths = widthBounds,
            supportedHeights = heightBounds
        ) { _, _, _ -> false }

        assertTrue(specPhaseC.width in 320..1280)
        assertTrue(specPhaseC.height in 320..1920)
        assertEquals(0, specPhaseC.width % 64)
        assertEquals(0, specPhaseC.height % 64)
        assertEquals(30, specPhaseC.frameRate)
        assertTrue(specPhaseC.downgraded)
    }

    @Test
    fun `bitrate advisor applies AV1 0_62 efficiency factor below HEVC and H264`() {
        assertEquals(0.62, VideoCodecOption.AV1.efficiencyFactor, 0.0001)
        val av1Bps = BitrateAdvisor.computeAutoBitrateBps(1080, 2400, ResolutionOption.P1080, 60, VideoCodecOption.AV1)
        val hevcBps = BitrateAdvisor.computeAutoBitrateBps(1080, 2400, ResolutionOption.P1080, 60, VideoCodecOption.HEVC)
        val h264Bps = BitrateAdvisor.computeAutoBitrateBps(1080, 2400, ResolutionOption.P1080, 60, VideoCodecOption.H264)
        assertTrue(av1Bps < hevcBps)
        assertTrue(hevcBps < h264Bps)
    }

    @Test
    fun `needsRecordAudioPermission matrix covers internal audio and microphone`() {
        assertFalse(AudioSourceOption.NONE.needsRecordAudioPermission)
        assertTrue(AudioSourceOption.MICROPHONE.needsRecordAudioPermission)
        assertTrue(AudioSourceOption.INTERNAL.needsRecordAudioPermission)
        assertTrue(AudioSourceOption.INTERNAL_AND_MIC.needsRecordAudioPermission)
    }

    @Test
    fun `pause tracker settles duration on direct stop to prevent PTS jump and softClip limits peaks`() {
        val tracker = PauseTimestampTracker()
        assertTrue(tracker.onPause(nowNs = 1_000_000_000L))
        assertFalse(tracker.onPause(nowNs = 2_000_000_000L))
        assertTrue(tracker.isPaused)

        val wasPaused = tracker.settleOnStop(nowNs = 6_000_000_000L)
        assertTrue(wasPaused)
        assertFalse(tracker.isPaused)
        assertEquals(5_000_000L, tracker.accumulatedPausedUs)

        // Settling again is idempotent and does not inflate totalPausedUs.
        assertFalse(tracker.settleOnStop(nowNs = 10_000_000_000L))
        assertEquals(5_000_000L, tracker.accumulatedPausedUs)

        // Soft clipper stays linear below knee and compresses peaks smoothly without wrapping.
        assertEquals(0.toShort(), softClipSample(0))
        assertEquals(12_000.toShort(), softClipSample(12_000))
        assertEquals((-12_000).toShort(), softClipSample(-12_000))
        val loud = softClipSample(45_000).toInt()
        val veryLoud = softClipSample(65_000).toInt()
        assertTrue(loud in 24_577..32_767)
        assertTrue(veryLoud in loud..32_767)
        assertTrue(softClipSample(-65_000).toInt() in -32_767..-24_577)
    }

    @Test
    fun `unsaved recordings list sorts newest first filters invalid files and deletes safely`() {
        val unsavedDir = tempFolder.newFolder("unsaved_recordings")
        val outsideDir = tempFolder.newFolder("outside")

        val older = File(unsavedDir, "failed_rec_old.mp4").apply {
            writeBytes(ByteArray(128))
            setLastModified(1_000L)
        }
        val newer = File(unsavedDir, "failed_rec_new.mp4").apply {
            writeBytes(ByteArray(256))
            setLastModified(5_000L)
        }
        File(unsavedDir, "failed_rec_empty.mp4").apply { writeBytes(ByteArray(0)) }
        File(unsavedDir, "notes.txt").apply { writeText("ignore") }
        val outside = File(outsideDir, "outside.mp4").apply { writeBytes(ByteArray(64)) }

        val items = RecordingStorageHelper.listUnsavedRecordings(unsavedDir)
        assertEquals(listOf("failed_rec_new.mp4", "failed_rec_old.mp4"), items.map { it.name })
        assertNull(items.find { it.name == "failed_rec_empty.mp4" })

        assertFalse(RecordingStorageHelper.deleteUnsavedRecording(outside, unsavedDir))
        assertTrue(outside.exists())

        assertTrue(RecordingStorageHelper.deleteUnsavedRecording(older, unsavedDir))
        assertFalse(older.exists())
        assertTrue(newer.exists())
    }

    @Test
    fun `sanitizePersistedCodec heals unsupported AV1 and HEVC to best hardware fallback`() {
        val h264Only = listOf(
            EncoderCandidate("c2.qti.avc.encoder", "video/avc", true, false, false, true),
            EncoderCandidate("c2.android.av1.encoder", "video/av01", false, true, false, true)
        )
        assertEquals(
            VideoCodecOption.H264,
            CodecSelectionPolicy.sanitizePersistedCodec(VideoCodecOption.AV1, h264Only, apiLevel = 35)
        )
        assertEquals(
            VideoCodecOption.H264,
            CodecSelectionPolicy.sanitizePersistedCodec(VideoCodecOption.HEVC, h264Only, apiLevel = 35)
        )
        assertEquals(
            VideoCodecOption.H264,
            CodecSelectionPolicy.sanitizePersistedCodec(VideoCodecOption.H264, h264Only, apiLevel = 35)
        )

        val h264AndHevc = h264Only + EncoderCandidate("c2.qti.hevc.encoder", "video/hevc", true, false, false, true)
        assertEquals(
            VideoCodecOption.HEVC,
            CodecSelectionPolicy.sanitizePersistedCodec(VideoCodecOption.AV1, h264AndHevc, apiLevel = 35)
        )
        assertEquals(
            VideoCodecOption.HEVC,
            CodecSelectionPolicy.sanitizePersistedCodec(VideoCodecOption.HEVC, h264AndHevc, apiLevel = 35)
        )
    }
}
