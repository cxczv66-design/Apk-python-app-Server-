package com.example.domain.repositories

class LocalResponseEngine {

    fun getLocalResponse(intent: String): String? {
        val raw = intent.trim()
        if (raw.isEmpty()) return null

        val normalized = normalizeInput(raw)
        if (normalized.isEmpty()) return null

        // Never intercept inputs that contain math, complex questions, web search, or device control commands
        if (requiresComplexReasoning(raw, normalized)) {
            return null
        }

        val isArabic = raw.any { ch -> ch in '\u0600'..'\u06FF' }

        if (matchesAnyPhrase(normalized, STATUS_PHRASES)) {
            return if (isArabic) {
                "أيوب نائم أو مشغول حالياً."
            } else {
                "Ayoub is sleeping/busy right now."
            }
        }

        if (matchesAnyPhrase(normalized, GREETING_PHRASES)) {
            return if (isArabic) {
                "أيوب غير متاح حالياً، أنا مساعده الذكي. كيف يمكنني مساعدتك؟"
            } else {
                "Ayoub is currently away, I'm his AI assistant. How can I help?"
            }
        }

        if (matchesAnyPhrase(normalized, ACKNOWLEDGEMENT_PHRASES)) {
            return if (isArabic) {
                "تم الاستلام. سأبلغ أيوب فور عودته."
            } else {
                "Got it. I'll pass that along to Ayoub when he's back."
            }
        }

        return null
    }

    private fun requiresComplexReasoning(raw: String, normalized: String): Boolean {
        if (normalized.length > MAX_LOCAL_INTENT_CHARS) return true

        // Math operators / arithmetic expressions
        if (MATH_PATTERN.containsMatchIn(raw)) return true

        // Complex keywords (actions, search, reasoning verbs, deep questions)
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        if (tokens.any { it in COMPLEX_KEYWORDS }) return true
        if (COMPLEX_PHRASES.any { normalized.contains(it) }) return true

        // Long question sentences should go to Groq unless they are an explicit status check
        val hasQuestionMark = raw.contains('?') || raw.contains('؟')
        if (hasQuestionMark && !matchesAnyPhrase(normalized, STATUS_PHRASES) && !matchesAnyPhrase(normalized, GREETING_PHRASES)) {
            return true
        }

        return false
    }

    private fun matchesAnyPhrase(normalized: String, phrases: Set<String>): Boolean {
        if (normalized in phrases) return true
        return phrases.any { phrase ->
            normalized == phrase ||
                normalized.startsWith("$phrase ") ||
                normalized.endsWith(" $phrase")
        }
    }

    private fun normalizeInput(input: String): String {
        return input.lowercase()
            .replace(Regex("[!?؟.,،:;\"'()\\[\\]{}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    companion object {
        private const val MAX_LOCAL_INTENT_CHARS = 72
        private val MATH_PATTERN = Regex("""\d+\s*[+\-*/×÷^=%]\s*\d+""")

        private val GREETING_PHRASES = setOf(
            "hi",
            "hello",
            "hey",
            "heyy",
            "yo",
            "sup",
            "good morning",
            "good afternoon",
            "good evening",
            "how are you",
            "how r u",
            "whats up",
            "what's up",
            "salam",
            "assalamu alaikum",
            "salut",
            "bonjour",
            "مرحبا",
            "أهلا",
            "اهلا",
            "السلام عليكم",
            "هلا",
            "اهلين",
            "كيف حالك",
            "كيفك",
            "شلونك",
            "عامل ايه",
            "اخبارك",
            "صباح الخير",
            "مساء الخير"
        )

        private val STATUS_PHRASES = setOf(
            "where is ayoub",
            "where's ayoub",
            "wheres ayoub",
            "is ayoub there",
            "is ayoub available",
            "is ayoub busy",
            "is ayoub awake",
            "is ayoub sleeping",
            "what is ayoub doing",
            "ayoub status",
            "status",
            "ping",
            "health",
            "ready",
            "are you ready",
            "وين ايوب",
            "وين أيوب",
            "أين أيوب",
            "اين ايوب",
            "فين ايوب",
            "ايوب موجود",
            "أيوب موجود",
            "ايوب مشغول",
            "أيوب مشغول",
            "ايوب نايم",
            "أيوب نايم",
            "الحالة",
            "جاهز"
        )

        private val ACKNOWLEDGEMENT_PHRASES = setOf(
            "ok",
            "okay",
            "k",
            "thanks",
            "thank you",
            "thx",
            "ty",
            "bye",
            "goodbye",
            "see you",
            "تمام",
            "حسنا",
            "شكرا",
            "شكراً",
            "مع السلامة",
            "باي"
        )

        private val COMPLEX_KEYWORDS = setOf(
            "open", "launch", "tap", "click", "swipe", "scroll", "type", "enter",
            "search", "google", "find", "lookup", "settings", "shell", "back", "home",
            "inspect", "screen", "app", "navigate", "monitor", "verify", "calculate",
            "compute", "solve", "explain", "summarize", "translate", "write", "code",
            "why", "weather", "news", "price", "recipe", "schedule", "remind",
            "pdf", "calendar", "event", "wifi", "bluetooth", "brightness", "volume", "scrape",
            "افتح", "شغل", "ابحث", "اضغط", "اكتب", "الشاشة", "الاعدادات",
            "احسب", "اشرح", "لخص", "ترجم", "لماذا"
        )

        private val COMPLEX_PHRASES = setOf(
            "what is",
            "who is",
            "tell me about",
            "can you",
            "how to",
            "how do i",
            "check screen",
            "look up",
            "send message",
            "deep search",
            "كيف اعمل",
            "كيف اسوي",
            "كيف احل"
        )
    }
}
