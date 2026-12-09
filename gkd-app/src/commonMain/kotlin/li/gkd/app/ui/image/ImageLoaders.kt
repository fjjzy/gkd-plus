package li.gkd.app.ui.image

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

object ImageLoaders {
    private val sharedOkHttpClientLazy = lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun evictIdleConnections() {
        if (sharedOkHttpClientLazy.isInitialized()) {
            sharedOkHttpClientLazy.value.connectionPool.evictAll()
        }
    }

    fun create(
        context: PlatformContext,
        cache: File,
        components: ComponentRegistry.Builder.() -> Unit = {},
    ) =
        ImageLoader.Builder(context)
            .memoryCache {
                // 单进程架构下 UI 与常驻无障碍服务共享堆内存，限制图片内存缓存为 8% 避免常驻膨胀
                MemoryCache.Builder().maxSizePercent(context, 0.08).build()
            }
            .diskCache {
                DiskCache.Builder().directory(cache.toOkioPath()).maxSizePercent(0.1).build()
            }
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { sharedOkHttpClientLazy.value },
                    ),
                )
                components()
            }
            .build()
}
