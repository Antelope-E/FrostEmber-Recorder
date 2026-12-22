package com.antelopee.frostember

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.antelopee.frostember.service.FrostEmberRecorderService
import com.antelopee.frostember.service.RecordingPhase
import com.antelopee.frostember.service.RecordingStateHolder

class ProjectionTrampolineActivity : ComponentActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val deferredFinishRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            finish()
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            FrostEmberRecorderService.startWithProjection(
                context = this,
                resultCode = result.resultCode,
                data = data,
                needsRecordAudioPermission = RecordingStateHolder.latestNeedsRecordAudioPermission
            )
            mainHandler.postDelayed(deferredFinishRunnable, 150L)
        } else {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitionAnimations()
        if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE) {
            finish()
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            finish()
            return
        }
        runCatching {
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        }.onFailure {
            Log.e(TAG, "Failed launching screen capture intent", it)
            finish()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(deferredFinishRunnable)
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        disableTransitionAnimations()
    }

    private fun disableTransitionAnimations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val TAG = "ProjectionTrampoline"

        fun launch(context: Context) {
            val intent = Intent(context, ProjectionTrampolineActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            runCatching {
                context.startActivity(intent)
            }.onFailure {
                Log.w(TAG, "Failed to launch ProjectionTrampolineActivity", it)
            }
        }
    }
}
