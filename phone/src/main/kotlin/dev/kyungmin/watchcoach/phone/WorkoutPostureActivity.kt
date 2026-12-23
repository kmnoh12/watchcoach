package dev.kyungmin.watchcoach.phone

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.kyungmin.watchcoach.phone.ui.WorkoutPostureScreen

/** Settings screen for the per-exercise start posture answers. */
class WorkoutPostureActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = WorkoutWearingStore(applicationContext)
        var answers by mutableStateOf(store.preparationAnswers().getOrDefault(emptyMap()))
        setContent {
            WorkoutPostureScreen(answers, ::finish) { id, value ->
                store.savePreparationAnswer(id, value)
                    .onSuccess { answers = it }
                    .onFailure { Toast.makeText(this, getString(R.string.posture_save_failed), Toast.LENGTH_LONG).show() }
            }
        }
    }
}
