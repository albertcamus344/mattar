package com.mattar.app.features.create.scanner

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Preview
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Exact coordinate mapping between upright `ImageAnalysis` buffer space `[0..1]` and
 * `PreviewView` (`FIT_CENTER`) viewport space `[0..1]` so live overlays align 1:1
 * without zoom cropping.
 */
object ScannerCoordinateMapper {
    fun mapAnalysisQuadToFitCenterPreview(
        quad: DocumentQuad,
        analysisUprightW: Int,
        analysisUprightH: Int,
        previewW: Int,
        previewH: Int,
    ): DocumentQuad {
        if (analysisUprightW <= 0 || analysisUprightH <= 0 || previewW <= 0 || previewH <= 0) {
            return quad
        }
        val srcAspect = analysisUprightW.toFloat() / analysisUprightH.toFloat()
        val dstAspect = previewW.toFloat() / previewH.toFloat()
        if (kotlin.math.abs(srcAspect - dstAspect) < 0.015f) {
            return quad
        }

        fun mapPoint(p: NormalizedPoint): NormalizedPoint {
            return if (srcAspect > dstAspect) {
                val visibleFracY = dstAspect / srcAspect
                val padY = (1f - visibleFracY) * 0.5f
                NormalizedPoint(
                    x = p.x,
                    y = padY + p.y * visibleFracY,
                )
            } else {
                val visibleFracX = srcAspect / dstAspect
                val padX = (1f - visibleFracX) * 0.5f
                NormalizedPoint(
                    x = padX + p.x * visibleFracX,
                    y = p.y,
                )
            }
        }

        return DocumentQuad(
            topLeft = mapPoint(quad.topLeft),
            topRight = mapPoint(quad.topRight),
            bottomRight = mapPoint(quad.bottomRight),
            bottomLeft = mapPoint(quad.bottomLeft),
        )
    }
}

/**
 * Monitors device gyroscope angular velocity (`rad/s`) so auto-capture only triggers when the
 * handset is physically steady. Devices without a gyroscope default to steady.
 */
class GyroStabilityMonitor(
    context: Context,
    private val maxAngularSpeedRadPerSec: Float = 0.18f,
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val smoothedSpeed = AtomicReference(0f)

    val hasGyroscope: Boolean get() = gyroSensor != null

    val isDeviceSteady: Boolean
        get() = !hasGyroscope || smoothedSpeed.get() <= maxAngularSpeedRadPerSec

    fun start() {
        val sensor = gyroSensor ?: return
        sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        if (gyroSensor != null) {
            sensorManager?.unregisterListener(this)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 3) return
        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val mag = sqrt(wx * wx + wy * wy + wz * wz)
        val prev = smoothedSpeed.get()
        smoothedSpeed.set(prev * 0.65f + mag * 0.35f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

/**
 * Tracks Camera2 autofocus state (`CONTROL_AF_STATE`) via `Camera2Interop` so auto-capture
 * waits until the lens has finished focusing.
 *
 * When the lens settles in a non-focused terminal state — `CONTROL_AF_STATE_PASSIVE_UNFOCUSED`
 * (common on clean white or low-contrast pages) or an explicit
 * `CONTROL_AF_STATE_NOT_FOCUSED_LOCKED` tap-to-focus miss — auto-capture unblocks after
 * [passiveUnfocusedGraceMs] instead of stalling forever on "Focusing...". Active scanning
 * states (`ACTIVE_SCAN`, `PASSIVE_SCAN`) keep blocking capture.
 */
class CameraAfFocusMonitor(
    private val passiveUnfocusedGraceMs: Long = DEFAULT_PASSIVE_UNFOCUSED_GRACE_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val stateLock = Any()
    private var hasReportedState: Boolean = false
    private var lastAfState: Int? = null
    private var unfocusedSinceMs: Long? = null

    val isFocusLockedOrPassive: Boolean
        get() = isFocusLockedOrPassiveAt(clockMs())

    internal fun isFocusLockedOrPassiveAt(nowMs: Long): Boolean = synchronized(stateLock) {
        if (!hasReportedState) return true
        return when (lastAfState) {
            null,
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
            CaptureResult.CONTROL_AF_STATE_INACTIVE,
            -> true
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED,
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED,
            -> {
                val since = unfocusedSinceMs
                since != null && (nowMs - since) >= passiveUnfocusedGraceMs.coerceAtLeast(0L)
            }
            else -> false
        }
    }

    internal fun onAfState(afState: Int?, nowMs: Long = clockMs()) {
        synchronized(stateLock) {
            hasReportedState = true
            lastAfState = afState
            val isTerminalUnfocused = afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
            if (isTerminalUnfocused) {
                if (unfocusedSinceMs == null) {
                    unfocusedSinceMs = nowMs
                }
            } else {
                unfocusedSinceMs = null
            }
        }
    }

    /**
     * Clears every AF timestamp/state so a freshly bound viewfinder session starts unblocked
     * instead of inheriting a stale "Focusing..." lock from the previous session.
     */
    fun reset() {
        synchronized(stateLock) {
            hasReportedState = false
            lastAfState = null
            unfocusedSinceMs = null
        }
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    fun attachToPreviewBuilder(builder: Preview.Builder) {
        reset()
        Camera2Interop.Extender(builder).setSessionCaptureCallback(
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    onAfState(result.get(CaptureResult.CONTROL_AF_STATE))
                }
            },
        )
    }

    companion object {
        const val DEFAULT_PASSIVE_UNFOCUSED_GRACE_MS = 1000L
    }
}
