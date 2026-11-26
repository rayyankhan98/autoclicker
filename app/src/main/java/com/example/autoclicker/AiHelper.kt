package com.example.autoclicker

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

// Sends a screenshot + your command to the Gemini API and gets back the next action.
// Must be called from a background thread (never the main thread).
object AiHelper {

    // Used when you leave the model box empty in the app.
    const val DEFAULT_MODEL = "gemini-flash-latest"

    private const val MAX_SIDE = 1024 // screenshots are shrunk to this size before sending

    // x, y, x2, y2 are on a 0..1000 scale: (0,0) = top-left, (1000,1000) = bottom-right
    class Action(
        val action: String,
        val x: Float,
        val y: Float,
        val x2: Float,
        val y2: Float,
        val text: String,
        val app: String,
        val reason: String
    )

    var lastError = ""

    fun nextAction(
        apiKey: String,
        model: String,
        screenshot: Bitmap,
        task: String,
        history: List<String>
    ): Action? {
        try {
            // 1) shrink the screenshot so it is faster and cheaper to send
            val scale = MAX_SIDE.toFloat() / maxOf(screenshot.width, screenshot.height)
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    screenshot,
                    (screenshot.width * scale).toInt(),
                    (screenshot.height * scale).toInt(),
                    true
                )
            } else screenshot

            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 75, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

            // 2) the instructions we give the AI
            val past = if (history.isEmpty()) "none yet" else history.takeLast(10).joinToString("\n")
            val prompt = "You are controlling an Android phone for its owner. " +
                    "The image is a screenshot of the phone's current screen.\n" +
                    "The owner's command: $task\n\n" +
                    "Actions you have already done:\n$past\n\n" +
                    "Choose the ONE next action that moves toward finishing the command. " +
                    "Reply with ONLY a JSON object, no other text, like this:\n" +
                    "{\"action\": \"...\", \"x\": 0, \"y\": 0, \"x2\": 0, \"y2\": 0, " +
                    "\"text\": \"\", \"app\": \"\", \"reason\": \"short reason\"}\n\n" +
                    "Allowed values for action:\n" +
                    "- tap: tap at x,y\n" +
                    "- swipe: drag from x,y to x2,y2 (swipe up to scroll down, swipe down to scroll up)\n" +
                    "- type: type the given text into the text field that is currently focused " +
                    "(tap the field first if the keyboard is not showing)\n" +
                    "- enter: press the keyboard's enter / search key\n" +
                    "- back: press the Back button\n" +
                    "- home: go to the home screen\n" +
                    "- open_app: open the installed app whose name is in app\n" +
                    "- wait: wait a moment, for example while something loads\n" +
                    "- done: the command is fully finished (explain in reason)\n" +
                    "- ask_user: stop and ask the owner for help (explain in reason)\n\n" +
                    "Coordinates use a scale from 0 to 1000: (0,0) is the top-left corner of the screenshot " +
                    "and (1000,1000) is the bottom-right corner.\n\n" +
                    "Safety rules: never type passwords, OTP codes, card or bank details. " +
                    "If the screen asks for a login, a CAPTCHA, a payment, or to confirm sending money, " +
                    "buying something, deleting something or sending a message, use ask_user. " +
                    "If you keep repeating the same action with no progress, use ask_user."

            // 3) build the request
            val parts = JSONArray()
                .put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().put("mime_type", "image/jpeg").put("data", b64)
                    )
                )
                .put(JSONObject().put("text", prompt))
            val body = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                )
                .put(
                    "generationConfig",
                    JSONObject().put("responseMimeType", "application/json").put("temperature", 0.2)
                )

            val modelName = if (model.isBlank()) DEFAULT_MODEL else model.trim()
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent")
            // if Google is busy (503) or we are too fast (429), wait a few seconds and try again
            var code = 0
            var text = ""
            for (attempt in 1..4) {
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("x-goog-api-key", apiKey)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.outputStream.use { it.write(body.toString().toByteArray()) }

                code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code != 503 && code != 429) break
                if (attempt < 4) Thread.sleep(2000)
            }
            if (code !in 200..299) {
                lastError = "API error $code: ${text.take(200)}"
                return null
            }

            // 4) read the answer
            val candidates = JSONObject(text).optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                lastError = "The AI gave no answer: ${text.take(200)}"
                return null
            }
            val answerParts = candidates.getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val reply = StringBuilder()
            for (i in 0 until answerParts.length()) {
                reply.append(answerParts.getJSONObject(i).optString("text", ""))
            }
            val s = reply.toString()
            val answer = JSONObject(s.substring(s.indexOf('{'), s.lastIndexOf('}') + 1))

            return Action(
                action = answer.optString("action", "wait").lowercase().trim(),
                x = answer.optDouble("x", 500.0).toFloat(),
                y = answer.optDouble("y", 500.0).toFloat(),
                x2 = answer.optDouble("x2", 500.0).toFloat(),
                y2 = answer.optDouble("y2", 500.0).toFloat(),
                text = answer.optString("text", ""),
                app = answer.optString("app", ""),
                reason = answer.optString("reason", "")
            )
        } catch (e: Exception) {
            lastError = "Error: ${e.message}"
            return null
        }
    }
}