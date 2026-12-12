package com.deniscerri.ytdl.util

internal object StudioNetworkFailure {
    private val connectionErrors = Regex(
        """proxyerror|proxy error|proxy authentication|unable to connect to proxy|""" +
            """temporary failure in name resolution|name or service not known|""" +
            """failed to resolve|nodename nor servname|no address associated with hostname|""" +
            """unknownhostexception|[a-z]*connecttimeouterror|sockettimeoutexception|""" +
            """connection (?:refused|reset|timed out)|connect(?:ion)? timeout|""" +
            """network is unreachable|no route to host|getaddrinfo failed|""" +
            """remote end closed connection|http error 407""",
        RegexOption.IGNORE_CASE
    )

    fun isConnectionError(message: String?): Boolean =
        message?.let(connectionErrors::containsMatchIn) == true
}
