package com.freetime.app.data.network

import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSession
import okhttp3.OkHttpClient

/**
 * Builds OkHttpClient / SSLSocket instances that verify the FreeTime self-signed
 * certificate against the peer hostname (SAN entries first, CN as fallback).
 */
object SecureHttpClientFactory {

    private val hostnameVerifier = HostnameVerifier { hostname, session ->
        val first = session.peerCertificates.firstOrNull()
        verifyHostname(hostname, first as? X509Certificate)
    }

    val verifier: HostnameVerifier get() = hostnameVerifier

    fun okHttpClient(
        connectTimeoutSeconds: Long = 30,
        readTimeoutSeconds: Long = 30,
        writeTimeoutSeconds: Long = 30
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
        .hostnameVerifier(hostnameVerifier)
        .build()

    /** Opens a TLS socket to [host]:[port] and rejects it if the cert is not for that host. */
    fun sslSocket(host: String, port: Int, connectTimeoutMs: Int): SSLSocket {
        val socket = SSLContext.getDefault().socketFactory.createSocket() as SSLSocket
        val params: SSLParameters = socket.sslParameters
        // endpoint identification is done manually below against the cert SAN/CN
        params.endpointIdentificationAlgorithm = ""
        params.serverNames = listOf(SNIHostName(host))
        socket.sslParameters = params
        socket.enabledProtocols = arrayOf("TLSv1.2", "TLSv1.3")
        socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket.startHandshake()

        val first = socket.session.peerCertificates.firstOrNull()
        if (!verifyHostname(host, first as? X509Certificate)) {
            socket.close()
            throw java.net.UnknownHostException("CN does not match $host")
        }
        return socket
    }

    private fun verifyHostname(hostname: String, cert: X509Certificate?): Boolean {
        if (cert == null) return false
        val sanNames = subjectAltNames(cert)
        if (sanNames.isNotEmpty()) return matchHost(hostname, sanNames)
        val cn = commonName(cert) ?: return false
        return matchHost(hostname, listOf(cn))
    }

    private fun subjectAltNames(cert: X509Certificate): List<String> {
        val names = mutableListOf<String>()
        val sans = try {
            cert.subjectAlternativeNames
        } catch (e: Exception) {
            null
        } ?: return names
        for (entry in sans) {
            if (entry != null && entry.size == 2 && entry[0] == 2 && entry[1] is String) {
                @Suppress("UNCHECKED_CAST")
                names.add(entry[1] as String)
            }
        }
        return names
    }

    private fun commonName(cert: X509Certificate): String? {
        val dn = cert.subjectX500Principal.name
        val start = dn.indexOf("CN=", startIndex = 0)
        if (start < 0) return null
        val end = dn.indexOf(',', startIndex = start)
        return dn.substring(start + 3, if (end < 0) dn.length else end).trim()
    }

    private fun matchHost(hostname: String, allowed: List<String>): Boolean {
        val host = hostname.lowercase(Locale.ROOT).trimEnd('.')
        for (pattern in allowed) {
            val p = pattern.lowercase(Locale.ROOT).trimEnd('.')
            if (p == host) return true
            if (p.startsWith("*.") && host.length > p.length - 2) {
                // "*.example.com" -> match "a.example.com" but not "example.com"
                if (host.endsWith(p.substring(1))) return true
            }
        }
        return false
    }
}
