package com.example.domain.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class GroqChatRequest(
    @SerialName("model")
    val model: String,
    @SerialName("messages")
    val messages: List<GroqMessage>,
    @SerialName("temperature")
    val temperature: Double,
    @SerialName("max_tokens")
    val maxTokens: Int,
    @SerialName("tools")
    val tools: List<GroqTool>? = null,
    @SerialName("tool_choice")
    val toolChoice: String? = null
)

@Serializable
data class GroqMessage(
    @SerialName("role")
    val role: String,
    @SerialName("content")
    val content: String? = null,
    @SerialName("tool_calls")
    val toolCalls: List<GroqToolCall>? = null,
    @SerialName("tool_call_id")
    val toolCallId: String? = null,
    @SerialName("name")
    val name: String? = null
)

@Serializable
data class GroqTool(
    @SerialName("type")
    val type: String,
    @SerialName("function")
    val function: GroqToolFunction
)

@Serializable
data class GroqToolFunction(
    @SerialName("name")
    val name: String,
    @SerialName("description")
    val description: String,
    @SerialName("parameters")
    val parameters: JsonObject
)

@Serializable
data class GroqToolCall(
    @SerialName("id")
    val id: String,
    @SerialName("type")
    val type: String,
    @SerialName("function")
    val function: GroqFunctionCall
)

@Serializable
data class GroqFunctionCall(
    @SerialName("name")
    val name: String,
    @SerialName("arguments")
    val arguments: String
)

@Serializable
data class GroqChatResponse(
    @SerialName("id")
    val id: String? = null,
    @SerialName("model")
    val model: String? = null,
    @SerialName("choices")
    val choices: List<GroqChoice> = emptyList(),
    @SerialName("usage")
    val usage: GroqUsage? = null
)

@Serializable
data class GroqChoice(
    @SerialName("index")
    val index: Int = 0,
    @SerialName("message")
    val message: GroqMessage,
    @SerialName("finish_reason")
    val finishReason: String? = null
)

@Serializable
data class GroqUsage(
    @SerialName("prompt_tokens")
    val promptTokens: Int = 0,
    @SerialName("completion_tokens")
    val completionTokens: Int = 0,
    @SerialName("total_tokens")
    val totalTokens: Int = 0
)

@Serializable
data class GroqErrorEnvelope(
    @SerialName("error")
    val error: GroqErrorDetail? = null
)

@Serializable
data class GroqErrorDetail(
    @SerialName("message")
    val message: String? = null,
    @SerialName("type")
    val type: String? = null,
    @SerialName("code")
    val code: String? = null,
    @SerialName("param")
    val param: String? = null
)
