package com.local.ai
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.speech.*
import android.speech.tts.TextToSpeech
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import de.kherud.llama.*
import kotlinx.coroutines.*
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var chatHistory: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var inputEdit: EditText
    private lateinit var memoryDB: MemoryDB
    private var llamaModel: LlamaModel? = null
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusText = findViewById(R.id.statusText)
        chatHistory = findViewById(R.id.chatHistory)
        chatScroll = findViewById(R.id.chatScroll)
        inputEdit = findViewById(R.id.inputEdit)
        memoryDB = MemoryDB(this)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (e: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }

        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale("ru", "RU") }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { statusText.text = "Слушаю..." }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(r: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { statusText.text = "Обрабатываю голос..." }
                override fun onError(e: Int) { statusText.text = "Готов (код микрофона: $e)" }
                override fun onResults(r: Bundle?) {
                    r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { processUserMessage(it) }
                }
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
        }

        findViewById<Button>(R.id.sendBtn).setOnClickListener {
            val text = inputEdit.text.toString().trim()
            if (text.isNotEmpty()) { inputEdit.setText(""); processUserMessage(text) }
        }
        findViewById<Button>(R.id.micBtn).setOnClickListener {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            speechRecognizer?.startListening(intent)
        }
        loadLocalModel()
    }

    private fun loadLocalModel() {
        statusText.text = "Поиск модели .gguf в папке Download..."
        scope.launch(Dispatchers.IO) {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = dir.listFiles()?.firstOrNull { it.name.endsWith(".gguf", true) }
            if (file == null) {
                withContext(Dispatchers.Main) { statusText.text = "Модель не найдена! Положи .gguf в Download и перезапусти." }
                return@launch
            }
            withContext(Dispatchers.Main) { statusText.text = "Загружаю мозг: ${file.name}..." }
            try {
                llamaModel = LlamaModel(ModelParameters().setModel(file.absolutePath).setThreads(6))
                withContext(Dispatchers.Main) { statusText.text = "Офлайн-режим активен: ${file.name}" }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { statusText.text = "Ошибка модели: ${e.message}" }
            }
        }
    }

    private fun processUserMessage(userText: String) {
        appendChat("Вы: $userText")
        val lower = userText.lowercase()
        if (lower.startsWith("запомни") || lower.contains("запиши в память")) {
            val fact = userText.replace(Regex("(?i)^(запомни,? что|запомни|запиши в память)\\s*"), "")
            memoryDB.saveFact(fact)
            val reply = "Принято. Сохранил в память: «$fact»."
            appendChat("ИИ: $reply\n"); tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "id"); return
        }
        val model = llamaModel ?: run {
            val w = "Сначала положи файл нейросети (.gguf) в папку Download."
            appendChat("ИИ: $w\n"); tts?.speak(w, TextToSpeech.QUEUE_FLUSH, null, "id"); return
        }
        statusText.text = "Думаю..."
        scope.launch(Dispatchers.IO) {
            val prompt = "<|im_start|>system\nТы личный голосовой помощник на Android, работающий без интернета. Отвечай кратко на русском.\nПамять о пользователе:\n${memoryDB.getAllFacts()}<|im_end|>\n<|im_start|>user\n$userText<|im_end|>\n<|im_start|>assistant\n"
            val params = InferenceParameters(prompt).setTemperature(0.6f).setStopStrings("<|im_end|>").setNPredict(256)
            val res = StringBuilder()
            for (out in model.generate(params)) { res.append(out) }
            val reply = res.toString().trim()
            withContext(Dispatchers.Main) {
                statusText.text = "Готов к работе (Офлайн)"
                appendChat("ИИ: $reply\n"); tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "id")
            }
        }
    }

    private fun appendChat(text: String) {
        chatHistory.append("$text\n")
        chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy(); llamaModel?.close(); tts?.shutdown(); speechRecognizer?.destroy(); scope.cancel()
    }
}
