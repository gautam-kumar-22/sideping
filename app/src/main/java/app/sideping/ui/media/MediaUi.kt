package app.sideping.ui.media

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.core.media.MediaLimits
import app.sideping.core.messaging.MessageStore
import app.sideping.core.profile.ProfilePhotos
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Decoded images for the UI, cached by content so lists don't re-decrypt and re-decode. */
@Singleton
class ImageCache @Inject constructor(
    private val photos: ProfilePhotos,
    private val messages: MessageStore,
) {
    val avatarHashes: StateFlow<Map<String, String>> =
        photos.hashes.stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.Eagerly, emptyMap())

    private val cache = LruCache<String, ImageBitmap>(64)

    suspend fun avatar(fingerprint: String, hash: String): ImageBitmap? =
        cached("a:$hash") { photos.load(fingerprint) }

    suspend fun photo(messageId: String, maxDimension: Int): ImageBitmap? =
        cached("p:$messageId:$maxDimension") { messages.attachment(messageId) }

    private suspend fun cached(key: String, load: suspend () -> ByteArray?): ImageBitmap? {
        cache.get(key)?.let { return it }
        val bytes = load() ?: return null
        val maxDimension = key.substringAfterLast(':').toIntOrNull() ?: MediaLimits.AVATAR_DIMENSION
        val bitmap = withContext(Dispatchers.Default) { decode(bytes, maxDimension) } ?: return null
        cache.put(key, bitmap)
        return bitmap
    }

    private fun decode(bytes: ByteArray, maxDimension: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MediaEntryPoint {
    fun imageCache(): ImageCache
}

@Composable
private fun imageCache(): ImageCache {
    val context = LocalContext.current.applicationContext
    return remember { EntryPointAccessors.fromApplication(context, MediaEntryPoint::class.java).imageCache() }
}

/** Round profile picture, falling back to the first letter of [name]. */
@Composable
fun Avatar(fingerprint: String?, name: String, size: Dp = 40.dp, modifier: Modifier = Modifier) {
    val cache = imageCache()
    val hashes by cache.avatarHashes.collectAsStateWithLifecycle()
    val hash = fingerprint?.let { hashes[it] }
    val image by produceState<ImageBitmap?>(null, fingerprint, hash) {
        value = if (fingerprint != null && hash != null) cache.avatar(fingerprint, hash) else null
    }
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, contentDescription = "$name's photo", contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Text(
                name.firstOrNull()?.uppercase() ?: "?",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = (size.value * 0.42f).sp,
            )
        }
    }
}

/** A photo from a message, decoded at most [maxDimension] px on its longest side. */
@Composable
fun MessagePhoto(messageId: String, maxDimension: Int, content: @Composable (ImageBitmap?) -> Unit) {
    val cache = imageCache()
    val image by produceState<ImageBitmap?>(null, messageId, maxDimension) { value = cache.photo(messageId, maxDimension) }
    content(image)
}

/** Reads a picked image, refusing anything over [MediaLimits.SOURCE_MAX_BYTES]. */
suspend fun readPickedImage(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MediaLimits.SOURCE_MAX_BYTES) return@use null
            }
            out.toByteArray()
        }
    }.getOrNull()
}
