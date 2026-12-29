package dev.kyungmin.watchcoach.core

/** Two consecutive shallow vertical cycles are characteristic of walking. Use the same
 * integrated speed proxy as the press detector, not a physical distance in metres.
 */
internal class LungeTravel {
    companion object {
        const val ID = "vertical-press-return-family-v6"
        val exercises = setOf("reverse_lunge", "lateral_lunge", "curtsy_lunge",
            "walking_lunge_dumbbell", "walking_lunge_barbell")
    }

    private var shallow = false

    fun reset() {
        shallow = false
    }

    fun accepts(travel: Double): Boolean {
        val previous = shallow
        shallow = travel < .35
        return !previous || !shallow
    }
}
