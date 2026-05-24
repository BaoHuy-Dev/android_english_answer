package com.answerrevealer

/**
 * Phân loại câu hỏi từ text đọc được trên màn hình
 * Tối ưu cho EnglishScore: không dùng A/B/C/D, options là plain text buttons
 */
class QuestionDetector {

    enum class QuestionType {
        MULTIPLE_CHOICE,
        SENTENCE_ARRANGEMENT,
        FILL_IN_BLANK,
        TRUE_FALSE,
        MATCHING,
        IMAGE_BASED,
        UNKNOWN
    }

    data class DetectedQuestion(
        val type: QuestionType,
        val questionText: String,
        val options: List<String> = emptyList(),
        val rawText: String = ""
    )

    // Các từ rác thường thấy trên EnglishScore cần loại bỏ
    private val noisePatterns = listOf(
        "Next", "Submit", "Skip", "Prepare your ans",
        "Hold and record", "You can try this",
        "Speaking:", "Listening", "Grammar and Vocabulary",
        "Reading", "Part 1", "Part 2", "Part 3",
        "00:", // timer
        "EnglishScore",
        "person 1", "person 2", // bẫy anti-cheat
        "working together", "NEXT:", "team/band/bunch" // decoy text
    )

    fun detect(screenText: String): List<DetectedQuestion> {
        val questions = mutableListOf<DetectedQuestion>()
        val cleanedText = cleanScreenText(screenText)
        val lines = cleanedText.split("\n").map { it.trim() }.filter { it.isNotEmpty() }

        if (lines.isEmpty()) return questions

        detectMultipleChoice(lines)?.let { questions.addAll(it) }

        if (questions.isEmpty()) {
            detectSentenceArrangement(lines)?.let { questions.add(it) }
        }

        if (questions.isEmpty()) {
            detectFillInBlank(lines)?.let { questions.addAll(it) }
        }

        if (questions.isEmpty()) {
            detectTrueFalse(lines)?.let { questions.addAll(it) }
        }

        if (questions.isEmpty()) {
            questions.add(DetectedQuestion(
                type = QuestionType.UNKNOWN,
                questionText = cleanedText,
                rawText = cleanedText
            ))
        }

        return questions
    }

    /**
     * Loại bỏ text rác, anti-cheat decoys, UI elements
     */
    private fun cleanScreenText(text: String): String {
        val lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val cleanedLines = lines.filter { line ->
            val lower = line.lowercase()
            // Bỏ các dòng rác
            if (noisePatterns.any { lower.contains(it.lowercase()) }) return@filter false
            // Bỏ dòng chỉ có số (timer, score)
            if (line.matches(Regex("^[\\d\\s:/%]+$"))) return@filter false
            // Bỏ dòng quá ngắn (1-2 ký tự, thường là icon)
            if (line.length <= 2 && !line.matches(Regex("[A-Za-z]+"))) return@filter false
            // Bỏ emoji lines
            if (line.all { it.isWhitespace() || Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) return@filter false
            true
        }
        return cleanedLines.joinToString("\n")
    }

    private fun detectMultipleChoice(lines: List<String>): List<DetectedQuestion>? {
        val questions = mutableListOf<DetectedQuestion>()

        // Pattern cũ: A. / A) / (A)
        val letterOptionPatterns = listOf(
            Regex("""^[A-Da-d][.)]\s*.+"""),
            Regex("""^\([A-Da-d]\)\s*.+"""),
            Regex("""^[A-Da-d]\s*[.:]\s*.+"""),
            Regex("""^[1-4][.)]\s*.+"""),
        )

        // Tìm câu hỏi dạng letter options trước
        var currentQuestion = ""
        val currentOptions = mutableListOf<String>()

        for (line in lines) {
            val isOption = letterOptionPatterns.any { it.matches(line) }
            if (isOption) {
                currentOptions.add(line)
            } else if (currentOptions.isNotEmpty()) {
                if (currentQuestion.isNotEmpty()) {
                    questions.add(DetectedQuestion(
                        type = QuestionType.MULTIPLE_CHOICE,
                        questionText = currentQuestion,
                        options = currentOptions.toList()
                    ))
                }
                currentOptions.clear()
                currentQuestion = line
            } else {
                currentQuestion = if (currentQuestion.isEmpty()) line
                else "$currentQuestion $line"
            }
        }

        if (currentOptions.isNotEmpty() && currentQuestion.isNotEmpty()) {
            questions.add(DetectedQuestion(
                type = QuestionType.MULTIPLE_CHOICE,
                questionText = currentQuestion,
                options = currentOptions.toList()
            ))
        }

        if (questions.isNotEmpty()) return questions

        // EnglishScore pattern: câu hỏi ? rồi 2-4 options plain text
        val questionMarkIndex = lines.indexOfLast { it.endsWith("?") }
        if (questionMarkIndex >= 0) {
            val qText = lines.subList(0, questionMarkIndex + 1).joinToString(" ")
            val opts = lines.subList(questionMarkIndex + 1, lines.size)
                .filter { it.length > 2 && !it.equals("Next", ignoreCase = true) }

            if (opts.size in 2..5) {
                return listOf(DetectedQuestion(
                    type = QuestionType.MULTIPLE_CHOICE,
                    questionText = qText,
                    options = opts
                ))
            }
        }

        // EnglishScore fill-in-blank: câu có dấu ____ với options bên dưới
        val blankLineIndex = lines.indexOfFirst { it.contains("___") || it.contains("____") }
        if (blankLineIndex >= 0) {
            val contextLines = lines.subList(0, blankLineIndex + 1).joinToString(" ")
            val opts = lines.subList(blankLineIndex + 1, lines.size)
                .filter { it.length > 2 && !it.equals("Next", ignoreCase = true) }

            if (opts.size in 2..5) {
                return listOf(DetectedQuestion(
                    type = QuestionType.FILL_IN_BLANK,
                    questionText = contextLines,
                    options = opts
                ))
            }
        }

        return null
    }

    private fun detectSentenceArrangement(lines: List<String>): DetectedQuestion? {
        val fullText = lines.joinToString(" ")

        if (fullText.contains("/")) {
            val parts = fullText.split("/").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 3 && parts.all { it.split(" ").size <= 4 }) {
                return DetectedQuestion(
                    type = QuestionType.SENTENCE_ARRANGEMENT,
                    questionText = "Sắp xếp thành câu hoàn chỉnh: ${parts.joinToString(" / ")}",
                    options = parts,
                    rawText = fullText
                )
            }
        }

        val shortItems = lines.filter { it.split(" ").size <= 3 && it.length < 30 }
        if (shortItems.size >= 4 && shortItems.size.toFloat() / lines.size > 0.5f) {
            return DetectedQuestion(
                type = QuestionType.SENTENCE_ARRANGEMENT,
                questionText = "Sắp xếp thành câu hoàn chỉnh: ${shortItems.joinToString(" / ")}",
                options = shortItems,
                rawText = fullText
            )
        }

        return null
    }

