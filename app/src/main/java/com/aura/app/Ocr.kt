package com.aura.app

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** Reads the words in a photo or screenshot, on the phone (no internet). */
object Ocr {
    fun read(ctx: Context, uri: Uri, done: (Boolean, String) -> Unit) {
        try {
            val image = InputImage.fromFilePath(ctx, uri)
            val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            client.process(image)
                .addOnSuccessListener { result ->
                    done(true, result.text)
                    client.close()
                }
                .addOnFailureListener { e ->
                    Log.w("Aura", "text recognition failed", e)
                    done(false, "Couldn't read text from that picture.")
                    client.close()
                }
        } catch (e: Exception) {
            Log.w("Aura", "image open failed", e)
            done(false, "Couldn't open that picture.")
        }
    }
}
