package com.khorshidno.callnotes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object AiService {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    suspend fun transcribe(audioFile: File, apiKey: String): String = withContext(Dispatchers.IO) {
        require(audioFile.exists() && audioFile.isFile) { "فایل صوتی پیدا نشد." }
        require(audioFile.length() <= 25L * 1024L * 1024L) {
            "حجم فایل بیشتر از ۲۵ مگابایت است. فایل کوتاه‌تر یا فشرده‌تر انتخاب کن."
        }

        val mime = when (audioFile.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "webm" -> "audio/webm"
            else -> "audio/mp4"
        }.toMediaType()

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", "gpt-transcribe")
            .addFormDataPart("language", "fa")
            .addFormDataPart("file", audioFile.name, audioFile.asRequestBody(mime))
            .build()

        val request = Request.Builder()
            .url("https://api.openai.com/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(readApiError(raw, response.code))
            val text = JSONObject(raw).optString("text").trim()
            if (text.isBlank()) throw IllegalStateException("متنی از فایل صوتی دریافت نشد.")
            text
        }
    }

    suspend fun summarize(transcript: String, apiKey: String, model: String): String = withContext(Dispatchers.IO) {
        require(transcript.isNotBlank()) { "متن برای خلاصه‌سازی خالی است." }
        val prompt = """
            متن زیر پیاده‌سازی یک مکالمه فارسی است. به فارسی روان و دقیق یک گزارش کاربردی تهیه کن.
            ساختار خروجی:
            ۱) خلاصه کوتاه
            ۲) نکات مهم و تصمیم‌ها
            ۳) کارهای بعدی؛ برای هر مورد مسئول و مهلت را فقط در صورت ذکرشدن در متن بنویس
            ۴) تاریخ‌ها، اعداد، نام‌ها و تعهدات مهم
            ۵) موارد مبهم یا نیازمند پیگیری
            هیچ نام، عدد، تاریخ یا تصمیمی را حدس نزن. اگر بخشی در متن نیست، بنویس «ذکر نشده است».
            
            متن مکالمه:
            $transcript
        """.trimIndent()

        val json = JSONObject()
            .put("model", model.ifBlank { "gpt-6-astra" })
            .put("input", prompt)
            .put("store", false)

        val request = Request.Builder()
            .url("https://api.openai.com/v1/responses")
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(readApiError(raw, response.code))
            val result = JSONObject(raw)
            val direct = result.optString("output_text").trim()
            if (direct.isNotBlank()) return@withContext direct

            val output = result.optJSONArray("output")
            if (output != null) {
                val parts = mutableListOf<String>()
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: continue
                    val content = item.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val part = content.optJSONObject(j) ?: continue
                        if (part.optString("type") == "output_text") {
                            part.optString("text").takeIf { it.isNotBlank() }?.let(parts::add)
                        }
                    }
                }
                parts.joinToString("\n").trim().ifBlank {
                    throw IllegalStateException("پاسخ خلاصه‌سازی خالی بود.")
                }
            } else {
                throw IllegalStateException("پاسخ قابل‌خواندن از سرویس دریافت نشد.")
            }
        }
    }

    private fun readApiError(raw: String, code: Int): String {
        return try {
            val root = JSONObject(raw)
            root.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: "خطای سرویس هوش مصنوعی (کد $code)"
        } catch (_: Exception) {
            "ارتباط با سرویس ناموفق بود (کد $code). اتصال اینترنت و کلید API را بررسی کن."
        }
    }
}
