package com.audiobookshelf.app.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.audiobookshelf.app.BuildConfig
import com.audiobookshelf.app.R
import com.audiobookshelf.app.server.CustomHeaders
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "CoverImageLoader"

/**
 * Glide model for [uri]. On a saved server with custom headers, an http(s) uri becomes a GlideUrl carrying them;
 * otherwise the uri itself.
 */
fun coverModel(uri: Uri): Any {
  val scheme = uri.scheme
  if (scheme != "http" && scheme != "https") return uri
  val url = uri.toString()
  val headers = CustomHeaders.forUrl(url)
  if (headers.isEmpty()) return uri
  val lazyHeaders = LazyHeaders.Builder()
  headers.forEach { (name, value) -> lazyHeaders.addHeader(name, value) }
  return GlideUrl(url, lazyHeaders.build())
}

/** Loads [uri] as a bitmap via Glide, falling back to the app icon if the load fails. */
suspend fun resolveUriAsBitmap(context: Context, uri: Uri): Bitmap? {
  return withContext(Dispatchers.IO) {
    try {
      Glide.with(context)
        .asBitmap()
        .load(coverModel(uri))
        .placeholder(R.drawable.icon)
        .error(R.drawable.icon)
        .submit()
        .get()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to load cover bitmap for uri: $uri", e)

      Glide.with(context)
        .asBitmap()
        .load(Uri.parse("android.resource://${BuildConfig.APPLICATION_ID}/" + R.drawable.icon))
        .submit()
        .get()
    }
  }
}
