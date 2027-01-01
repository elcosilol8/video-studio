package com.rotalex.videostudio.core.engine.character2

/**
 * Standard pose library: the missing half of the behaviour contract.
 *
 * [StandardBehaviors] states reference pose ids (`pose_talk`, ...) and
 * gesture ids (`gesture_nod`, ...), but nothing resolved those ids to
 * actual slot transforms, so a director frame could not be drawn. This
 * library resolves every id [StandardBehaviors] can emit to a
 * [CharacterPose] over the conventional slot names below. Slot offsets are
 * in design pixels at a 900 px design height; renderers scale them by
 * designHeight/900. Unknown ids resolve to [CharacterPose] identity and
 * are reported by [unknownIds] instead of silently freezing a character.
 */
public object StandardPoses {
    public const val SLOT_HEAD: String = "head"
    public const val SLOT_TORSO: String = "torso"
    public const val SLOT_ARM_L: String = "armL"
    public const val SLOT_ARM_R: String = "armR"
    public const val SLOT_LEG_L: String = "legL"
    public const val SLOT_LEG_R: String = "legR"
    public const val SLOT_HIPS: String = "hips"

    /** Conventional slot set, back-to-front draw order. */
    public fun standardSlots(): List<CharacterSlot> =
        listOf(
            CharacterSlot(SLOT_ARM_L, drawOrder = 10),
            CharacterSlot(SLOT_LEG_L, drawOrder = 20),
            CharacterSlot(SLOT_LEG_R, drawOrder = 30),
            CharacterSlot(SLOT_HIPS, drawOrder = 40),
            CharacterSlot(SLOT_TORSO, drawOrder = 50),
            CharacterSlot(SLOT_HEAD, drawOrder = 60),
            CharacterSlot(SLOT_ARM_R, drawOrder = 70),
        )

    private fun buildPose(
        id: String,
        vararg slots: Pair<String, SlotPose>,
    ): CharacterPose = CharacterPose(id, mapOf(*slots))

    private fun slot(
        dx: Double = 0.0,
        dy: Double = 0.0,
        rotation: Double = 0.0,
        scaleX: Double = 1.0,
        scaleY: Double = 1.0,
    ): SlotPose = SlotPose(Point2(dx, dy), rotation, scaleX, scaleY)

