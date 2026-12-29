package com.github.avbox.osc.data

import com.github.avbox.osc.bean.VodInfo

interface PlaybackDataPorts {

    fun currentVod(): VodInfo?

    fun isLiveMode(): Boolean

    fun hasAttachedPage(): Boolean

    // 播放保护（防 guard jar 杀进程）：媒体会话是否活跃——前台视频播放、后台音频（含暂停）。
    // 引擎退出播放即释放会话，所以信号会话级精确，不会像「已开始过播放」粘性标志那样
    // 在退出后 60 秒 idle-release 窗口内误拦用户切源。
    fun hasActiveMediaSession(): Boolean

    fun discardStartedContentOf(owners: List<String>)

    fun onProgressKeysCleared(keys: List<String>)
}

object PlaybackPorts {

    @Volatile
    var ports: PlaybackDataPorts? = null
}
