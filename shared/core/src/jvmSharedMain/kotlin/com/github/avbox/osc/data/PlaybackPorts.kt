package com.github.avbox.osc.data

import com.github.avbox.osc.bean.VodInfo

interface PlaybackDataPorts {

    fun currentVod(): VodInfo?

    fun isLiveMode(): Boolean

    fun hasAttachedPage(): Boolean

    // 播放保护（防 guard jar 杀进程）：本次进程内是否已有真正开始过的播放（含后台音频/暂停中）。
    // hasAttachedPage 只覆盖前台播放页，后台音频播放时页面已卸载，需要这个信号兜底。
    fun isPlaybackStarted(): Boolean

    fun discardStartedContentOf(owners: List<String>)

    fun onProgressKeysCleared(keys: List<String>)
}

object PlaybackPorts {

    @Volatile
    var ports: PlaybackDataPorts? = null
}
