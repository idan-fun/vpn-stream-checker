package com.streamchecker.vpn.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.streamchecker.vpn.model.ExitIpInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ExitIpChecker(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(3200, TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .retryOnConnectionFailure(false)
        .build()
) {

    fun evictConnections() {
        try {
            client.connectionPool.evictAll()
        } catch (_: Exception) {
        }
    }

    fun isVpnTransportActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    suspend fun fetchExitIp(): ExitIpInfo? = withContext(Dispatchers.IO) {
        evictConnections()
        fetchFromIpInfo() ?: fetchFromIpify() ?: fetchFromIfconfig()
    }

    private fun fetchFromIpInfo(): ExitIpInfo? {
        return try {
            val req = Request.Builder()
                .url("https://ipinfo.io/json")
                .header("Accept", "application/json")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val ip = json.optString("ip", "").takeIf { it.isNotBlank() } ?: return null
                ExitIpInfo(
                    ip = ip,
                    country = json.optString("country", "").takeIf { it.isNotBlank() },
                    city = json.optString("city", "").takeIf { it.isNotBlank() },
                    org = json.optString("org", "").takeIf { it.isNotBlank() }
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromIpify(): ExitIpInfo? {
        return try {
            val req = Request.Builder()
                .url("https://api.ipify.org?format=json")
                .header("Accept", "application/json")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val ip = json.optString("ip", "").takeIf { it.isNotBlank() } ?: return null
                ExitIpInfo(ip = ip)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromIfconfig(): ExitIpInfo? {
        return try {
            val req = Request.Builder()
                .url("https://ifconfig.co/json")
                .header("Accept", "application/json")
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val ip = json.optString("ip", "").takeIf { it.isNotBlank() } ?: return null
                ExitIpInfo(
                    ip = ip,
                    country = json.optString("country_iso", "").takeIf { it.isNotBlank() },
                    city = json.optString("city", "").takeIf { it.isNotBlank() }
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}
