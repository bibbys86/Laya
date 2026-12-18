package com.music.laya.ui

import com.music.laya.data.settings.IosCustomization

internal object AndroidCacheCleaner {
    fun clearIfDue() {
        if (IosCustomization.shouldClearCacheAtLaunch(System.currentTimeMillis())) {
            AndroidSettingsHost.clearCaches(notify = false)
        }
    }
}
