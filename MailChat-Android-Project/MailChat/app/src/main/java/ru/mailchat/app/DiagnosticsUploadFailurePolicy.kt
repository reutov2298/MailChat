package ru.mailchat.app

/** Converts upload exceptions into stable, non-secret diagnostic categories. */
internal object DiagnosticsUploadFailurePolicy {
    data class Failure(val httpCode: Int?, val category: String)

    private val httpCodePattern = Regex("""GitHub(?: verification)? HTTP (\\d{3})""", RegexOption.IGNORE_CASE)

    fun classify(message: String): Failure {
        val code = httpCodePattern.find(message)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (code != null) {
            val lower = message.lowercase()
            val category = when {
                code == 401 -> "AUTHENTICATION"
                code == 429 || (code == 403 && ("rate limit" in lower || "secondary rate" in lower || "abuse detection" in lower)) -> "RATE_LIMIT"
                code == 403 -> "FORBIDDEN"
                code == 404 -> "REPOSITORY_OR_PATH"
                code == 409 || code == 422 -> "CONTENTS_CONFLICT"
                code in 500..599 -> "GITHUB_SERVER"
                else -> "HTTP_ERROR"
            }
            return Failure(code, category)
        }
        val lower = message.lowercase()
        val category = if (
            "timeout" in lower || "timed out" in lower ||
            "unable to resolve host" in lower || "connection" in lower ||
            "network is unreachable" in lower
        ) "NETWORK" else "IO_OR_OTHER"
        return Failure(null, category)
    }
}
