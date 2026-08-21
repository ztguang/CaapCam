package edu.xxxy.caap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.graphics.BitmapFactory
import android.widget.Button
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import java.io.FileOutputStream
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var btnCapture: Button
    private lateinit var btnAgain: Button
    private lateinit var cardResult: ScrollView
    private lateinit var txtAction: TextView
    private lateinit var txtHint: TextView
    private lateinit var txtExif: TextView
    private lateinit var txtRaw: TextView
    private lateinit var imgShot: ImageView

    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService
    private var engine: CaapEngine? = null

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) inferFromUri(uri)
    }

    private val askCamera = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { ok ->
        if (ok) startCamera() else Toast.makeText(this, getString(R.string.need_camera), Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        previewView = findViewById(R.id.previewView)
        btnCapture = findViewById(R.id.btnCapture)
        btnAgain = findViewById(R.id.btnAgain)
        cardResult = findViewById(R.id.cardResult)
        txtAction = findViewById(R.id.txtAction)
        txtHint = findViewById(R.id.txtHint)
        txtExif = findViewById(R.id.txtExif)
        txtRaw = findViewById(R.id.txtRaw)
        imgShot = findViewById(R.id.imgShot)
        cameraExecutor = Executors.newSingleThreadExecutor()

        cameraExecutor.execute {
            engine = CaapEngine(this)
        }

        btnCapture.setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnPick).setOnClickListener { pickImage.launch("image/*") }
        btnAgain.setOnClickListener { cardResult.visibility = ScrollView.GONE }

        handleIncoming(intent)
        maybeAutoTest(intent)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            provider.unbindAll()
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageCapture,
            )
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val cap = imageCapture ?: return
        if (engine == null) {
            Toast.makeText(this, getString(R.string.model_loading), Toast.LENGTH_SHORT).show()
            return
        }
        val file = File(cacheDir, "caap_shot.jpg")
        val opts = ImageCapture.OutputFileOptions.Builder(file).build()
        btnCapture.isEnabled = false
        cap.takePicture(
            opts,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    btnCapture.isEnabled = true
                    Toast.makeText(this@MainActivity, getString(R.string.capture_failed, exc.message), Toast.LENGTH_LONG).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    cameraExecutor.execute {
                        try {
                            val r = engine!!.infer(file)
                            runOnUiThread { showResult(r, file) }
                        } catch (t: Throwable) {
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.infer_failed, t.message),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        } finally {
                            runOnUiThread { btnCapture.isEnabled = true }
                        }
                    }
                }
            },
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
        maybeAutoTest(intent)
    }

    private fun handleIncoming(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> intent.data
        }
        if (uri != null) inferFromUri(uri)
    }

    private fun maybeAutoTest(intent: Intent?) {
        val rel = intent?.getStringExtra("caap_test") ?: return
        val f = File(getExternalFilesDir("inbox"), rel)
        if (!f.exists()) {
            val alt = File(getExternalFilesDir(null), rel)
            if (alt.exists()) inferFromFile(alt) else {
                Toast.makeText(this, getString(R.string.test_image_missing, rel), Toast.LENGTH_LONG).show()
            }
            return
        }
        inferFromFile(f)
    }

    private fun inferFromUri(uri: Uri) {
        cameraExecutor.execute {
            try {
                val tmp = File(cacheDir, "caap_pick.jpg")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { getString(R.string.cannot_open_image) }
                    FileOutputStream(tmp).use { input.copyTo(it) }
                }
                waitEngine()
                val r = engine!!.infer(tmp)
                runOnUiThread { showResult(r, tmp) }
            } catch (t: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.infer_failed, t.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun inferFromFile(file: File) {
        cameraExecutor.execute {
            try {
                waitEngine()
                val r = engine!!.infer(file)
                runOnUiThread { showResult(r, file) }
            } catch (t: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.infer_failed, t.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun waitEngine() {
        var n = 0
        while (engine == null && n < 50) {
            Thread.sleep(100)
            n++
        }
        check(engine != null) { getString(R.string.model_not_loaded) }
    }

    private fun showResult(r: CaapResult, photo: File? = null) {
        val na = getString(R.string.na)
        val iso = r.exif.iso?.toInt()?.toString() ?: na
        val ev = r.exif.ev?.let { "%.2f".format(it) } ?: na
        if (photo != null && photo.exists()) {
            imgShot.setImageBitmap(BitmapFactory.decodeFile(photo.absolutePath))
        }
        txtAction.text = getString(R.string.advice, CaapEngine.label(r.action))
        txtHint.text = r.hint
        txtExif.text = getString(R.string.exif_line, iso, r.shutterText, ev)
        txtRaw.text = if (r.rawIllegal) {
            getString(R.string.mask_blocked, CaapEngine.label(r.rawAction), r.rawWhy)
        } else {
            getString(R.string.mask_consistent)
        }
        cardResult.visibility = ScrollView.VISIBLE
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
