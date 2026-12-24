package com.alirezaiyan.vokab.server.ai

/**
 * JSON schemas the provider holds the model's answer to (structured outputs, strict mode: every
 * property is required and nothing else is allowed). The prompts still describe the fields' meaning.
 */
internal object AiSchemas {
    private val string = mapOf("type" to "string")
    private val integer = mapOf("type" to "integer")
    private val boolean = mapOf("type" to "boolean")

    private val correction = arrayOf("original" to string, "corrected" to string, "note" to string)

    // "heard" comes first: the model works out misheard speech before it answers
    val conversationTurn = obj(
        "heard" to string,
        "reply" to string,
        "correction" to nullable(obj(*correction, "spoken" to boolean)),
    )

    val conversationRecap = obj(
        "summary" to string,
        "mistakes" to list(obj(*correction)),
        "newWords" to list(obj("term" to string, "translation" to string)),
        "facts" to list(string),
        "wrongPatterns" to list(obj("pattern" to string, "example" to string, "times" to integer)),
        "rightPatterns" to list(string),
        "level" to string,
        "nextFocus" to string,
    )

    val notificationAdvice = obj(
        "action" to oneOf("send", "pause", "motivate"),
        "intervalDays" to integer,
        "contentHint" to nullable(string),
    )

    val extractedWords = obj("items" to list(obj("term" to string, "translation" to string, "note" to string)))

    val instructionVerdict = obj(
        "verdict" to oneOf("ALLOW", "OFF_TOPIC", "UNSAFE", "INJECTION"),
        "intent" to nullable(string),
        "count" to nullable(integer),
    )

    val rescueVerdicts = obj("verdicts" to list(obj("index" to integer, "pass" to boolean, "reason" to string)))

    private fun obj(vararg properties: Pair<String, Any>): Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to properties.toMap(),
        "required" to properties.map { it.first },
        "additionalProperties" to false,
    )

    private fun list(items: Map<String, Any>) = mapOf("type" to "array", "items" to items)

    private fun nullable(schema: Map<String, Any>) = mapOf("anyOf" to listOf(schema, mapOf("type" to "null")))

    private fun oneOf(vararg values: String) = mapOf("type" to "string", "enum" to values.toList())
}
