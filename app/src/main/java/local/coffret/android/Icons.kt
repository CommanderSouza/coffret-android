package local.coffret.android

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import local.coffret.core.Crypto
import local.coffret.core.SymKey
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Websites' icons, from the vault server's own icon service. Kept on the phone so they need not be fetched
 * at every start, but sealed with the vault's key, under names made from the site with that key: with the
 * vault locked, they tell nothing about which sites it holds. Renewed after [MAX_AGE]; gone at log out.
 */
object Icons {
    private class Found(val image: ImageBitmap?)

    private const val MAX_AGE = 30L * 24 * 60 * 60 * 1000

    private val cache = LruCache<String, Found>(300)
    private val few = Semaphore(4)

    fun cached(host: String): ImageBitmap? = cache[host]?.image

    suspend fun load(host: String): ImageBitmap? {
        cache[host]?.let { return it.image }
        return few.withPermit {
            cache[host]?.let { return it.image }
            val key = Hub.iconKey() ?: return null
            val file = File(Hub.iconDir, name(host, key))
            val kept = withContext(Dispatchers.IO) { read(file, key) }
            val fresh = kept != null && System.currentTimeMillis() - file.lastModified() < MAX_AGE
            // Not reached and none kept: ask again next time
            val bytes = (if (fresh) kept else Hub.icon(host)?.also { withContext(Dispatchers.IO) { write(file, it, key) } } ?: kept)
                ?: return null
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            val image = if (size.outWidth in 1..1024 && size.outHeight in 1..1024) BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() else null
            cache.put(host, Found(image))
            image
        }
    }

    fun clear() = cache.evictAll()

    private fun name(host: String, key: SymKey): String = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key.mac, "HmacSHA256"))
        doFinal("icon:$host".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun read(file: File, key: SymKey): ByteArray? = try {
        if (file.exists()) Crypto.decrypt(file.readText(), key) else null
    } catch (_: Exception) {
        // Damaged, or sealed with another account's key
        file.delete()
        null
    }

    private fun write(file: File, bytes: ByteArray, key: SymKey) {
        try {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(Crypto.encrypt(bytes, key))
            if (!part.renameTo(file)) part.delete()
        } catch (_: Exception) {
            // Only a cache: the icon is fetched again next time
        }
    }
}
