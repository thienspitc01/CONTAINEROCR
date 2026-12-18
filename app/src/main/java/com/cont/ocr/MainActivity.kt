package com.cont.ocr

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var preview: PreviewView
    private lateinit var tvStatus: TextView
    private lateinit var etResult: EditText
    private lateinit var tvHistory: TextView
    private lateinit var zoomBar: SeekBar

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val executor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var torchOn = false
    @Volatile private var capturing = false

    private val history = LinkedHashMap<String, String>()
    private var lastCandidate = ""
    private var lastCount = 0
    private var frameNo = 0
    private var currentCode = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        tvStatus = findViewById(R.id.status)
        etResult = findViewById(R.id.result)
        tvHistory = findViewById(R.id.history)
        zoomBar = findViewById(R.id.zoomBar)

        findViewById<Button>(R.id.btnCapture).setOnClickListener { captureAndRead() }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            val c = etResult.text.toString().uppercase().filter { it.isLetterOrDigit() }
            if (c.length == 11) addHistory(c) else toast("Số container phải đủ 11 ký tự")
        }
        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            val c = etResult.text.toString().uppercase().filter { it.isLetterOrDigit() }
            if (c.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("container", c))
                toast("Đã copy $c")
            }
        }
        findViewById<Button>(R.id.btnTorch).setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
        }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportTxt() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            history.clear(); currentCode = ""
            etResult.setText("")
            tvHistory.text = ""
        }

        setupTouch()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) startCamera()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) startCamera()
        else tvStatus.text = "Cần cấp quyền Camera"
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- Chạm lấy nét + 2 ngón zoom ----------
    private fun setupTouch() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cur = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: return true
                camera?.cameraControl?.setZoomRatio(cur * d.scaleFactor)
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                focusAt(e.x, e.y); return true
            }
        })
        preview.setOnTouchListener { v, ev ->
            scale.onTouchEvent(ev)
            tap.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val p = preview.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
        tvStatus.text = "Đang lấy nét..."
    }

    // ---------- Camera ----------
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(2560, 1440),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { analyze(it) }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()
            provider.unbindAll()
            try {
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, prev, analysis, capture)
                imageCapture = capture
            } catch (e: Exception) {
                try {
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, prev, analysis)
                    imageCapture = null
                    tvStatus.text = "Máy không hỗ trợ chụp độ phân giải cao, chỉ quét trực tiếp"
                } catch (e2: Exception) {
                    tvStatus.text = "Lỗi camera: ${e2.message}"
                    return@addListener
                }
            }
            setupZoom()
            tvStatus.text = "Camera sẵn sàng. Zoom vào số container rồi bấm CHỤP & ĐỌC"
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupZoom() {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1f
        val maxZ = (zs?.maxZoomRatio ?: 1f).coerceAtMost(10f)
        if (maxZ <= minZ) { zoomBar.isEnabled = false; return }
        val start = 2f.coerceIn(minZ, maxZ)
        cam.cameraControl.setZoomRatio(start)
        zoomBar.progress = (((start - minZ) / (maxZ - minZ)) * 100f).toInt()
        zoomBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) cam.cameraControl.setZoomRatio(minZ + (maxZ - minZ) * p / 100f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    // ---------- Xử lý ảnh ----------
    private fun transform(src: Bitmap, rot: Int, contrast: Boolean, maxSide: Int): Bitmap {
        val m = Matrix()
        if (rot % 360 != 0) m.postRotate((rot % 360).toFloat())
        val longest = maxOf(src.width, src.height)
        if (longest > maxSide) {
            val s = maxSide.toFloat() / longest
            m.postScale(s, s)
        }
        var out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (contrast) {
            val res = Bitmap.createBitmap(out.width, out.height, Bitmap.Config.ARGB_8888)
            val cm = ColorMatrix()
            cm.setSaturation(0f) // xám
            val c = 1.8f // tăng tương phản
            val t = (-0.5f * c + 0.5f) * 255f
            cm.postConcat(ColorMatrix(floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f)))
            val paint = Paint()
            paint.colorFilter = ColorMatrixColorFilter(cm)
            Canvas(res).drawBitmap(out, 0f, 0f, paint)
            out = res
        }
        return out
    }

    private fun parse(t: Text): List<ContainerParser.Hit> {
        val hits = ArrayList<ContainerParser.Hit>()
        hits += ContainerParser.find(t.text)
        for (b in t.textBlocks) for (l in b.lines) hits += ContainerParser.find(l.text)
        hits += ContainerParser.find(verticalColumns(t))
        return hits.sortedWith(compareByDescending<ContainerParser.Hit> { it.checkOk }.thenBy { it.inferred })
    }

    private fun verticalColumns(t: Text): String {
        data class El(val s: String, val cx: Int, val cy: Int, val h: Int)
        val els = ArrayList<El>()
        for (b in t.textBlocks) for (l in b.lines) for (e in l.elements) {
            val r = e.boundingBox ?: continue
            els += El(e.text, r.centerX(), r.centerY(), r.height())
        }
        if (els.isEmpty()) return ""
        val tol = (els.map { it.h }.average() * 0.9).toInt().coerceAtLeast(8)
        val cols = ArrayList<MutableList<El>>()
        for (e in els.sortedBy { it.cx }) {
            val col = cols.firstOrNull { abs(it.map { x -> x.cx }.average() - e.cx) < tol }
            if (col != null) col += e else cols += mutableListOf(e)
        }
        return cols.joinToString(" ") { c -> c.sortedBy { it.cy }.joinToString("") { it.s } }
    }

    // ---------- Quét trực tiếp ----------
    // (góc xoay thêm, tăng tương phản) – luân phiên từng khung hình
    private val liveVariants = listOf(
        90 to false, 270 to false, 0 to false,
        90 to true, 270 to true, 0 to true)

    private fun analyze(proxy: ImageProxy) {
        try {
            if (capturing) return
            val (extra, contrast) = liveVariants[frameNo++ % liveVariants.size]
            val bmp = transform(proxy.toBitmap(), (proxy.imageInfo.rotationDegrees + extra) % 360, contrast, 2560)
            val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)))
            onLiveText(text)
        } catch (e: Exception) {
            runOnUiThread { tvStatus.text = "Lỗi OCR: ${e.message}" }
        } finally {
            proxy.close()
        }
    }

    private fun onLiveText(t: Text) {
        val hits = parse(t)
        val best = hits.firstOrNull { it.checkOk }
        if (best == null) {
            val raw = t.text.replace("\n", " ").take(60)
            val guess = hits.firstOrNull()
            runOnUiThread {
                tvStatus.text = if (guess != null) "Gần đúng: ${guess.code} (chưa chắc, bấm CHỤP & ĐỌC)"
                else "Đang quét... thấy: " + raw.ifEmpty { "(chưa thấy chữ)" }
            }
            return
        }
        if (best.code == lastCandidate) lastCount++ else { lastCandidate = best.code; lastCount = 1 }
        if (lastCount >= 2 && best.code != currentCode) accept(best.code)
    }

    // ---------- Chụp độ phân giải cao ----------
    private fun captureAndRead() {
        val ic = imageCapture
        if (ic == null) { toast("Máy không hỗ trợ chụp"); return }
        if (capturing) return
        capturing = true
        tvStatus.text = "Đang chụp & đọc (vài giây)... giữ chắc tay"
        ic.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val rot = image.imageInfo.rotationDegrees
                    val bmp = image.use { it.toBitmap() }
                    readFull(bmp, rot)
                } catch (e: Exception) {
                    runOnUiThread { tvStatus.text = "Lỗi đọc: ${e.message}" }
                } finally {
                    capturing = false
                }
            }
            override fun onError(exception: ImageCaptureException) {
                capturing = false
                runOnUiThread { tvStatus.text = "Lỗi chụp: ${exception.message}" }
            }
        })
    }

    private fun readFull(bmp: Bitmap, rot: Int) {
        var bestUnsure: ContainerParser.Hit? = null
        var rawSample = ""
        for (contrast in listOf(false, true)) {
            for (extra in listOf(0, 90, 270, 180)) {
                val b = transform(bmp, (rot + extra) % 360, contrast, 3600)
                val text = Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)))
                if (rawSample.length < 60) rawSample = text.text.replace("\n", " ").take(60)
                val hits = parse(text)
                val ok = hits.firstOrNull { it.checkOk }
                if (ok != null) { accept(ok.code); return }
                if (bestUnsure == null && hits.isNotEmpty()) bestUnsure = hits.first()
            }
        }
        val g = bestUnsure
        runOnUiThread {
            if (g != null) {
                etResult.setText(ContainerParser.pretty(g.code))
                etResult.setTextColor(Color.parseColor("#FFB300"))
                tvStatus.text = "Chưa chắc chắn: ${g.code}. Kiểm tra, sửa tay nếu cần rồi bấm Lưu"
            } else {
                tvStatus.text = "Không đọc được. Zoom gần hơn, chạm để lấy nét, tránh chói rồi chụp lại. Thấy: " +
                    rawSample.ifEmpty { "(không có chữ)" }
            }
        }
    }

    // ---------- Kết quả ----------
    private fun accept(code: String) {
        currentCode = code
        addHistory(code)
        runOnUiThread {
            etResult.setText(ContainerParser.pretty(code))
            etResult.setTextColor(Color.parseColor("#00E676"))
            tvStatus.text = "Đã đọc: $code (check digit OK)"
        }
        vibrate()
    }

    private fun addHistory(code: String) {
        val time = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())
        history[code] = time
        runOnUiThread {
            tvHistory.text = history.entries.reversed().joinToString("\n") { "${it.key}  ${it.value}" }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
        else v.vibrate(80)
    }

    private fun exportTxt() {
        if (history.isEmpty()) { toast("Chưa có dữ liệu"); return }
        val text = history.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        File(getExternalFilesDir(null), "containers.txt").writeText(text)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }, "Xuất danh sách container"))
    }

    override fun onDestroy() {
        super.onDestroy()
        recognizer.close(); executor.shutdown(); captureExecutor.shutdown()
    }
}
