package com.rimermike.virus.ai

data class ChatMessage(val role: String, val content: String) {
    init {
        require(role == "user" || role == "assistant")
        require(content.isNotBlank())
    }
}
