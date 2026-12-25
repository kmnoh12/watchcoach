package dev.kyungmin.watchcoach.phone

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import dev.kyungmin.watchcoach.phone.ui.FoldState
import dev.kyungmin.watchcoach.phone.ui.Hinge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A hinge angle that wavers between open and half open must hold this long before the layout follows. */
internal const val POSTURE_SETTLE_MS = 600L

internal suspend fun followFold(activity: ComponentActivity) = activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
    settleHinges(
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { info ->
            info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()?.toHinge()
        },
    )
}

/** A new or vanished hinge (fold, unfold, another window) applies at once; only a change of angle waits. */
internal suspend fun settleHinges(hinges: Flow<Hinge?>) = hinges.distinctUntilChanged().collectLatest { next ->
    val now = FoldState.hinge
    if (now != null && next != null && now.halfOpen != next.halfOpen && now.vertical == next.vertical) {
        delay(POSTURE_SETTLE_MS)
    }
    FoldState.hinge = next
}

private fun FoldingFeature.toHinge(): Hinge {
    val vertical = orientation == FoldingFeature.Orientation.VERTICAL
    return Hinge(
        vertical = vertical,
        halfOpen = state == FoldingFeature.State.HALF_OPENED,
        start = if (vertical) bounds.left else bounds.top,
        end = if (vertical) bounds.right else bounds.bottom,
    )
}
