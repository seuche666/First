package de.fernfahrer.fahrtenbuch.sync

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Eigene Sperre des Abgleich-Clients: Verbindungen nur zu Tailscale-Adressen
 * (IPv4 100.64.0.0/10, IPv6 fd7a:115c:a1e0::/48). Namen (z. B. `nas.tailXXXX.ts.net` oder der
 * MagicDNS-Kurzname `nas`) sind erlaubt, wenn sie auf eine Tailscale-Adresse zeigen. So gehen die
 * Daten auch per Klartext-HTTP nur durch den verschlüsselten Tailscale-Tunnel zur eigenen NAS.
 * Die Kartenkacheln (osmdroid) nutzen diesen Client nicht.
 */
class TailscaleGuard(
    /** Nur für Tests: 127.0.0.1/localhost zulassen (nachgebauter Server). */
    private val allowLoopback: Boolean = false,
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : Dns, Interceptor {

    /** Wird geworfen, wenn eine Adresse nicht erlaubt ist. */
    class Blocked(val host: String) : IOException("Keine Tailscale-Adresse: $host")

    fun isAllowed(address: InetAddress): Boolean {
        if (allowLoopback && address.isLoopbackAddress) return true
        val b = address.address
        return when (address) {
            is Inet4Address -> (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64
            is Inet6Address -> (b[0].toInt() and 0xFF) == 0xFD && (b[1].toInt() and 0xFF) == 0x7A &&
                (b[2].toInt() and 0xFF) == 0x11 && (b[3].toInt() and 0xFF) == 0x5C &&
                (b[4].toInt() and 0xFF) == 0xA1 && (b[5].toInt() and 0xFF) == 0xE0
            else -> false
        }
    }

    /** Namensauflösung: nur Tailscale-Adressen werden zurückgegeben. */
    override fun lookup(hostname: String): List<InetAddress> {
        val all = resolver(hostname)
        val allowed = all.filter(::isAllowed)
        if (allowed.isEmpty()) throw Blocked(hostname)
        return allowed
    }

    /** Prüft jede Anfrage: nur http/https und – bei IP-Adressen – nur Tailscale-Bereiche. */
    override fun intercept(chain: Interceptor.Chain): Response {
        check(chain.request().url)
        return chain.proceed(chain.request())
    }

    fun check(url: HttpUrl) {
        if (url.scheme != "http" && url.scheme != "https") throw Blocked(url.host)
        val literal = literalAddress(url.host)
        if (literal != null && !isAllowed(literal)) throw Blocked(url.host)
    }

    companion object {
        /** IP-Adresse, falls [host] eine ist (ohne Namensauflösung), sonst null. */
        fun literalAddress(host: String): InetAddress? {
            val h = host.removePrefix("[").removeSuffix("]")
            val isV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(h)
            val isV6 = h.contains(':') && Regex("""^[0-9a-fA-F:.%]+$""").matches(h)
            return if (isV4 || isV6) runCatching { InetAddress.getByName(h) }.getOrNull() else null
        }

        /**
         * Eingegebene Adresse vereinheitlichen: „100.1.2.3“ → „http://100.1.2.3:8091“
         * (Standard-Port 8091, ohne Schrägstrich am Ende). Null bei ungültiger Eingabe.
         */
        fun normalizeAddress(input: String): String? {
            var text = input.trim().trimEnd('/')
            if (text.isEmpty()) return null
            if (!text.contains("://")) text = "http://$text"
            val url = text.toHttpUrlOrNull() ?: return null
            if (url.scheme != "http" && url.scheme != "https") return null
            val explicitPort = Regex("""^[a-zA-Z]+://(\[[^\]]+\]|[^/:]+):\d+""").containsMatchIn(text)
            val port = if (explicitPort) url.port else DEFAULT_PORT
            val host = if (url.host.contains(':')) "[${url.host}]" else url.host
            return "${url.scheme}://$host:$port"
        }

        const val DEFAULT_PORT = 8091
    }
}
