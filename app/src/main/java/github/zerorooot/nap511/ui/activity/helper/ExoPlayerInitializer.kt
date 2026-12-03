package github.zerorooot.nap511.ui.activity.helper

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import github.zerorooot.nap511.data.network.client.VideoErrorInterceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import tv.danmaku.ijk.media.exo2.ExoMediaSourceInterceptListener
import tv.danmaku.ijk.media.exo2.ExoSourceManager
import java.io.File

object ExoPlayerInitializer {

    fun initGSYExoPlayerWithOkHttp(
        prefixEnabled:Boolean=false,
        onPrefixUsed:()->Unit={},
        onHlsUsed:()->Unit={},
        onErrorInterceptor: (url: String, contentType: MediaType, errorBody: String) -> Boolean
    ) {
        val baseClient = OkHttpClient.Builder().addInterceptor(github.zerorooot.nap511.y115.UnifiedLog.network("media"))
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val trusted = req.url.isHttps && (req.url.host == "115.com" || req.url.host.endsWith(".115.com"))
                chain.proceed(if (trusted) req else req.newBuilder().removeHeader("Cookie").build())
            }
            .build()
        val playbackClient=baseClient.newBuilder().apply{
            if(prefixEnabled)addInterceptor(github.zerorooot.nap511.y115.HlsWarmup.interceptor(onHlsUsed))
        }.build()
        val customOkHttpClient = playbackClient.newBuilder()
            .addInterceptor(VideoErrorInterceptor { url, contentType, errorBody ->
                onErrorInterceptor(url, contentType, errorBody)
            })
            .build()

        ExoSourceManager.setExoMediaSourceInterceptListener(object :
            ExoMediaSourceInterceptListener {
            override fun getMediaSource(
                dataSource: String?,
                preview: Boolean,
                cacheEnable: Boolean,
                isLooping: Boolean,
                cacheDir: File?
            ): MediaSource? {
                return null
            }

            @OptIn(UnstableApi::class)
            override fun getHttpDataSourceFactory(
                userAgent: String?,
                listener: TransferListener?,
                connectTimeoutMillis: Int,
                readTimeoutMillis: Int,
                mapHeadData: Map<String?, String?>?,
                allowCrossProtocolRedirects: Boolean
            ): DataSource.Factory {
                fun factory(client:OkHttpClient):OkHttpDataSource.Factory {
                    val result=OkHttpDataSource.Factory(client)
                    if(userAgent!=null)result.setUserAgent(userAgent)
                    if(listener!=null)result.setTransferListener(listener)
                    mapHeadData?.let{
                        result.setDefaultRequestProperties(it.entries.mapNotNull{e->e.key?.let{k->e.value?.let{v->k to v}}}.toMap())
                    }
                    return result
                }
                val normal=factory(customOkHttpClient)
                if(!prefixEnabled)return normal
                val quiet=factory(baseClient.newBuilder().followSslRedirects(false).build())
                return DataSource.Factory { github.zerorooot.nap511.y115.PrefixDataSource(normal,quiet,onPrefixUsed) }
            }

            @OptIn(UnstableApi::class)
            override fun cacheWriteDataSinkFactory(
                cachePath: String?,
                url: String?
            ): DataSink.Factory? {
                return null
            }
        })
    }
}
