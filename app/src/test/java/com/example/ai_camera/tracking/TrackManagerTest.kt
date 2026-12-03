package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.DetectedObject
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.TargetOrigin
import org.junit.Assert.*
import org.junit.Test

class TrackManagerTest {
    private fun target(x: Float = .4f, appearance: List<Float>? = listOf(1f, 0f, 0f, 0f),
                       modelId: String? = "encoder-v1") = DetectedObject("cup", .85f,
        NormalizedBox(x - .1f, .3f, x + .1f, .5f), appearance, modelId)

    @Test fun appearanceRecoversOriginalIdentityAfterOcclusionAndRejectsSameClassDistractor() {
        val manager = TrackManager()
        val original = target()
        manager.select(original, 100L)
        val id = manager.trackId
        manager.missing("occlusion")
        val distractor = target(.43f, listOf(0f, 1f, 0f, 0f))
        val returned = target(.45f, listOf(.995f, .05f, 0f, 0f))
        val matched = manager.match(original, listOf(distractor, returned), 2100L, TargetOrigin.USER_OBJECT)
        assertEquals(returned, matched)
        manager.observe(matched!!, 2100, manager.confidence)
        assertEquals(id, manager.trackId)
        assertNull(manager.uncertainty)
    }

    @Test fun croppedAtEdgeCanRecoverFullObjectWithItsOwnAppearance() {
        val manager = TrackManager()
        val full = target().copy(label = "apple", box = NormalizedBox(.14f, .26f, .89f, .80f))
        val clipped = full.copy(box = NormalizedBox(0f, .24f, .192f, .824f))
        manager.select(full, 100)
        val id = manager.trackId
        manager.observe(clipped, 200, .9f)
        manager.missing("flow_uncertain", 240)
        val other = full.copy(appearance = listOf(0f, 1f, 0f, 0f))
        val returned = manager.match(clipped, listOf(other, full), 1700, TargetOrigin.USER_OBJECT)
        assertEquals(full, returned)
        manager.observe(returned!!, 1700, manager.confidence)
        assertEquals(id, manager.trackId)
    }

    @Test fun edgeRecoveryStillRejectsAmbiguousOrUnverifiedReturnsAndInconsistentSize() {
        val full = target().copy(label = "apple", box = NormalizedBox(.14f, .26f, .89f, .80f))
        val clipped = full.copy(box = NormalizedBox(0f, .24f, .192f, .824f))
        fun match(candidates: List<DetectedObject>, previous: DetectedObject = clipped, rebase: Boolean = false): DetectedObject? {
            val manager = TrackManager()
            manager.select(full, 100)
            manager.observe(previous, 200, .9f)
            if (rebase) manager.rebase(previous, 230)
            manager.missing("flow_uncertain", 240)
            return manager.match(previous, candidates, 1800, TargetOrigin.USER_OBJECT)
        }
        val lookalike = full.copy(box = NormalizedBox(.08f, .24f, .83f, .78f))
        assertNull(match(listOf(full, lookalike)))
        assertNull(match(listOf(full.copy(appearance = listOf(0f, 1f, 0f, 0f)))))
        assertNull(match(listOf(full.copy(appearance = null))))
        assertNull(match(listOf(full.copy(label = "orange"))))
        assertNull(match(listOf(full.copy(box = NormalizedBox(.14f, .1f, .89f, .92f)))))
        assertNull(match(listOf(full), previous = clipped.copy(box = NormalizedBox(.1f, .24f, .292f, .824f))))
        assertNull(match(listOf(full), rebase = true))
    }

    @Test fun overlapCannotOverrideAContradictoryEmbedding() {
        val manager = TrackManager()
        val original = target()
        manager.select(original, 100)
        val impostor = target(appearance = listOf(0f, 1f, 0f, 0f))
        assertNull(manager.match(original, listOf(impostor), 200, TargetOrigin.USER_OBJECT))
    }

    @Test fun geometryWithoutAppearanceDoesNotReidentifyASelectedObjectAfterAnInterruption() {
        val manager = TrackManager()
        val original = target(appearance = null, modelId = null)
        manager.select(original, 100)
        assertEquals(original, manager.match(original, listOf(original), 200, TargetOrigin.USER_OBJECT))
        manager.missing("ambiguous")
        assertNull(manager.match(original, listOf(original), 300, TargetOrigin.USER_OBJECT))
    }

