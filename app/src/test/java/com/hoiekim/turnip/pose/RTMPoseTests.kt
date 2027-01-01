package com.hoiekim.turnip.pose

import com.hoiekim.turnip.contribution.SourceRegistrationRequest
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.foundation.CGRect
import com.hoiekim.turnip.foundation.CGSize
import com.hoiekim.turnip.modelupdates.ModelUpdateManifest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RTMPoseTests {
    @Test
    fun rtmDetDecodeFiltersSuppressesCapsAndUnletterboxes() {
        val boxes = listOf(
            10f, 20f, 110f, 220f,
            12f, 22f, 110f, 220f,
            200f, 10f, 260f, 110f,
            0f, 0f, 50f, 50f,
        )
        val scores = listOf(0.8f, 0.7f, 0.3f, 0.29f)
        val kept = RTMDetDecoder.decode(
            boxes = boxes,
            scores = scores,
            letterboxRatio = 0.5,
            scoreThreshold = 0.3f,
            iouThreshold = 0.6f,
            maxPeople = 6,
        )

        assertEquals(2, kept.size)
        assertEquals(0.8f, kept[0].score, 1e-6f)
        assertEquals(20.0, kept[0].box.minX, 1e-4)
        assertEquals(40.0, kept[0].box.minY, 1e-4)
        assertEquals(200.0, kept[0].box.width, 1e-4)
        assertEquals(400.0, kept[0].box.height, 1e-4)
        assertEquals(0.3f, kept[1].score, 1e-6f)

        val capped = RTMDetDecoder.decode(
            boxes = boxes,
            scores = scores,
            letterboxRatio = 0.5,
            scoreThreshold = 0.3f,
            iouThreshold = 0.6f,
            maxPeople = 1,
        )
        assertEquals(1, capped.size)
        assertEquals(0.8f, capped[0].score, 1e-6f)
    }

    @Test
    fun rtmDetDecodeSuppressesNestedSubBoxesButKeepsOccludedBystander() {
        // #0: full-body athlete [0, 0, 100, 200] (area 20,000, score 0.85)
        // #1: shifted partial overlap [33, 0, 133, 200] (IoU = 0.504 > 0.45, containment = 0.67 <= 0.75) -> suppressed
        // #2: nested leg sub-box [10, 120, 90, 200] (area 6,400, IoU = 0.32 <= 0.45, containment = 1.0 > 0.75)
        //     -> suppressed as a sub-box of the same person
        // #3: tiny occluded background bystander [40, 100, 55, 130] (area 450, containment = 1.0, IoU = 0.0225 <= 0.15)
        //     -> kept because the IoU floor protects small background people
        val boxes = listOf(
            0f, 0f, 100f, 200f,
            33f, 0f, 133f, 200f,
            10f, 120f, 90f, 200f,
            40f, 100f, 55f, 130f,
        )
        val scores = listOf(0.85f, 0.50f, 0.35f, 0.32f)
        val kept = RTMDetDecoder.decode(boxes = boxes, scores = scores, letterboxRatio = 1.0)

        assertEquals(2, kept.size)
        assertEquals(0.85f, kept[0].score, 1e-6f)
        assertEquals(0.32f, kept[1].score, 1e-6f)
    }

    @Test
    fun simCCBoxToCenterScaleAndDecodeRoundTrip() {
        val box = CGRect(CGPoint(100.0, 200.0), CGSize(80.0, 160.0))
        val geometry = SimCCDecoder.boxToCenterScale(box)
        assertEquals(140.0, geometry.center.x, 1e-4)
        assertEquals(280.0, geometry.center.y, 1e-4)
        assertEquals(200.0, geometry.scale.height, 1e-4)
        assertEquals(150.0, geometry.scale.width, 1e-4)

        val centerFrame = SimCCDecoder.inputToFrame(CGPoint(96.0, 128.0), geometry)
        assertEquals(140.0, centerFrame.x, 1e-4)
        assertEquals(280.0, centerFrame.y, 1e-4)

        val simccX = MutableList(SimCCDecoder.keypointCount * SimCCDecoder.simccXBins) { 0f }
        val simccY = MutableList(SimCCDecoder.keypointCount * SimCCDecoder.simccYBins) { 0f }
        simccX[192] = 4.0f
        simccY[256] = 6.0f

        val calibration = PoseScoreCalibration(
            engine = "rtmpose-t",
            joints = mapOf("nose" to PoseScoreCalibration.Curve(listOf(0f, 5f, 10f), listOf(0f, 0.8f, 1.0f))),
        )
        val keypoints = SimCCDecoder.decode(
            simccX = simccX,
            simccY = simccY,
            geometry = geometry,
            frameSize = CGSize(280.0, 560.0),
            calibration = calibration,
        )

        assertEquals(17, keypoints.size)
        assertEquals("nose", keypoints[0].name)
        assertEquals(0.5f, keypoints[0].x, 1e-4f)
        assertEquals(0.5f, keypoints[0].y, 1e-4f)
        assertEquals(0.8f, keypoints[0].confidence, 1e-4f)
    }

    @Test
    fun poseScoreCalibrationInterpolatesClampsAndDecodesJson() {
        val json = """
            {
              "schema_version": 1,
              "engine": "rtmpose-t",
              "joints": {
                "nose": { "x": [0.0, 2.0, 6.0], "y": [0.1, 0.5, 0.9] }
              }
            }
        """.trimIndent().encodeToByteArray()
        val cal = PoseScoreCalibration.fromJson(json)
        assertEquals(0.1f, cal.calibrate(-1.0f, "nose"), 1e-6f)
        assertEquals(0.3f, cal.calibrate(1.0f, "nose"), 1e-6f)
        assertEquals(0.7f, cal.calibrate(4.0f, "nose"), 1e-6f)
        assertEquals(0.9f, cal.calibrate(9.0f, "nose"), 1e-6f)
        assertEquals(0.42f, cal.calibrate(0.42f, "left_ankle"), 1e-6f)
    }

    @Test
    fun poseEngineLoaderAndRtmPoseShapeValidation() {
        assertEquals(RTMPoseModel.engineIdentifier, PoseEngineLoader.resolveEngineIdentifier(emptyMap()))
        assertEquals(
            RTMPoseModel.engineIdentifier,
            PoseEngineLoader.resolveEngineIdentifier(mapOf("TURNIP_POSE_ENGINE" to "rtmpose-t")),
        )
        assertEquals(
            MoveNetMultiPoseModel.engineIdentifier,
            PoseEngineLoader.resolveEngineIdentifier(mapOf("TURNIP_POSE_ENGINE" to "movenet")),
        )
        assertEquals(
            MoveNetMultiPoseModel.engineIdentifier,
            PoseEngineLoader.resolveEngineIdentifier(
                mapOf("TURNIP_POSE_ENGINE" to MoveNetMultiPoseModel.engineIdentifier),
            ),
        )

        RTMPoseModel.validateShape(
            listOf(1, 320, 320, 3),
            expected = RTMDetDecoder.expectedInputShape,
            modelName = RTMPoseModel.detectorAssetPath,
            tensorName = "input",
        )
        assertThrows(PoseError.InferenceFailed::class.java) {
            RTMPoseModel.validateShape(
                listOf(1, 640, 640, 3),
                expected = RTMDetDecoder.expectedInputShape,
                modelName = RTMPoseModel.detectorAssetPath,
                tensorName = "input",
            )
        }
    }

    @Test
    fun sourceRegistrationEncodesPoseEngineAndManifestGatesOnPoseEngine() {
        val req = SourceRegistrationRequest(
            videoID = "a".repeat(64),
            sourceKey = "key",
            frameCount = 30,
            sampleRate = 10.0,
            poseEngine = RTMPoseModel.engineIdentifier,
        )
        assertEquals("rtmpose-t-256x192", req.json()["pose_engine"]?.jsonPrimitive?.content)

        val sha = "a".repeat(64)
        val legacyManifest = ModelUpdateManifest(
            """{"version":"trick-v1.0","url":"https://example.test/model.zip","sha256":"$sha"}""".encodeToByteArray(),
        )
        assertTrue(legacyManifest.admitsPoseEngine(MoveNetMultiPoseModel.engineIdentifier))
        assertTrue(legacyManifest.admitsPoseEngine(RTMPoseModel.engineIdentifier))

        val gatedManifest = ModelUpdateManifest(
            """{"version":"trick-v1.1","url":"https://example.test/model.zip","sha256":"$sha","input_desc":{"pose_engine":["movenet-mp-lightning-384"]}}"""
                .encodeToByteArray(),
        )
        assertTrue(gatedManifest.admitsPoseEngine(MoveNetMultiPoseModel.engineIdentifier))
        assertFalse(gatedManifest.admitsPoseEngine(RTMPoseModel.engineIdentifier))
    }
}
