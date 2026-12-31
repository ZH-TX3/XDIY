package com.github.avbox.osc.util

/**
 * guard 伪包名实验开关的外部入口。
 *
 * 为什么要它：`KVKeys.GUARD_FAKE_PACKAGE` 在整个仓库里原本只有读、没有写 ——
 * 没有设置页条目、没有长按入口、没有 KV.put 调用点。也就是说「代码已就绪待真机验证」
 * 实际是「代码就绪但打不开」，真机上只能靠手改 MMKV 二进制。
 *
 * 走 intent extra 而不是新增设置页：这是个失败会 SIGKILL 整个进程的实验开关，
 * 不该出现在用户界面里；adb 一行就能切，切完重启进程生效。
 *
 *   adb shell am start -n com.x.diy.tv/com.github.avbox.osc.ui.MainActivity \
 *       --ez guard_fake_package true --ei guard_fake_package_index 1
 *
 * 关掉：
 *   adb shell am start -n com.x.diy.tv/com.github.avbox.osc.ui.MainActivity \
 *       --ez guard_fake_package false
 */
object GuardExperiment {

    const val EXTRA_ENABLE = "guard_fake_package"
    const val EXTRA_INDEX = "guard_fake_package_index"

    /**
     * 把 intent 里带的参数写进 KV。只写「这次真的传了」的那一项 ——
     * 只传 index 时不得把 enable 顺手关掉，反之亦然。
     *
     * @return true 表示写了 KV（调用方据此提示「需重启生效」）
     */
    fun apply(enable: Boolean?, index: Int?): Boolean {
        if (enable == null && index == null) return false
        if (enable != null) KV.put(KVKeys.GUARD_FAKE_PACKAGE, enable)
        if (index != null) KV.put(KVKeys.GUARD_FAKE_PACKAGE_INDEX, index)
        AppLog.i(
            "echo--guard-experiment: enable=" + (enable?.toString() ?: "(unchanged)") +
                " index=" + (index?.toString() ?: "(unchanged)")
        )
        return true
    }
}
