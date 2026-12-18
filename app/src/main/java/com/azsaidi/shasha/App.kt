package com.azsaidi.shasha

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.azsaidi.shasha.data.AutoTranslate
import com.azsaidi.shasha.data.CatalogCache
import com.azsaidi.shasha.data.Cloud
import com.azsaidi.shasha.data.Connectivity
import com.azsaidi.shasha.data.Downloads
import com.azsaidi.shasha.data.Store
import com.azsaidi.shasha.data.Updater
import com.azsaidi.shasha.data.WatchNext

class App : Application(), coil.ImageLoaderFactory {
    /**
     * Posters are decoded two at a time at most: on a TV's few slow cores, decoding a screenful at
     * once left none for the scrolling itself.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .decoderDispatcher(kotlinx.coroutines.Dispatchers.Default.limitedParallelism(2))
        .fetcherDispatcher(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(6))
        .crossfade(false)
        .build()

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        AutoTranslate.load()
        CatalogCache.init(this)
        Downloads.init(this)
        Connectivity.init(this)
        WatchNext.init(this)
        Cloud.init(this)
        // Whether any screen is on show: a downloaded update installs once the app is left.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) {
                started++
                Updater.inForeground = true
                if (started == 1) Cloud.appShown()
            }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !activity.isChangingConfigurations) {
                    Updater.inForeground = false
                    Cloud.appHidden()
                    Updater.onBackground(this@App)
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
