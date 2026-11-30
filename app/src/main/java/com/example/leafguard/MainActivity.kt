package com.example.leafguard

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.leafguard.databinding.ActivityMainBinding
import com.example.leafguard.ml.LeafClassifier
import com.example.leafguard.util.BitmapLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService
    private var leafClassifier: LeafClassifier? = null

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            startCamera()
        } else {
            Toast.makeText(this, getString(R.string.camera_denied), Toast.LENGTH_SHORT).show()
        }
    }

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            processImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        leafClassifier = LeafClassifier(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        binding.btnCapture.setOnClickListener { takePhoto() }
        binding.btnGallery.setOnClickListener {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.btnScanAgain.setOnClickListener { resetUI() }
        binding.btnAbout.setOnClickListener { showAboutDialog() }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder().build()

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture)
            } catch (exc: Exception) {
                exc.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val photoFile = File(cacheDir, "temp_leaf.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        binding.progress.visibility = View.VISIBLE

        imageCapture.takePicture(
            outputOptions, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    binding.progress.visibility = View.GONE
                    Toast.makeText(baseContext, "Capture failed: ${exc.message}", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    processImage(Uri.fromFile(photoFile))
                }
            }
        )
    }

    private fun processImage(uri: Uri) {
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            val bitmap = BitmapLoader.loadFromUri(contentResolver, uri, 1024)
            if (bitmap != null) {
                val results = leafClassifier?.classify(bitmap)
                withContext(Dispatchers.Main) {
                    displayResults(bitmap, results)
                    // Delete temp file if it was a capture
                    if (uri.path?.contains(cacheDir.path) == true) {
                        File(uri.path!!).delete()
                    }
                }
            } else {
                withContext(Dispatchers.Main) {
                    binding.progress.visibility = View.GONE
                    Toast.makeText(this@MainActivity, getString(R.string.load_error), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun displayResults(bitmap: Bitmap, results: List<LeafClassifier.Prediction>?) {
        binding.progress.visibility = View.GONE
        binding.previewView.visibility = View.GONE
        binding.captureRow.visibility = View.GONE
        binding.resultImage.visibility = View.VISIBLE
        binding.resultImage.setImageBitmap(bitmap)
        binding.resultCard.visibility = View.VISIBLE
        binding.btnScanAgain.visibility = View.VISIBLE

        if (results.isNullOrEmpty()) {
            binding.tvCrop.text = getString(R.string.model_error)
            return
        }

        val best = results[0]
        val parts = best.label.split("___")
        val crop = parts.getOrNull(0)?.replace("_", " ") ?: "Unknown"
        val condition = parts.getOrNull(1)?.replace("_", " ") ?: "Unknown"

        binding.tvCrop.text = "Crop: $crop"
        binding.tvCondition.text = "Condition: $condition"
        binding.tvConfidence.text = "Confidence: ${(best.confidence * 100).toInt()}%"
        binding.barConfidence.progress = (best.confidence * 100).toInt()

        if (!best.isConfident) {
            binding.tvWarning.visibility = View.VISIBLE
            binding.tvWarning.text = getString(R.string.uncertain_title)
            binding.tvNote.visibility = View.VISIBLE
            binding.tvNote.text = getString(R.string.uncertain_message)
            
            val topK = results.take(3).joinToString("\n") { 
                "${it.label.replace("___", ": ").replace("_", " ")} (${(it.confidence * 100).toInt()}%)" 
            }
            binding.tvTopK.visibility = View.VISIBLE
            binding.tvTopK.text = topK
        } else {
            binding.tvWarning.visibility = View.GONE
            binding.tvNote.visibility = View.GONE
            binding.tvTopK.visibility = View.GONE
        }
    }

    private fun resetUI() {
        binding.resultImage.visibility = View.GONE
        binding.resultCard.visibility = View.GONE
        binding.btnScanAgain.visibility = View.GONE
        binding.previewView.visibility = View.VISIBLE
        binding.captureRow.visibility = View.VISIBLE
        startCamera()
    }

    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.about_title)
            .setMessage(R.string.about_body)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun allPermissionsGranted() = ContextCompat.checkSelfPermission(
        baseContext, Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        leafClassifier?.close()
    }
}
