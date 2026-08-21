package edu.xxxy.caap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

data class ExifPack(
    val iso: Double?,
    val exposure: Double?,
    val ev: Double?,
    val flash: Int?,
)

data class CaapResult(
    val action: String,
    val hint: String,
    val rawAction: String,
    val rawIllegal: Boolean,
    val rawWhy: String,
    val exif: ExifPack,
    val shutterText: String,
)

class CaapEngine(context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val bytes = context.assets.open(MODEL).use { it.readBytes() }
        session = env.createSession(bytes)
    }

    fun infer(jpeg: File): CaapResult {
        val exif = readExif(jpeg)
        val bmp = decodeSquare(jpeg, 224)
        val logits = forward(bmp)
        val raw = argmax(logits)
        val mask = legalMask(exif)
        val masked = FloatArray(logits.size) { i ->
            if (mask[i] == 1) logits[i] else -1e9f
        }
        val pred = argmax(masked)
        val (illegal, why) = isIllegal(ACTIONS[raw], exif)
        return CaapResult(
            action = ACTIONS[pred],
            hint = HINTS[pred],
            rawAction = ACTIONS[raw],
            rawIllegal = illegal,
            rawWhy = why,
            exif = exif,
            shutterText = shutterText(exif.exposure),
        )
    }

    private fun forward(bmp: Bitmap): FloatArray {
        val n = 1 * 3 * 224 * 224
        val buf = FloatArray(n)
        val pixels = IntArray(224 * 224)
        bmp.getPixels(pixels, 0, 224, 0, 0, 224, 224)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = ((c shr 16) and 0xFF) / 255f
            val g = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            buf[i] = (r - mean[0]) / std[0]
            buf[224 * 224 + i] = (g - mean[1]) / std[1]
            buf[2 * 224 * 224 + i] = (b - mean[2]) / std[2]
        }
        val shape = longArrayOf(1, 3, 224, 224)
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(buf), shape)
        session.run(mapOf("input" to tensor)).use { out ->
            val arr = (out[0].value as Array<FloatArray>)[0]
            return arr
        }
    }

    companion object {
        private const val MODEL = "caap_mnv3.onnx"
        val ACTIONS = arrayOf(
            "EV_UP", "ISO_DOWN", "HOLD_STILL", "HDR", "WB_RETAKE", "NO_RETAKE",
        )
        private val HINTS = arrayOf(
            "Raise exposure compensation (EV+) and take another shot.",
            "Lower ISO and retake. This action is never suggested when ISO is already at the floor.",
            "Hold the phone still, or use a faster shutter, then retake.",
            "Turn on HDR / increase contrast and retake.",
            "Reset white balance and retake.",
            "Current settings are usable; no quality-driven retake is needed.",
        )
        private val LABELS = arrayOf(
            "Raise exposure",
            "Lower ISO",
            "Hold still / faster shutter",
            "Turn on HDR",
            "Reset white balance",
            "No retake",
        )

        fun label(action: String): String {
            val i = ACTIONS.indexOf(action)
            return if (i >= 0) LABELS[i] else action
        }

        fun shutterText(exp: Double?): String {
            if (exp == null || exp <= 0) return "unknown"
            return if (exp < 1) "1/${kotlin.math.round(1.0 / exp).toInt()}s" else "%.2fs".format(exp)
        }

        fun readExif(file: File): ExifPack {
            val e = ExifInterface(file.absolutePath)
            val iso = e.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                ?: e.getAttribute("ISOSpeedRatings")
            val exp = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, Double.NaN)
            val ev = e.getAttributeDouble(ExifInterface.TAG_BRIGHTNESS_VALUE, Double.NaN)
            val flash = e.getAttributeInt(ExifInterface.TAG_FLASH, -1)
            return ExifPack(
                iso = iso?.toDoubleOrNull(),
                exposure = if (exp.isNaN()) null else exp,
                ev = if (ev.isNaN()) null else ev,
                flash = if (flash < 0) null else flash,
            )
        }

        fun isIllegal(action: String, e: ExifPack): Pair<Boolean, String> {
            if (action == "ISO_DOWN" && e.iso != null && e.iso <= 100) {
                return true to "iso_already_min"
            }
            if (action == "EV_UP") {
                if (e.ev != null && e.ev >= 4.0) return true to "scene_already_bright"
                if (e.exposure != null && e.exposure >= 0.25 && (e.iso == null || e.iso >= 800)) {
                    return true to "exposure_already_maxed"
                }
            }
            if (action == "HOLD_STILL" && e.exposure != null && e.exposure <= 1.0 / 250.0) {
                return true to "shutter_already_fast"
            }
            return false to "ok"
        }

        fun legalMask(e: ExifPack): IntArray =
            IntArray(ACTIONS.size) { i -> if (isIllegal(ACTIONS[i], e).first) 0 else 1 }

        private fun decodeSquare(file: File, size: Int): Bitmap {
            val raw = BitmapFactory.decodeFile(file.absolutePath)
                ?: throw IllegalStateException("decode failed")
            return Bitmap.createScaledBitmap(raw, size, size, true)
        }

        private fun argmax(v: FloatArray): Int {
            var m = 0
            for (i in 1 until v.size) if (v[i] > v[m]) m = i
            return m
        }
    }
}