    private val poses: Map<String, CharacterPose> =
        listOf(
            buildPose("pose_idle"),
            buildPose(
                "pose_idle_look",
                SLOT_HEAD to slot(dx = 14.0, rotation = 7.0),
                SLOT_TORSO to slot(rotation = 2.0),
            ),
            buildPose(
                "pose_talk",
                SLOT_HEAD to slot(dy = -6.0, rotation = -3.0),
                SLOT_ARM_R to slot(dx = 26.0, dy = -34.0, rotation = -38.0),
                SLOT_ARM_L to slot(dx = -10.0, dy = -12.0, rotation = 14.0),
                SLOT_TORSO to slot(rotation = -2.0),
            ),
            buildPose(
                "pose_talk_excited",
                SLOT_HEAD to slot(dy = -14.0, rotation = 4.0),
                SLOT_ARM_R to slot(dx = 44.0, dy = -86.0, rotation = -72.0),
                SLOT_ARM_L to slot(dx = -44.0, dy = -80.0, rotation = 66.0),
                SLOT_TORSO to slot(dy = -8.0, scaleY = 1.03),
            ),
            buildPose(
                "pose_listen",
                SLOT_HEAD to slot(dx = 10.0, rotation = 9.0),
                SLOT_ARM_L to slot(dx = 18.0, dy = -20.0, rotation = 24.0),
                SLOT_ARM_R to slot(dx = -18.0, dy = -20.0, rotation = -24.0),
            ),
            buildPose(
                "pose_think",
                SLOT_HEAD to slot(dy = 10.0, rotation = 13.0),
                SLOT_ARM_R to slot(dx = -30.0, dy = -92.0, rotation = -118.0),
                SLOT_TORSO to slot(rotation = 4.0),
            ),
            buildPose(
                "pose_react",
                SLOT_HEAD to slot(dx = -16.0, dy = -10.0, rotation = -11.0),
                SLOT_ARM_R to slot(dx = 38.0, dy = -60.0, rotation = -58.0),
                SLOT_ARM_L to slot(dx = -38.0, dy = -60.0, rotation = 58.0),
                SLOT_TORSO to slot(rotation = -5.0),
            ),
            buildPose(
                "pose_laugh",
                SLOT_HEAD to slot(dy = -16.0, rotation = -9.0),
                SLOT_TORSO to slot(dy = -6.0, rotation = 3.0, scaleY = 0.98),
                SLOT_ARM_R to slot(dx = 20.0, dy = -26.0, rotation = -30.0),
                SLOT_ARM_L to slot(dx = -20.0, dy = -26.0, rotation = 30.0),
            ),
            buildPose(
                "pose_surprise",
                SLOT_HEAD to slot(dy = -20.0, scaleX = 1.04, scaleY = 1.04),
                SLOT_ARM_R to slot(dx = 52.0, dy = -110.0, rotation = -96.0),
                SLOT_ARM_L to slot(dx = -52.0, dy = -110.0, rotation = 96.0),
                SLOT_TORSO to slot(dy = -10.0, scaleY = 1.04),
            ),
            buildPose(
                "pose_sad",
                SLOT_HEAD to slot(dy = 26.0, rotation = 6.0),
                SLOT_TORSO to slot(dy = 14.0, rotation = 5.0, scaleY = 0.96),
                SLOT_ARM_R to slot(dy = 18.0, rotation = -6.0),
                SLOT_ARM_L to slot(dy = 18.0, rotation = 6.0),
            ),
            buildPose(
                "pose_celebrate",
                SLOT_HEAD to slot(dy = -22.0, rotation = -6.0),
                SLOT_ARM_R to slot(dx = 40.0, dy = -150.0, rotation = -140.0),
                SLOT_ARM_L to slot(dx = -40.0, dy = -150.0, rotation = 140.0),
                SLOT_TORSO to slot(dy = -16.0, scaleY = 1.05),
                SLOT_LEG_R to slot(dx = 16.0, dy = -10.0, rotation = -12.0),
            ),
            buildPose(
                "pose_point",
                SLOT_HEAD to slot(dx = 12.0, rotation = -4.0),
                SLOT_ARM_R to slot(dx = 78.0, dy = -52.0, rotation = -84.0),
                SLOT_TORSO to slot(rotation = -6.0),
            ),
            buildPose(
                "pose_wave",
                SLOT_HEAD to slot(rotation = 8.0),
                SLOT_ARM_R to slot(dx = 34.0, dy = -138.0, rotation = -152.0),
                SLOT_TORSO to slot(rotation = 3.0),
            ),
            buildPose(
                "pose_work",
                SLOT_HEAD to slot(dy = 16.0, rotation = 4.0),
                SLOT_ARM_R to slot(dx = 34.0, dy = -44.0, rotation = -52.0),
                SLOT_ARM_L to slot(dx = -34.0, dy = -44.0, rotation = 52.0),
                SLOT_TORSO to slot(dy = 10.0, rotation = 3.0),
            ),
            buildPose(
                "pose_wait",
                SLOT_HEAD to slot(dx = -12.0, rotation = -8.0),
                SLOT_ARM_L to slot(dx = 22.0, dy = -16.0, rotation = 30.0),
                SLOT_LEG_R to slot(dx = 14.0, rotation = -8.0),
            ),
            buildPose(
                "pose_sleep",
                SLOT_HEAD to slot(dx = 18.0, dy = 20.0, rotation = 17.0),
                SLOT_TORSO to slot(dy = 16.0, rotation = 7.0, scaleY = 0.97),
                SLOT_ARM_R to slot(dy = 22.0),
                SLOT_ARM_L to slot(dy = 22.0),
            ),
            buildPose(
                "pose_walk",
                SLOT_HEAD to slot(dy = -4.0, rotation = -3.0),
                SLOT_ARM_R to slot(dx = -24.0, dy = -18.0, rotation = 26.0),
                SLOT_ARM_L to slot(dx = 24.0, dy = -18.0, rotation = -26.0),
                SLOT_LEG_R to slot(dx = 34.0, dy = -16.0, rotation = -24.0),
                SLOT_LEG_L to slot(dx = -34.0, dy = 6.0, rotation = 20.0),
                SLOT_TORSO to slot(rotation = -4.0),
            ),
            buildPose(
                "pose_sit",
                SLOT_HEAD to slot(dy = 6.0, rotation = 3.0),
                SLOT_HIPS to slot(dy = 34.0),
                SLOT_TORSO to slot(dy = 30.0, scaleY = 0.97),
                SLOT_LEG_R to slot(dx = 30.0, dy = 18.0, rotation = -72.0),
                SLOT_LEG_L to slot(dx = -30.0, dy = 18.0, rotation = 72.0),
                SLOT_ARM_R to slot(dx = 16.0, dy = 8.0, rotation = -16.0),
                SLOT_ARM_L to slot(dx = -16.0, dy = 8.0, rotation = 16.0),
            ),
        ).associateBy { it.id }

