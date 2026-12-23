package com.audiobookshelf.app.server

import com.audiobookshelf.app.data.ServerConnectionConfig
import com.audiobookshelf.app.device.DeviceManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** Marks a request with the server connection it was built for, so its custom headers come from that connection. */
class ServerConnectionTag(val configId: String)

fun Request.Builder.forServerConnection(config: ServerConnectionConfig?): Request.Builder =
        if (config == null) this else tag(ServerConnectionTag::class.java, ServerConnectionTag(config.id))

/**
 * Network interceptor that adds a saved server connection's custom headers to requests sent to that server.
 * It runs on every hop, so a redirect to another host does not receive them.
 */
class CustomHeadersInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val headers = CustomHeaders.forUrl(request.url, request.tag(ServerConnectionTag::class.java)?.configId)
    if (headers.isEmpty()) return chain.proceed(request)

    // The app's own headers win on a case-insensitive name clash
    val present = request.headers.names().mapTo(HashSet()) { it.lowercase() }
    val builder = request.newBuilder()
    headers.forEach { (name, value) ->
      if (present.add(name.lowercase())) builder.addHeader(name, value)
    }
    return chain.proceed(builder.build())
  }
}

/** Custom headers of the saved server connections, for OkHttp and for loaders that cannot use an interceptor. */
object CustomHeaders {
  private val HEADER_NAME = Regex("[!#\$%&'*+\\-.^_`|~0-9A-Za-z]+")

  /** The config's custom headers that OkHttp accepts. Invalid entries are dropped and their values are never logged. */
  fun valid(config: ServerConnectionConfig?): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    config?.customHeaders?.forEach { (name, rawValue) ->
      val value: String? = rawValue // Jackson can leave a null value in the map
      if (value != null && HEADER_NAME.matches(name) && value.all { it == '\t' || it in ' '..'~' }) {
        result[name] = value
      }
    }
    return result
  }

  /** The config that owns [url]: the tagged one if it matches, else the active one, else the first match. */
  fun configFor(url: HttpUrl, configId: String? = null): ServerConnectionConfig? {
    val matching = DeviceManager.deviceData.serverConnectionConfigs.filter { it.matches(url) }
    return matching.firstOrNull { it.id == configId }
            ?: matching.firstOrNull { it.id == DeviceManager.serverConnectionConfigId }
            ?: matching.firstOrNull()
  }

  fun forUrl(url: HttpUrl, configId: String? = null): Map<String, String> = valid(configFor(url, configId))

  /** For loaders that take a URL string (ExoPlayer, Glide). Empty when the URL is not on a saved server. */
  fun forUrl(url: String): Map<String, String> = url.toHttpUrlOrNull()?.let { forUrl(it) } ?: emptyMap()

  /** Same scheme, host, port, and a path under the server's base path. */
  private fun ServerConnectionConfig.matches(url: HttpUrl): Boolean {
    val server = address.toHttpUrlOrNull() ?: return false
    if (server.scheme != url.scheme || server.host != url.host || server.port != url.port) return false
    val base = server.encodedPath.trimEnd('/')
    return base.isEmpty() || url.encodedPath == base || url.encodedPath.startsWith("$base/")
  }
}
