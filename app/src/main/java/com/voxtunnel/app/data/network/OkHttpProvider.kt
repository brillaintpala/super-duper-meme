package com.voxtunnel.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.voxtunnel.app.data.model.AppSettings
import com.voxtunnel.app.data.model.ProxyType
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class OfflineModeException(message: String = "Offline Mode is ON. Network request blocked.") : IOException(message)
class WifiOnlyException(message: String = "Wi-Fi Only Downloads is ON. Connect to Wi-Fi or turn it off in Settings.") : IOException(message)

class OkHttpProvider(
    private val context: Context? = null,
    val tracker: NetworkRequestTracker = NetworkRequestTracker()
) {
    fun buildClient(settings: AppSettings, forStreaming: Boolean = false): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(if (forStreaming) 30 else 60, TimeUnit.SECONDS)
            .readTimeout(if (forStreaming) 0 else 120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(!settings.strictSingleRequest && !forStreaming)

        // Hard offline-mode gate at the OkHttp interceptor layer so no library can leak traffic.
        builder.addInterceptor { chain ->
            if (settings.offlineMode) throw OfflineModeException()
            chain.proceed(chain.request())
        }

        if (settings.proxyEnabled && settings.proxyHost.isNotBlank() && settings.proxyPort in 1..65535) {
            val type = when (settings.proxyType) {
                ProxyType.HTTP -> Proxy.Type.HTTP
                ProxyType.SOCKS5 -> Proxy.Type.SOCKS
            }
            val proxy = Proxy(type, InetSocketAddress(settings.proxyHost.trim(), settings.proxyPort))
            builder.proxy(proxy)

            if (settings.proxyUsername.isNotBlank()) {
                if (settings.proxyType == ProxyType.HTTP) {
                    builder.proxyAuthenticator { _, response ->
                        val cred = Credentials.basic(settings.proxyUsername, settings.proxyPassword)
                        response.request.newBuilder()
                            .header("Proxy-Authorization", cred)
                            .build()
                    }
                } else {
                    Authenticator.setDefault(object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication {
                            return PasswordAuthentication(
                                settings.proxyUsername,
                                settings.proxyPassword.toCharArray()
                            )
                        }
                    })
                }
            }
        }
        return builder.build()
    }

    fun applyStreamRelay(originalUrl: String, settings: AppSettings): String {
        if (!settings.customStreamRelayEnabled) return originalUrl
        val tpl = settings.customStreamRelayTemplate.trim()
        if (tpl.isEmpty()) return originalUrl
        val encoded = URLEncoder.encode(originalUrl, "UTF-8")
        return if (tpl.contains("{url}")) {
            tpl.replace("{url}", encoded)
        } else {
            tpl.trimEnd('/') + "/" + encoded
        }
    }

    fun checkDownloadAllowed(settings: AppSettings) {
        if (settings.offlineMode) throw OfflineModeException()
        if (settings.wifiOnlyDownloads && context != null && !isOnWifi(context)) {
            throw WifiOnlyException()
        }
    }

    private fun isOnWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