    private val gestures: Map<String, CharacterPose> =
        listOf(
            buildPose(
                "gesture_hand_wave",
                SLOT_ARM_R to slot(dx = 30.0, dy = -120.0, rotation = -128.0),
            ),
            buildPose(
                "gesture_nod",
                SLOT_HEAD to slot(dy = 14.0, rotation = 5.0),
            ),
            buildPose(
                "gesture_nod_small",
                SLOT_HEAD to slot(dy = 7.0, rotation = 3.0),
            ),
            buildPose(
                "gesture_open_palm",
                SLOT_ARM_R to slot(dx = 52.0, dy = -58.0, rotation = -64.0),
                SLOT_ARM_L to slot(dx = -52.0, dy = -58.0, rotation = 64.0),
            ),
            buildPose(
                "gesture_both_hands",
                SLOT_ARM_R to slot(dx = 48.0, dy = -104.0, rotation = -88.0),
                SLOT_ARM_L to slot(dx = -48.0, dy = -104.0, rotation = 88.0),
            ),
            buildPose(
                "gesture_point_up",
                SLOT_ARM_R to slot(dx = 26.0, dy = -140.0, rotation = -162.0),
                SLOT_HEAD to slot(dy = -8.0, rotation = -7.0),
            ),
            buildPose(
                "gesture_check_watch",
                SLOT_ARM_L to slot(dx = 28.0, dy = -66.0, rotation = 96.0),
                SLOT_HEAD to slot(dx = -10.0, dy = 14.0, rotation = -12.0),
            ),
            buildPose(
                "gesture_foot_tap",
                SLOT_LEG_R to slot(dx = 10.0, dy = -14.0, rotation = -18.0),
            ),
        ).associateBy { it.id }

    /** Every pose id this library resolves. */
    public fun poseIds(): Set<String> = poses.keys

    /** Every gesture id this library resolves. */
    public fun gestureIds(): Set<String> = gestures.keys

    public fun pose(poseId: String): CharacterPose? = poses[poseId]

    public fun gesture(gestureId: String): CharacterPose? = gestures[gestureId]

    /**
     * Resolved acting pose for one behaviour step: current pose blended
     * from the previous pose by the step blend factor, with a triggered
     * gesture overlaid. Unknown ids degrade to identity for that layer;
     * use [unknownIds] at setup time to catch them loudly.
     */
    public fun resolveStep(step: BehaviorStep): CharacterPose {
        val current = poses[step.state.poseId] ?: CharacterPose(step.state.poseId)
        val previous = step.previousState?.let { poses[it.poseId] }
        val blended =
            if (previous != null && step.blendFactor < 1.0) {
                previous.lerp(current, step.blendFactor)
            } else {
                current
            }
        val gesture = step.triggeredGesture?.let { gestures[it] } ?: return blended
        return blended.overlay(gesture, 1.0)
    }

    /** Ids referenced by [states] that this library cannot resolve. */
    public fun unknownIds(states: List<BehaviorState>): List<String> {
        val unknown = ArrayList<String>()
        for (state in states) {
            if (state.poseId !in poses) unknown.add(state.poseId)
            for (gestureId in state.gestureIds) {
                if (gestureId !in gestures) unknown.add(gestureId)
            }
        }
        return unknown.distinct().sorted()
    }
}
