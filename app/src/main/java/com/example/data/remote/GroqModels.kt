package com.example.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class GroqChatRequest(
    val model: String,
    val messages: List<GroqMessage>,
    val temperature: Double,
    @SerialName("max_tokens")
    val maxTokens: Int,
    val tools: List<GroqTool>? = null,
    @SerialName("tool_choice")
    val toolChoice: String? = null
)

@Serializable
data class GroqMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls")
    val toolCalls: List<GroqToolCall>? = null,
    @SerialName("tool_call_id")
    val toolCallId: String? = null,
    val name: String? = null
)

@Serializable
data class GroqTool(
    val type: String = "function",
    val function: GroqToolFunction
)

@Serializable
data class GroqToolFunction(
    val name: String,
    val description: String,
    val parameters: JsonObject
)

@Serializable
data class GroqToolCall(
    val id: String,
    val type: String = "function",
    val function: GroqFunctionCall
)

@Serializable
data class GroqFunctionCall(
    val name: String,
    val arguments: String
)

@Serializable
data class GroqChatResponse(
    val id: String? = null,
    val model: String? = null,
    val choices: List<GroqChoice> = emptyList(),
    val usage: GroqUsage? = null
)

@Serializable
data class GroqChoice(
    val index: Int = 0,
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
    val error: GroqErrorDetail? = null
)

@Serializable
data class GroqErrorDetail(
    val message: String? = null,
    val type: String? = null,
    val code: String? = null
)
