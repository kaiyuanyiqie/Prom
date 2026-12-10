package org.freeway.share.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.freeway.share.R
import org.freeway.share.core.ThemeManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** QR scanner (subscription links and share codes) built on CameraX + ZXing. */
class ScanActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_RESULT = "scan_result"

        /** Set when scanning to JOIN a friend's share (not for imports). */
        const val EXTRA_JOIN_MODE = "scan_join_mode"
    }

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val finished = AtomicBoolean(false)
    private var surfaceReady = false
    private var provider: ProcessCameraProvider? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager.applyTheme(this)
        setContentView(R.layout.activity_scan)

        // Join scans carry a standing hint at the top: scanning the
        // code is not enough — the phone must already be on the
        // sharer's hotspot, or there is no path to the share at all.
        if (intent.getBooleanExtra(EXTRA_JOIN_MODE, false)) {
            findViewById<TextView>(R.id.scanJoinHint).visibility = View.VISIBLE
        }

        val surfaceView = findViewById<SurfaceView>(R.id.scanSurface)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                startCamera(surfaceView)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
            }
        })
    }

    private fun startCamera(surfaceView: SurfaceView) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (!surfaceReady) return@addListener
            val cameraProvider = future.get()
            provider = cameraProvider
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = androidx.camera.core.Preview.SurfaceProvider { request ->
                    val surface = surfaceView.holder.surface
                    if (surface != null && surface.isValid) {
                        request.provideSurface(surface, analysisExecutor) { }
                    }
                }
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysisExecutor, QrAnalyzer { text -> onDecoded(text) }) }
            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                )
            } catch (e: Exception) {
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onDecoded(text: String) {
        if (!finished.compareAndSet(false, true)) return
        runOnUiThread {
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_RESULT, text))
            finish()
        }
    }

    override fun onDestroy() {
        provider?.unbindAll()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    private class QrAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
        private val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.POSSIBLE_FORMATS to listOf(com.google.zxing.BarcodeFormat.QR_CODE)
                )
            )
        }

        override fun analyze(image: ImageProxy) {
            try {
                val bytes = image.toNv21()
                val width = image.width
                val height = image.height
                // Crop to the central 70% to match the on-screen frame.
                val cropW = (width * 0.7).toInt()
                val cropH = (height * 0.7).toInt()
                val left = (width - cropW) / 2
                val top = (height - cropH) / 2
                val source = PlanarYUVLuminanceSource(
                    bytes, width, height, left, top, cropW, cropH, false
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                val result = reader.decodeWithState(bitmap)
                onResult(result.text)
            } catch (e: Exception) {
                // no code in this frame; keep looking
            } finally {
                image.close()
            }
        }

        private fun ImageProxy.toNv21(): ByteArray {
            val yBuffer = planes[0].buffer
            val uBuffer = planes[1].buffer
            val vBuffer = planes[2].buffer
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)
            return nv21
        }
    }
}
