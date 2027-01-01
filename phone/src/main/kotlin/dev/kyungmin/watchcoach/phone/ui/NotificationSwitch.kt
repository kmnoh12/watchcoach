package dev.kyungmin.watchcoach.phone.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kyungmin.watchcoach.phone.PhoneWorkoutService
import dev.kyungmin.watchcoach.phone.R

/** What the phone really shows: both the app's notifications and the workout channel have to be on. */
internal fun notificationsOn(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(PhoneWorkoutService.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE

private fun openNotificationSettings(context: Context) {
    val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    runCatching { context.startActivity(page) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
    }
}

/**
 * Shows the phone's own state and never a second one of ours. An app cannot switch its notifications off itself (the workout
 * service needs one), so a tap opens the phone's page; after a single refusal the system prompt can still turn them on.
 */
@Composable
internal fun NotificationSwitch() {
    val context = LocalContext.current
    val activity = remember(context) { generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull() }
    var on by remember { mutableStateOf(notificationsOn(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) on = notificationsOn(context) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val prompt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { on = notificationsOn(context) }
    val label = stringResource(R.string.settings_notifications)
    Row(
        Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordText(label, color = KColors.White, fontSize = 16.sp, style = hyphenatedStyle(), modifier = Modifier.weight(1f).padding(end = 12.dp))
        SquareSwitch(on, label) { want ->
            val canPrompt = want && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
            if (canPrompt) runCatching { prompt.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { openNotificationSettings(context) }
            else openNotificationSettings(context)
        }
    }
}
