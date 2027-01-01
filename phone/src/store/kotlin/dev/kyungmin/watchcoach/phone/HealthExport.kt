package dev.kyungmin.watchcoach.phone

import android.content.Context
import androidx.compose.runtime.Composable

internal object HealthExport {
    fun changed(context: Context, id: String, finishedAt: Long? = null, deleted: Boolean = false) = Unit
    fun retry(context: Context) = Unit
}

@Composable
internal fun HealthSwitch() = Unit
