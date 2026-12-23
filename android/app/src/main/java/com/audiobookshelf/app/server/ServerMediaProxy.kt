package com.audiobookshelf.app.server

import android.net.Uri
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.audiobookshelf.app.device.DeviceManager
import com.getcapacitor.Bridge
import com.getcapacitor.BridgeWebViewClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Capacitor's WebView client, plus `http://localhost/_abs_server_/...` served from the active server.
 * <img> and WebView requests cannot send custom headers, so the frontend uses that prefix for server media.
 */
class ServerMediaProxyClient(bridge: Bridge) : BridgeWebViewClient(bridge) {
  override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
    val url = request.url
    val isProxyRequest = url.scheme == "http" && url.host == "localhost" && url.port == -1 &&
            url.encodedPath?.startsWith("${ServerMediaProxy.PREFIX}/") == true
    return if (isProxyRequest) ServerMediaProxy.handle(request) else super.shouldInterceptRequest(view, request)
  }
}

object ServerMediaProxy {
  const val PREFIX = "/_abs_server_"
  private const val TAG = "ServerMediaProxy"
  // The WebView applies a Range request to an intercepted stream itself, so the proxy always serves the whole file.
  private val FORWARDED_REQUEST_HEADERS = listOf("Accept")
  private val KEPT_RESPONSE_HEADERS = listOf("Content-Length", "Cache-Control", "ETag")

  // One client for all proxied requests. The interceptor adds custom headers only on the server address,
  // and OkHttp drops Authorization when a redirect goes to another host.
  private val client = OkHttpClient.Builder()
          .addNetworkInterceptor(CustomHeadersInterceptor())
          .connectTimeout(30, TimeUnit.SECONDS)
          .readTimeout(60, TimeUnit.SECONDS)
          .writeTimeout(60, TimeUnit.SECONDS)
          .build()

  fun handle(request: WebResourceRequest): WebResourceResponse {
    val method = request.method
    if (method != "GET" && method != "HEAD") return plain(405, "Method Not Allowed")
    val config = DeviceManager.serverConnectionConfig ?: return plain(502, "Bad Gateway")
    val target = targetUrl(config.address, request.url) ?: return plain(400, "Bad Request")

    return try {
      val builder = Request.Builder()
              .url(target)
              .header("Authorization", "Bearer ${config.token}")
              .forServerConnection(config)
      if (method == "HEAD") builder.head() else builder.get()
      val requestHeaders = request.requestHeaders.orEmpty()
      for (name in FORWARDED_REQUEST_HEADERS) {
        requestHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.let { builder.header(name, it.value) }
      }
      val response = client.newCall(builder.build()).execute()
      try {
        toWebResponse(response)
      } catch (e: Exception) {
        response.close()
        throw e
      }
    } catch (e: Exception) {
      Log.w(TAG, "Server media request failed: ${e.javaClass.simpleName}")
      plain(502, "Bad Gateway")
    }
  }

  /** The server URL for [requestUrl]: its path and query after the prefix, on [serverAddress]. Null if it would leave the server address. */
  private fun targetUrl(serverAddress: String, requestUrl: Uri): HttpUrl? {
    val server = serverAddress.toHttpUrlOrNull() ?: return null
    val path = requestUrl.encodedPath?.removePrefix(PREFIX) ?: return null
    if (!path.startsWith("/") || path.startsWith("//") || path.contains('\\')) return null
    val query = requestUrl.encodedQuery?.let { "?$it" }.orEmpty()
    val target = "${server.toString().trimEnd('/')}$path$query".toHttpUrlOrNull() ?: return null

    val base = server.encodedPath.trimEnd('/')
    val inside = target.scheme == server.scheme && target.host == server.host && target.port == server.port &&
            (base.isEmpty() || target.encodedPath == base || target.encodedPath.startsWith("$base/"))
    return target.takeIf { inside }
  }

  /** Streams the server response. The body is closed when the WebView closes the stream. */
  private fun toWebResponse(response: Response): WebResourceResponse {
    val code = response.code
    // WebResourceResponse cannot carry a redirect; OkHttp already followed the ones it could
    if (code in 300..399) {
      response.close()
      return plain(502, "Bad Gateway")
    }

    val contentType = response.header("Content-Type")
    val mimeType = contentType?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "application/octet-stream"
    val encoding = contentType?.split(';')?.drop(1)
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"')?.ifEmpty { null }

    val headers = HashMap<String, String>()
    for (name in KEPT_RESPONSE_HEADERS) {
      response.header(name)?.let { headers[name] = it }
    }
    // OkHttp decodes gzip itself; a decoded body does not have the server's Content-Length
    if (response.networkResponse?.header("Content-Encoding")?.equals("gzip", ignoreCase = true) == true) {
      headers.remove("Content-Length")
    }

    val body: InputStream = if (response.request.method == "HEAD") {
      response.close()
      ByteArrayInputStream(ByteArray(0))
    } else {
      response.body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
    }
    val reason = response.message.ifBlank { if (code in 200..299) "OK" else "Status $code" }
    return WebResourceResponse(mimeType, encoding, code, reason, headers, body)
  }

  private fun plain(code: Int, reason: String): WebResourceResponse =
          WebResourceResponse("text/plain", "UTF-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
}