    private fun detectFillInBlank(lines: List<String>): List<DetectedQuestion>? {
        val questions = mutableListOf<DetectedQuestion>()
        val blankPatterns = listOf(
            Regex(""".*_{2,}.*"""),
            Regex(""".*\.\.\.\.+.*"""),
            Regex(""".*\[\.+\].*"""),
            Regex(""".*\(\s*\)\s*.*"""),
        )

        for (line in lines) {
            if (blankPatterns.any { it.matches(line) }) {
                questions.add(DetectedQuestion(
                    type = QuestionType.FILL_IN_BLANK,
                    questionText = line,
                    rawText = line
                ))
            }
        }

        return if (questions.isNotEmpty()) questions else null
    }

    private fun detectTrueFalse(lines: List<String>): List<DetectedQuestion>? {
        val hasTrueFalse = lines.any {
            val lower = it.lowercase()
            lower == "true" || lower == "false" ||
            lower.contains("true or false") || lower.contains("đúng hay sai") ||
            lower.contains("true/false")
        }

        if (!hasTrueFalse) return null

        val questionLines = lines.filter {
            val lower = it.lowercase()
            lower != "true" && lower != "false" && !lower.contains("true or false")
        }

        return listOf(DetectedQuestion(
            type = QuestionType.TRUE_FALSE,
            questionText = questionLines.joinToString(" "),
            options = listOf("True", "False")
        ))
    }

    /**
     * Format câu hỏi thành prompt tối ưu cho EnglishScore
     * CHỈ trả về đáp án ngắn gọn nhất
     */
    fun formatForAI(question: DetectedQuestion): String {
        val systemPrompt = """
YOU ARE AN ENGLISH EXPERT. You are reading text from the EnglishScore app screen.

CRITICAL RULES:
- IGNORE any random/decoy text that doesn't belong to the actual question (anti-cheat traps like "Person 1 and Person 2 working together are a team/band/bunch", timestamps, navigation text).
- Find the REAL question and the REAL answer options.
- Reply with ONLY the exact text of the correct answer option. Nothing else.
- Do NOT explain. Do NOT add any prefix. Just the answer text exactly as shown in the options.

Example correct responses:
"we've been wondering"
"flowers and a card"
"goes"
"True"
""".trimIndent()

        return when (question.type) {
            QuestionType.MULTIPLE_CHOICE -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("QUESTION: ${question.questionText}")
                    appendLine("OPTIONS:")
                    question.options.forEach { appendLine("- $it") }
                    appendLine()
                    appendLine("Reply with ONLY the correct option text:")
                }
            }
            QuestionType.FILL_IN_BLANK -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("FILL IN THE BLANK:")
                    appendLine(question.questionText)
                    if (question.options.isNotEmpty()) {
                        appendLine("OPTIONS:")
                        question.options.forEach { appendLine("- $it") }
                    }
                    appendLine()
                    appendLine("Reply with ONLY the correct answer:")
                }
            }
            QuestionType.SENTENCE_ARRANGEMENT -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("ARRANGE INTO A CORRECT SENTENCE:")
                    appendLine(question.options.joinToString(" / "))
                    appendLine()
                    appendLine("Reply with ONLY the complete correct sentence:")
                }
            }
            QuestionType.TRUE_FALSE -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("TRUE OR FALSE:")
                    appendLine(question.questionText)
                    appendLine()
                    appendLine("Reply with ONLY: True or False")
                }
            }
            QuestionType.MATCHING -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("MATCH THE PAIRS:")
                    appendLine(question.questionText)
                    appendLine()
                    appendLine("Reply with ONLY the correct pairs:")
                }
            }
            QuestionType.IMAGE_BASED, QuestionType.UNKNOWN -> {
                buildString {
                    appendLine(systemPrompt)
                    appendLine()
                    appendLine("SCREEN TEXT:")
                    appendLine(question.questionText)
                    appendLine()
                    appendLine("Reply with ONLY the correct answer:")
                }
            }
        }
    }
}
