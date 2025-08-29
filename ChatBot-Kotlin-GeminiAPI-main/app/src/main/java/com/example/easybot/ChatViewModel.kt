package com.example.easybot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class ChatViewModel : ViewModel() {

    val role = arrayOf("user", "model")

    private val _messageList = MutableStateFlow<List<MessageModel>>(emptyList())
    val messageList: StateFlow<List<MessageModel>> = _messageList

    private val client = OkHttpClient.Builder().build()
    private val apiUrl = Constants.url
    private val apiKey = Constants.apikey1

    fun sendMessage(userMessage: String) {
        // Add user message
        appendMessage(MessageModel(userMessage, role[0]))

        // Build chat history from current messages
        val chatHistory = _messageList.value.map { msg ->
            JSONObject().apply {
                put("role", msg.role)
                put("content", msg.message)
            }
        }

        // Add temporary "Typing..." message for the model
        val typingMessage = MessageModel("Typing...", role[1])
        appendMessage(typingMessage)

        viewModelScope.launch {
            try {
                generateResponse(userMessage, typingMessage, chatHistory)
            } catch (t: Throwable) {
                removeMessage(typingMessage)
                addErrorAsBot(formatThrowable(t))
            }
        }
    }

    private fun removeMessage(msg: MessageModel) {
        val current = _messageList.value.toMutableList()
        current.remove(msg)
        _messageList.value = current
    }

    private fun generateResponse(
        prompt: String,
        typingMessage: MessageModel,
        history: List<JSONObject>
    ) {
        try {
            val messagesArray = JSONArray().apply {
                // Add system message first
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", "You are a helpful AI assistant.")
                })
                // Add previous messages (history)
                history.forEach { put(it) }
                // Add current user message
                put(JSONObject().apply {
                    put("role", role[0])
                    put("content", prompt)
                })
            }

            val json = JSONObject().apply {
                put("model", "deepseek/deepseek-chat-v3.1:free")
                put("messages", messagesArray)
                put("temperature", 0.7)
                put("max_tokens", 200)
            }

            val body = RequestBody.create("application/json".toMediaTypeOrNull(), json.toString())

            val requestBuilder = Request.Builder()
                .url(apiUrl)
                .post(body)
                .addHeader("Content-Type", "application/json")

            if (apiKey.isNotBlank()) {
                requestBuilder.addHeader("Authorization", "Bearer $apiKey")
            }

            client.newCall(requestBuilder.build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    removeMessage(typingMessage)
                    addErrorAsBot(formatThrowable(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        removeMessage(typingMessage) // Remove "Typing..." once response arrives
                        try {
                            val raw = response.body?.string()
                            if (!response.isSuccessful) {
                                val statusLine = "HTTP ${response.code} ${response.message}"
                                val bodyText = raw?.let { "\n$it" } ?: ""
                                addErrorAsBot("$statusLine$bodyText".ifBlank { statusLine })
                                return
                            }

                            if (raw.isNullOrBlank()) {
                                addErrorAsBot("Error: empty response body")
                                return
                            }

                            val jsonObj = JSONObject(raw)
                            val choices = jsonObj.optJSONArray("choices")

                            if (choices != null && choices.length() > 0) {
                                val generatedText = StringBuilder()
                                for (i in 0 until choices.length()) {
                                    val messageObj = choices.getJSONObject(i).optJSONObject("message")
                                    val text = messageObj?.optString("content")
                                    if (!text.isNullOrBlank()) generatedText.append(text.trim()).append("\n")
                                }
                                appendMessage(MessageModel(generatedText.toString().trim(), role[1]))
                            } else {
                                addErrorAsBot("No choices returned.\nRaw: $raw")
                            }

                        } catch (t: Throwable) {
                            addErrorAsBot("Response handling error: ${formatThrowable(t)}")
                        }
                    }
                }
            })

        } catch (t: Throwable) {
            removeMessage(typingMessage)
            addErrorAsBot("Request build error: ${formatThrowable(t)}")
        }
    }

    private fun appendMessage(msg: MessageModel) {
        val current = _messageList.value.toMutableList()
        current.add(msg)
        _messageList.value = current
    }

    private fun addErrorAsBot(errorText: String) {
        appendMessage(MessageModel(errorText, role[1]))
    }

    private fun formatThrowable(t: Throwable): String {
        val header = "${t::class.qualifiedName ?: t::class.simpleName}: ${t.message}"
        val stack = t.stackTraceToString()
        return if (stack.isNullOrBlank()) header else "$header\n$stack"
    }
}
