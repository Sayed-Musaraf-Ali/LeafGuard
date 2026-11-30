package com.example.leafguard.ml

import android.content.Context
import android.graphics.Bitmap
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LeafClassifier(context: Context) : AutoCloseable {

    companion object {
        private const val MODEL_FILE = "cropora_v2.tflite"
        private const val LABELS_FILE = "labels.json"
        private const val INPUT_SIZE = 224
        private const val CONFIDENCE_THRESHOLD = 0.70f
        
        private val environment by lazy { Environment.create() }
    }

    private var model: CompiledModel? = null
    private var labels: List<String> = emptyList()
    private val inputs = mutableListOf<TensorBuffer>()
    private val outputs = mutableListOf<TensorBuffer>()

    data class Prediction(
        val label: String,
        val confidence: Float,
        val isConfident: Boolean
    )

    init {
        try {
            model = CompiledModel.create(
                context.assets,
                MODEL_FILE,
                CompiledModel.Options(Accelerator.CPU),
                environment
            )
            labels = loadLabels(context)
            
            model?.let {
                inputs.addAll(it.createInputBuffers())
                outputs.addAll(it.createOutputBuffers())
                
                // Warm-up inference
                val warmUpInput = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
                inputs[0].writeFloat(warmUpInput)
                it.run(inputs, outputs)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            close()
        }
    }

    private fun loadLabels(context: Context): List<String> {
        return try {
            val jsonString = context.assets.open(LABELS_FILE).bufferedReader().use { it.readText() }
            val jsonObject = JSONObject(jsonString)
            val labelsArray = jsonObject.getJSONArray("labels")
            val labelsList = mutableListOf<String>()
            
            // Collect labels sorted by their index field
            val tempMap = mutableMapOf<Int, String>()
            for (i in 0 until labelsArray.length()) {
                val labelObj = labelsArray.getJSONObject(i)
                val index = labelObj.getInt("index")
                val rawLabel = labelObj.getString("raw")
                tempMap[index] = rawLabel
            }
            
            val sortedIndices = tempMap.keys.sorted()
            for (index in sortedIndices) {
                tempMap[index]?.let { labelsList.add(it) }
            }
            labelsList
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    fun classify(bitmap: Bitmap): List<Prediction> {
        val currentModel = model ?: return emptyList()
        if (labels.isEmpty() || inputs.isEmpty() || outputs.isEmpty()) return emptyList()

        // Preprocess: Resize and Normalize [0f, 1f]
        val resizedBitmap = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val floatInput = convertBitmapToFloatArray(resizedBitmap)
        
        // Inference
        inputs[0].writeFloat(floatInput)
        currentModel.run(inputs, outputs)
        
        // Postprocess
        val confidences = outputs[0].readFloat()
        val results = mutableListOf<Prediction>()
        for (i in confidences.indices) {
            if (i < labels.size) {
                results.add(Prediction(labels[i], confidences[i], confidences[i] >= CONFIDENCE_THRESHOLD))
            }
        }

        return results.sortedByDescending { it.confidence }
    }

    private fun convertBitmapToFloatArray(bitmap: Bitmap): FloatArray {
        val floatValues = FloatArray(INPUT_SIZE * INPUT_SIZE * 3)
        val intValues = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(intValues, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

        for (i in intValues.indices) {
            val pixelValue = intValues[i]
            // Normalization [0f, 1f]
            floatValues[i * 3] = ((pixelValue shr 16) and 0xFF) / 255.0f
            floatValues[i * 3 + 1] = ((pixelValue shr 8) and 0xFF) / 255.0f
            floatValues[i * 3 + 2] = (pixelValue and 0xFF) / 255.0f
        }
        return floatValues
    }

    override fun close() {
        inputs.forEach { try { it.close() } catch (e: Exception) {} }
        inputs.clear()
        outputs.forEach { try { it.close() } catch (e: Exception) {} }
        outputs.clear()
        model?.close()
        model = null
    }
}
