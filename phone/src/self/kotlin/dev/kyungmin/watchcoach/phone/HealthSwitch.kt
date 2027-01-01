package dev.kyungmin.watchcoach.phone

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kyungmin.watchcoach.phone.ui.*

internal val healthPermissions = arrayOf(
    "android.permission.health.WRITE_EXERCISE",
    "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
    "android.permission.health.WRITE_HEART_RATE",
)

@Composable
internal fun HealthSwitch() {
    if (Build.VERSION.SDK_INT < 34) return
    val app = LocalContext.current.applicationContext
    val queue = remember { HealthQueue(app) }
    var enabled by remember { mutableStateOf(queue.enabled()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) enabled = queue.enabled()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        enabled = healthPermissions.all { grants[it] == true } && queue.enable(System.currentTimeMillis())
        if (!enabled) queue.disable()
        if (enabled) HealthExport.retry(app)
    }
    val label = stringResource(R.string.settings_health_connect)
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth().kOutlinedCard(KShape.Panel, KColors.Outline).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = KColors.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        SquareSwitch(enabled, label) { on ->
            if (on) runCatching { request.launch(healthPermissions) }
            else {
                queue.disable()
                enabled = false
            }
        }
    }
}

class HealthPrivacyActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                StoreDocument(R.string.store_privacy, ::finish)
            }
        }
    }
}
