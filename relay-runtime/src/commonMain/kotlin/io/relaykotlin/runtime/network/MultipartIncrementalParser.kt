package io.relaykotlin.runtime.network

/**
 * Parses standard GraphQL over HTTP `multipart/mixed` incremental delivery streams
 * (`@defer` / `@stream`) into [GraphQLResponse] chunks.
 */
object MultipartIncrementalParser {

    fun parse(body: String, boundary: String = "-"): List<GraphQLResponse> {
        val delimiter = "--$boundary"
        val parts = body.split(delimiter)
        val responses = mutableListOf<GraphQLResponse>()

        for (rawPart in parts) {
            val trimmed = rawPart.trim()
            if (trimmed.isEmpty() || trimmed == "--" || trimmed.startsWith("--")) continue
            // Split HTTP part headers from JSON body (CRLF CRLF or LF LF)
            val separatorIdx = trimmed.indexOf("\r\n\r\n").takeIf { it >= 0 }
                ?: trimmed.indexOf("\n\n").takeIf { it >= 0 }
                ?: continue
            val sepLen = if (trimmed.startsWith("\r\n\r\n", separatorIdx)) 4 else 2
            val jsonBody = trimmed.substring(separatorIdx + sepLen).trim()
            if (jsonBody.startsWith("{")) {
                responses.add(GraphQLJsonCodec.decodeResponse(jsonBody))
            }
        }
        return responses
    }
}
