package local.coffret.android

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Websites' icons, from the vault server's own icon service. In memory only, so no list of sites is kept. */
object Icons {
    private class Found(val image: ImageBitmap?)

    private val cache = LruCache<String, Found>(300)
    private val few = Semaphore(4)

    fun cached(host: String): ImageBitmap? = cache[host]?.image

    suspend fun load(host: String): ImageBitmap? {
        cache[host]?.let { return it.image }
        return few.withPermit {
            cache[host]?.let { return it.image }
            // Not reached: ask again next time
            val bytes = Hub.icon(host) ?: return null
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            val image = if (size.outWidth in 1..1024 && size.outHeight in 1..1024) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() else null
            cache.put(host, Found(image))
            image
        }
    }

    fun clear() = cache.evictAll()
}
