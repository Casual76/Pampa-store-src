package com.pampa.store.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun iconAllowed(url: String): Boolean = runCatching {
    val uri = URI(url)
    url.length <= 2048 && uri.scheme == "https" && uri.host in setOf("github.com", "raw.githubusercontent.com") &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443)
}.getOrDefault(false)

private const val MAX_ICON = 256 * 1024

private fun loadIcon(context: Context, url: String): Bitmap? {
    val network = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return null
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
    var next = url
    repeat(5) {
        if (!iconAllowed(next)) return null
        val uri = URI(next)
        val request = uri.toURL().openConnection() as HttpsURLConnection
        try {
            request.instanceFollowRedirects = false
            request.connectTimeout = 4000
            request.readTimeout = 4000
            when (request.responseCode) {
                301, 302, 303, 307, 308 -> next = uri.resolve(request.getHeaderField("Location") ?: return null).toString()
                200 -> {
                    if (request.contentLengthLong > MAX_ICON) return null
                    val bytes = request.inputStream.use { it.readNBytes(MAX_ICON + 1) }
                    if (bytes.size > MAX_ICON) return null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024) return null
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = maxOf(1, bounds.outWidth / 96) })
                }
                else -> return null
            }
        } finally {
            request.disconnect()
        }
    }
    return null
}

@Composable
internal fun CatalogIcon(name: String, url: String) {
    val context = LocalContext.current
    val image by produceState<Bitmap?>(null, url) {
        value = null
        if (url.isNotBlank()) value = withContext(Dispatchers.IO) {
            runCatching { loadIcon(context, url) }.getOrNull()
        }
    }
    Box(Modifier.size(FluidWearDimens.RowArtwork).clip(CircleShape)
        .background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap == null) Text(name.take(1), color = MaterialTheme.colorScheme.onPrimaryContainer)
        else Image(bitmap.asImageBitmap(), contentDescription = null)
    }
}
