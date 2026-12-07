package com.me.downloader

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.me.downloader.data.download.DownloadRepositoryImpl
import com.me.downloader.data.download.MediaMuxerBridge
import com.me.downloader.data.download.MultiConnectionDownloader
import com.me.downloader.data.extractor.CompositeExtractorRepository
import com.me.downloader.data.extractor.CookieVault
import com.me.downloader.data.extractor.HtmlVideoScraper
import com.me.downloader.data.extractor.MetadataCache
import com.me.downloader.data.extractor.NewPipeDownloaderImpl
import com.me.downloader.data.extractor.ShareLinkResolver
import com.me.downloader.data.extractor.YouTubeExtractor
import com.me.downloader.data.extractor.YtDlpExtractor
import com.me.downloader.data.extractor.YtDlpRuntime
import com.me.downloader.data.local.DownloadDatabase
import com.me.downloader.data.local.SettingsDataStore
import com.me.downloader.data.network.NetworkClientProvider
import com.me.downloader.data.storage.MediaStoreSaver
import com.me.downloader.domain.repository.DownloadRepository
import com.me.downloader.domain.repository.ExtractorRepository
import com.me.downloader.domain.repository.SettingsRepository
import com.me.downloader.flavor.EditionModule
import com.me.downloader.service.DownloadNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.NewPipe

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: DownloadDatabase by lazy {
        Room.databaseBuilder(appContext, DownloadDatabase::class.java, "mydownloader.db")
            .fallbackToDestructiveMigration()
            .build()
    }

    val downloadDao by lazy { database.downloadDao() }
    val settingsRepository: SettingsRepository by lazy { SettingsDataStore(appContext) }
    val metadataCache by lazy { MetadataCache() }

    val extractorRepository: ExtractorRepository by lazy {
        CompositeExtractorRepository(
            youTubeExtractor = YouTubeExtractor(),
            ytDlpExtractor = YtDlpExtractor(
                ensureReady = { YtDlpRuntime.ensureInit(appContext) },
                refreshEngine = { YtDlpRuntime.forceUpdateOnce(appContext) },
                cookiesFile = { CookieVault.decryptedFile(appContext) }
            ),
            metadataCache = metadataCache,
            linkResolver = ShareLinkResolver(NetworkClientProvider.okHttpClient),
            htmlScraper = HtmlVideoScraper(NetworkClientProvider.okHttpClient)
        )
    }

    val downloader: MultiConnectionDownloader by lazy {
        MultiConnectionDownloader(
            client = NetworkClientProvider.downloadClient,
            dao = downloadDao
        )
    }

    val mediaMuxerBridge: MediaMuxerBridge by lazy { EditionModule.createMuxerBridge() }
    val mediaStoreSaver: MediaStoreSaver by lazy { MediaStoreSaver(appContext) }
    val downloadRepository: DownloadRepository by lazy { DownloadRepositoryImpl(appContext, downloadDao) }
}

class MyDownloaderApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        CookieVault.clearPlaintextCache(this)

        DownloadNotificationManager.ensureChannel(this)
        NewPipe.init(NewPipeDownloaderImpl(NetworkClientProvider.okHttpClient))

        appScope.launch {
            runCatching { YtDlpRuntime.ensureInit(this@MyDownloaderApp) }
            EditionModule.init(this@MyDownloaderApp)
            // Keep yt-dlp fresh in the background (at most every 12 hours), without competing with startup.
            delay(15_000)
            runCatching { YtDlpRuntime.updateIfStale(this@MyDownloaderApp) }
        }
    }
}