    @Test fun identicalAppearanceCandidatesRemainAmbiguousInsteadOfSwitchingByConfidence() {
        val manager = TrackManager()
        val original = target()
        manager.select(original, 100)
        manager.missing("occlusion")
        assertNull(manager.match(original, listOf(target(.39f), target(.41f).copy(score = .99f)),
            400, TargetOrigin.USER_OBJECT))
        assertEquals("detector_identity_conflict", manager.uncertainty)
        assertFalse(manager.canAcceptFlow)
    }

    @Test fun incompatibleEncoderAndInvalidFeatureCannotRecoverAnIdentity() {
        val manager = TrackManager()
        val original = target()
        manager.select(original, 100)
        manager.missing("occlusion")
        assertNull(manager.match(original, listOf(target(modelId = "different-normalization")),
            400, TargetOrigin.USER_OBJECT))
        assertNull(manager.match(original, listOf(target(appearance = listOf(Float.NaN, 0f, 0f, 1f))),
            500, TargetOrigin.USER_OBJECT))
        assertNull(manager.match(original, listOf(target(appearance = listOf(0f, 0f, 0f, 0f))),
            600, TargetOrigin.USER_OBJECT))
    }

    @Test fun motionIsASpatialGateAndCannotTeleportTheIdentity() {
        val manager = TrackManager()
        val original = target(.15f)
        manager.select(original, 100)
        manager.missing("occlusion")
        assertNull(manager.match(original, listOf(target(.85f)), 400, TargetOrigin.USER_OBJECT))
    }

    @Test fun explicitRevocationAndExpiredRecoveryWindowRequireReselection() {
        val manager = TrackManager()
        val original = target()
        manager.select(original, 100)
        manager.missing("occlusion")
        assertNull(manager.match(original, listOf(original), 10_101L, TargetOrigin.USER_OBJECT))
        manager.select(original, 20_000L)
        manager.revoke()
        assertFalse(manager.canRecoverIdentity)
        assertNull(manager.match(original, listOf(original), 20_100L, TargetOrigin.USER_OBJECT))
    }

    @Test fun delayedIdentityEnrichmentUsesSourcePositionAndNeverChangesTrackId() {
        val manager = TrackManager()
        val original = target(appearance = null, modelId = null)
        manager.select(original, 100)
        val id = manager.trackId
        manager.observe(target(.42f, null, null), 200, .9f)
        assertTrue(manager.observeIdentity(listOf(target()), 100))
        assertEquals(id, manager.trackId)
        manager.missing("occlusion")
        assertEquals(target(.45f), manager.match(original, listOf(target(.45f)), 400, TargetOrigin.USER_OBJECT))
    }

    @Test fun delayedAppearanceCannotAttachAfterAmbiguityOrToADistantHistoryFrame() {
        val manager = TrackManager()
        val original = target(appearance = null, modelId = null)
        manager.select(original, 100)
        assertFalse(manager.observeIdentity(listOf(target()), 1000))
        manager.missing("occlusion")
        assertFalse(manager.observeIdentity(listOf(target()), 100))
    }
    @Test fun delayedPreOcclusionGeometryCannotReopenAnUnencodedManualIdentity() {
        val manager = TrackManager()
        val original = target(appearance = null, modelId = null)
        manager.select(original, 100)
        manager.missing("occlusion", 200)
        assertFalse(manager.confirmDelayed(listOf(original), 100, TargetOrigin.USER_OBJECT))
        assertNull(manager.match(original, listOf(original), 300, TargetOrigin.USER_OBJECT))
    }

