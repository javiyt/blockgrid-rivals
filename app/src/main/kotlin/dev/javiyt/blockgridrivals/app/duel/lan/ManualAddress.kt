package dev.javiyt.blockgridrivals.app.duel.lan

/**
 * A manual local address of docs/tasks/T33.md point 1: the joiner
 * types the host's `ip:port` when NSD discovery is blocked but local
 * connectivity is available (AC-3, the manual path).
 *
 * The parser is strict on purpose: an IPv4 dotted quad and a TCP
 * port, nothing else. No DNS resolution, no subnet scanning and no
 * shorthand (the issue's out-of-scope clause: «Do not use cloud
 * services, subnet scanning nor change the router settings»);
 * garbage is rejected, never guessed.
 */
data class ManualAddress(val host: String, val port: Int) {

    /** The canonical `host:port` form shown to the user and logged. */
    override fun toString(): String = "$host:$port"

    companion object {

        /**
         * Parses [text] into a [ManualAddress]; `null` when the text
         * is not exactly one IPv4 dotted quad, one optional
         * surrounding whitespace and a port in `[1, 65535]`.
         * Leading zeros, octets above 255, empty octets, hostnames,
         * IPv6 and missing ports are all rejected.
         */
        fun parse(text: String): ManualAddress? {
            val trimmed = text.trim()
            val separator = trimmed.lastIndexOf(':')
            if (separator <= 0 || separator == trimmed.length - 1) return null
            val host = trimmed.substring(0, separator)
            val portText = trimmed.substring(separator + 1)
            if (!parseIpv4(host)) return null
            val port = portText.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            // Reject a second separator hiding inside the host part.
            if (host.contains(':')) return null
            return ManualAddress(host, port)
        }

        /** True when [text] is an IPv4 dotted quad with octets in 0..255. */
        private fun parseIpv4(text: String): Boolean {
            if (text.isEmpty() || text.length > 15) return false
            val octets = text.split('.')
            if (octets.size != 4) return false
            return octets.all { part ->
                part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } &&
                    // No leading zeros: «01» and «001» are not canonical.
                    (part.length == 1 || part.first() != '0') &&
                    part.toIntOrNull()?.let { it in 0..255 } == true
            }
        }
    }
}