package com.local.ai

import android.Manifest
import android.content.ContentResolver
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
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var statusText: TextView
    private lateinit var chatHistory: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var inputEdit: EditText
    private lateinit var memoryDB: MemoryDB

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val llmFlow = MutableSharedFlow<Any>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var llamaHelper: Any? = null
    private var modelLoaded = false
    private val currentReply = StringBuilder()

    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null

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

        initLlamaEngine()
        observeLLM()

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

    private fun initLlamaEngine() {
        val candidates = listOf(
            "com.ljcamargo.llamacpp.LlamaHelper",
            "io.github.ljcamargo.llamacpp.LlamaHelper",
            "com.ljcamargo.llamacpp_kotlin.LlamaHelper"
        )
        for (name in candidates) {
            try {
                val clazz = Class.forName(name)
                val ctor = clazz.constructors.firstOrNull { it.parameterCount == 3 }
                if (ctor != null) {
                    llamaHelper = ctor.newInstance(contentResolver, ioScope, llmFlow)
                    return
                }
            } catch (_: Exception) {}
        }
    }

    private fun observeLLM() {
        uiScope.launch {
            llmFlow.collect { event ->
                val clsName = event.javaClass.simpleName
                when {
                    clsName.contains("Loaded") -> {
                        modelLoaded = true
                        statusText.text = "Офлайн-режим активен (Модель загружена)"
                    }
                    clsName.contains("Ongoing") -> {
                        val wordField = event.javaClass.methods.firstOrNull { it.name == "getWord" }?.invoke(event) as? String ?: ""
                        currentReply.append(wordField)
                    }
                    clsName.contains("Done") -> {
                        val reply = currentReply.toString().trim()
                        statusText.text = "Готов к работе (Офлайн)"
                        appendChat("ИИ: $reply\n")
                        tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "id")
                    }
                    clsName.contains("Error") -> {
                        statusText.text = "Ошибка нейросети: $event"
                    }
                }
            }
        }
    }

    private fun loadLocalModel() {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val file = dir.listFiles()?.firstOrNull { it.name.endsWith(".gguf", true) }
        if (file == null) {
            statusText.text = "Модель не найдена! Положи .gguf в Download и перезапусти."
            return
        }
        val helper = llamaHelper
        if (helper == null) {
            statusText.text = "Движок готов. Файл найден: ${file.name}"
            return
        }
        statusText.text = "Загружаю мозг: ${file.name}..."
        ioScope.launch {
            try {
                val uriStr = Uri.fromFile(file).toString()
                val m = helper.javaClass.methods.firstOrNull { it.name == "load" }
                if (m != null) {
                    val params = Array<Any?>(m.parameterCount) { i ->
                        when {
                            i == 0 -> uriStr
                            m.parameterTypes[i] == Int::class.java -> 2048
                            m.parameterTypes[i] == Boolean::class.java -> false
                            else -> null
                        }
                    }
                    m.invoke(helper, *params)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { statusText.text = "Ошибка запуска: ${e.message}" }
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
        val helper = llamaHelper
        if (!modelLoaded || helper == null) {
            val w = "Модель ещё не загружена. Проверь файл .gguf в папке Download."
            appendChat("ИИ: $w\n"); tts?.speak(w, TextToSpeech.QUEUE_FLUSH, null, "id"); return
        }
        statusText.text = "Думаю..."
        currentReply.clear()
        val prompt = "<|im_start|>system\nТы личный голосовой помощник на Android, работающий без интернета. Отвечай кратко на русском.\nПамять о пользователе:\n${memoryDB.getAllFacts()}<|im_end|>\n<|im_start|>user\n$userText<|im_end|>\n<|im_start|>assistant\n"
        ioScope.launch {
            val m = helper.javaClass.methods.firstOrNull { it.name == "predict" }
            if (m != null) {
                val params = Array<Any?>(m.parameterCount) { i -> if (i == 0) prompt else null }
                m.invoke(helper, *params)
            }
        }
    }

    private fun appendChat(text: String) {
        chatHistory.append("$text\n")
        chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { llamaHelper?.javaClass?.methods?.firstOrNull { it.name == "release" }?.invoke(llamaHelper) } catch (_: Exception) {}
        tts?.shutdown(); speechRecognizer?.destroy(); ioScope.cancel(); uiScope.cancel()
    }
}
