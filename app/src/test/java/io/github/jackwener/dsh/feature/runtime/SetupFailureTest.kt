package io.github.jackwener.dsh.feature.runtime

import org.junit.Assert.*
import org.junit.Test

class SetupFailureTest {
    @Test fun signalWithoutAssumingDevice() {
        val text = setupFailure("Python 离线安装失败\nproot info: vpid 1: terminated with signal 11", true)
        assertTrue("可能" in text && "继续安装" in text && "proot" !in text)
        assertFalse("鸿蒙" in setupFailure("signal 110", false))
    }
    @Test fun actionableMessages() {
        assertTrue("1.5 GB" in setupFailure("Linux 运行环境安装空间不足", false))
        assertTrue("检查网络" in setupFailure("无法从 GitHub 下载", false))
        assertFalse("继续安装" in setupFailure("镜像完整性校验失败", true))
        assertFalse("继续安装" in setupFailure("Python 离线安装超时", false))
    }
}
