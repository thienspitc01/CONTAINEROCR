package com.cont.ocr

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Size
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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
    private lateinit var tvResult: TextView
    private lateinit var tvHistory: TextView

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val executor = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var torchOn = false

    private val history = LinkedHashMap<String, String>() // code -> thời gian
    private var lastCandidate = ""
    private var lastCount = 0
    private var frameNo = 0
    private var lastRun = 0L
    private var currentCode = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        tvStatus = findViewById(R.id.status)
        tvResult = findViewById(R.id.result)
        tvHistory = findViewById(R.id.history)

        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            if (currentCode.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("container", currentCode))
                Toast.makeText(this, "Đã copy $currentCode", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnTorch).setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
        }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportTxt() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            history.clear(); currentCode = ""
            tvResult.text = "---- ------- -"
            tvHistory.text = ""
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) startCamera()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) startCamera()
        else tvStatus.text = "Cần cấp quyền Camera"
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1920, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { analyze(it) }
            provider.unbindAll()
            try {
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, prev, analysis)
                tvStatus.text = "Camera sẵn sàng - đang quét..."
            } catch (e: Exception) {
                tvStatus.text = "Lỗi camera: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // Xoay thử 0° / 90° / 270° luân phiên để đọc cả số container nằm ngang lẫn dọc
    private val extraRot = intArrayOf(0, 90, 270)

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = System.currentTimeMillis()
        val media = proxy.image
        if (media == null || now - lastRun < 250) { proxy.close(); return }
        lastRun = now
        val rot = (proxy.imageInfo.rotationDegrees + extraRot[frameNo++ % extraRot.size]) % 360
        val img = InputImage.fromMediaImage(media, rot)
        recognizer.process(img)
            .addOnSuccessListener { onText(it) }
            .addOnFailureListener { e ->
                tvStatus.post { tvStatus.text = "Lỗi OCR: ${e.message}" }
            }
            .addOnCompleteListener { proxy.close() }
    }

    private fun onText(t: Text) {
        val hits = ArrayList<ContainerParser.Hit>()
        // 1) toàn bộ văn bản theo thứ tự đọc (số ngang)
        hits += ContainerParser.find(t.text)
        // 2) mỗi block/line riêng
        for (b in t.textBlocks) for (l in b.lines) hits += ContainerParser.find(l.text)
        // 3) chữ xếp dọc (mỗi ký tự 1 dòng): gom theo cột X rồi nối từ trên xuống
        hits += ContainerParser.find(verticalColumns(t))

        val raw = t.text.replace("\n", " ").take(70)
        val best = hits.firstOrNull { it.checkOk } ?: run {
            val guess = hits.firstOrNull()
            tvStatus.post {
                tvStatus.text = if (guess != null) "Gần đúng (sai check digit): ${guess.code}"
                else "Đang quét... thấy chữ: " + raw.ifEmpty { "(chưa thấy chữ)" }
            }
            return
        }
        // Xác nhận khi thấy cùng 1 mã ở ≥2 lần quét liên tiếp
        if (best.code == lastCandidate) lastCount++ else { lastCandidate = best.code; lastCount = 1 }
        if (lastCount >= 2 && best.code != currentCode) accept(best.code)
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

    private fun accept(code: String) {
        currentCode = code
        val time = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())
        history[code] = time
        runOnUiThread {
            tvResult.text = ContainerParser.pretty(code)
            tvStatus.text = "Đã đọc: $code (check digit OK)"
            tvHistory.text = history.entries.reversed().joinToString("\n") { "${it.key}  ${it.value}" }
        }
        @Suppress("DEPRECATION")
        (getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
            ?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun exportTxt() {
        if (history.isEmpty()) { Toast.makeText(this, "Chưa có dữ liệu", Toast.LENGTH_SHORT).show(); return }
        val text = history.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        File(getExternalFilesDir(null), "containers.txt").writeText(text) // lưu cả vào bộ nhớ máy
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }, "Xuất danh sách container"))
    }

    override fun onDestroy() { super.onDestroy(); recognizer.close(); executor.shutdown() }
}
