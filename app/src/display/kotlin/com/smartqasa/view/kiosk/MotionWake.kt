package com.smartqasa.view.kiosk

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraState
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.smartqasa.view.core.Motion
import java.util.concurrent.Executors

/** One screen-bound analysis use case. Never requests permission or starts a background service. */
internal class MotionWake(private val activity: AppCompatActivity) {
    private var provider: ProcessCameraProvider? = null
    private var useCase: ImageAnalysis? = null
    private var cameraState: LiveData<CameraState>? = null
    private var observer: Observer<CameraState>? = null
    private var generation = 0
    private val main = ContextCompat.getMainExecutor(activity)
    private val worker = Executors.newSingleThreadExecutor()

    fun start(sensitivity: Motion.Sensitivity, wake: () -> Unit, failed: () -> Unit) {
        stop()
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return failed()
        val ticket = generation
        val future = runCatching { ProcessCameraProvider.getInstance(activity) }.getOrElse { failed(); return }
        future.addListener({
            if (ticket != generation || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                return@addListener
            runCatching {
                val camera = future.get()
                provider = camera
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                useCase = analysis
                val motion = Motion(sensitivity)
                analysis.setAnalyzer(worker) { frame ->
                    try {
                        val plane = frame.planes.first()
                        if (motion.update(plane.buffer, frame.width, frame.height, plane.rowStride,
                                plane.pixelStride, SystemClock.elapsedRealtime())) {
                            main.execute { if (ticket == generation) wake() }
                        }
                    } finally { frame.close() }
                }
                val bound = camera.bindToLifecycle(activity, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                val stateObserver = Observer<CameraState> { state ->
                    if (ticket == generation && state.error != null) {
                        stop()
                        failed()
                    }
                }
                observer = stateObserver
                cameraState = bound.cameraInfo.cameraState
                cameraState?.observe(activity, stateObserver)
            }.onFailure { stop(); failed() }
        }, main)
    }

    fun stop() {
        generation++
        observer?.let { cameraState?.removeObserver(it) }
        cameraState = null
        observer = null
        useCase?.let {
            it.clearAnalyzer()
            provider?.unbind(it)
        }
        useCase = null
        provider = null
    }

    fun release() { stop(); worker.shutdown() }
}