    @Test fun lateSelectedRegionAnchorIsRememberedWithoutPretendingToRecoverItsCurrentPosition() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original.copy(appearance = null, appearanceModelId = null), 100)
        val id = manager.trackId
        manager.missing("flow_uncertain", 200)
        assertNull(manager.observeRegionAppearance(listOf(original), 100, original, false))
        assertTrue(manager.canRecoverIdentity)
        assertTrue(manager.needsRegionRecovery)
        assertEquals(id, manager.trackId)
        assertNull(manager.observeRegionAppearance(listOf(original), 400, original, true))
        // Many low-quality LK callbacks may occur between the two RGB encoder frames.
        manager.missing("flow_uncertain", 450)
        manager.missing("flow_uncertain", 600)
        assertEquals(original, manager.observeRegionAppearance(listOf(original), 800, original, true))
        assertEquals(id, manager.trackId)
    }

    @Test fun regionRecoveryClustersAdjacentWindowsAndRequiresTwoDistinctConsistentFrames() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        val id = manager.trackId
        manager.missing("occlusion", 200)
        val probes = TargetMemory.regionSearchWindows(original.box).map { original.copy(box = it) }
        assertNull(manager.observeRegionAppearance(probes, 400, original, true))
        assertEquals("region_confirming_identity", manager.uncertainty)
        assertNull(manager.observeRegionAppearance(probes, 400, original, true))
        assertEquals(original, manager.observeRegionAppearance(probes, 800, original, true))
        assertEquals(id, manager.trackId)
    }

    @Test fun separatedSimilarRegionsNeverRecoverByDetectorConfidenceOrWindowOrder() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        manager.missing("occlusion", 200)
        val other = target(.72f).copy(label = original.label, score = .99f)
        assertNull(manager.observeRegionAppearance(listOf(original, other), 1200, original, true))
        assertEquals("region_ambiguous_candidates", manager.uncertainty)
        assertNull(manager.observeRegionAppearance(listOf(other, original), 1600, original, true))
        assertTrue(manager.needsRegionRecovery)
    }

    @Test fun regionAppearanceCannotAttachToAnUnobservedFutureFrameOrReplaceWithWrongModel() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original.copy(appearance = null, appearanceModelId = null), 100)
        assertNull(manager.observeRegionAppearance(listOf(original), 1000, original, false))
        assertFalse(manager.canRecoverIdentity)
        assertNull(manager.observeRegionAppearance(listOf(original), 100, original, false))
        assertTrue(manager.canRecoverIdentity)
        manager.observe(original.copy(appearance = null, appearanceModelId = null), 300, .9f)
        assertNull(manager.observeRegionAppearance(listOf(original.copy(appearanceModelId = "another-model")), 300, original, false))
        assertTrue(manager.canAcceptFlow)
        assertNull(manager.observeRegionAppearance(listOf(original.copy(appearance = listOf(0f, 1f, 0f, 0f))), 300, original, false))
        assertFalse(manager.canAcceptFlow)
        assertEquals("region_identity_conflict", manager.uncertainty)
    }

    @Test fun regionRecoverySearchDoesNotLearnItsOwnUnverifiedView() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        manager.missing("occlusion", 200)
        val angle = original.copy(appearance = listOf(.94f, .34f, 0f, 0f))
        manager.observeRegionAppearance(listOf(angle), 600, original, true)
        assertEquals(angle, manager.observeRegionAppearance(listOf(angle), 1000, original, true))
        assertEquals(1, manager.memoryViewCount)
    }

    @Test fun twoDelayedPreInterruptionRegionRoisCannotReopenTheSelection() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        manager.observe(original.copy(appearance = null, appearanceModelId = null), 200, .95f)
        manager.missing("flow_uncertain", 300)
        assertNull(manager.observeRegionAppearance(listOf(original), 200, original, true))
        assertNull(manager.observeRegionAppearance(listOf(original), 250, original, true))
        assertEquals("region_source_pre_interruption", manager.uncertainty)
        assertTrue(manager.needsRegionRecovery)
        assertNull(manager.observeRegionAppearance(listOf(original), 400, original, true))
        assertEquals(original, manager.observeRegionAppearance(listOf(original), 800, original, true))
    }

    @Test fun continuousWeakFlowDoesNotAdvanceRecoveryBoundaryAheadOfSlowNeuralFrames() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        manager.missing("flow_uncertain", 300)
        manager.missing("flow_uncertain", 500)
        assertNull(manager.observeRegionAppearance(listOf(original), 400, original, true))
        manager.missing("flow_uncertain", 700)
        manager.missing("flow_uncertain", 900)
        assertEquals(original, manager.observeRegionAppearance(listOf(original), 800, original, true))
        assertFalse(manager.needsRegionRecovery)
    }

    @Test fun aNewContradictoryModelObservationMovesTheRegionRecoveryBoundary() {
        val manager = TrackManager()
        val original = target().copy(label = "关注区域")
        manager.select(original, 100)
        manager.observe(original.copy(appearance = null, appearanceModelId = null), 300, .95f)
        val impostor = original.copy(appearance = listOf(0f, 1f, 0f, 0f))
        assertNull(manager.observeRegionAppearance(listOf(impostor), 300, original, false))
        assertFalse(manager.canAcceptFlow)
        assertNull(manager.observeRegionAppearance(listOf(original), 200, original, true))
        assertEquals("region_source_pre_interruption", manager.uncertainty)
        assertNull(manager.observeRegionAppearance(listOf(original), 400, original, true))
        assertEquals(original, manager.observeRegionAppearance(listOf(original), 800, original, true))
    }

}
