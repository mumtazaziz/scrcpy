package io.github.mumtazaziz.scrcpy.adb

data class HostPort(val host: String, val port: Int) {

    override fun toString() = if (':' in host) "[$host]:$port" else "$host:$port"

    companion object {
        const val DEFAULT_ADB_PORT = 5555

        /** Parse `host`, `host:port`, `ipv6` or `[ipv6]:port`. Return null if invalid, or if the port is required but missing. */
        fun parse(text: String, defaultPort: Int? = DEFAULT_ADB_PORT): HostPort? {
            val input = text.trim()
            val host: String
            val port: String?
            if (input.startsWith("[")) {
                val end = input.indexOf(']')
                if (end < 0) return null
                host = input.substring(1, end)
                val rest = input.substring(end + 1)
                if (rest.isNotEmpty() && !rest.startsWith(":")) return null
                port = if (rest.isEmpty()) null else rest.substring(1)
            } else if (input.count { it == ':' } == 1) {
                host = input.substringBefore(':')
                port = input.substringAfter(':')
            } else {
                host = input
                port = null
            }
            if (host.isEmpty() || host.any { it.isWhitespace() || it == '/' }) return null
            val portNumber = (if (port == null) defaultPort else port.toIntOrNull()) ?: return null
            return if (portNumber in 1..65535) HostPort(host, portNumber) else null
        }
    }
}
