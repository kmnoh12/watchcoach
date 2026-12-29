package dev.kyungmin.watchcoach.core

/** Two consecutive shallow vertical cycles are characteristic of walking. Use the same
 * integrated speed proxy as the press detector, not a physical distance in metres.
 */
internal class LungeTravel(private val recoverSlow: Boolean) {
    companion object {
        const val WALK_FILTER = "vertical-press-return-family-v6"
        const val ID = "vertical-press-return-family-v7"
        val exercises = setOf("reverse_lunge", "lateral_lunge", "curtsy_lunge",
            "walking_lunge_dumbbell", "walking_lunge_barbell")
    }

    private var shallow = false
    var slowStroke = false
        private set

    fun reset() {
        shallow = false
        slowStroke = false
    }

    // The same travel takes less braking impulse at a lower speed. A slow return
    // split by a hold can have a shorter measured cycle than the preceding one.
    fun brakingFloor(floor: Double, cycleNs: Long): Double {
        if (!recoverSlow) return floor
        val referenceNs = if (slowStroke) 2_200_000_000L else 2_500_000_000L
        return floor * minOf(1.0, referenceNs.toDouble() / cycleNs)
    }

    fun accepts(travel: Double, cycleNs: Long, gentleBrake: Boolean): Boolean {
        val previous = shallow
        val slowReturn = recoverSlow && (cycleNs >= 3_000_000_000L || slowStroke && gentleBrake)
        shallow = travel < .35 && !slowReturn
        if (previous && shallow) return false
        slowStroke = recoverSlow && (gentleBrake || slowStroke && cycleNs > 3_000_000_000L)
        return true
    }
}
