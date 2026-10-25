package com.watchreader.phone

import com.watchreader.fanqie.PluginErrors
import org.junit.Assert.*
import org.junit.Test

class PluginErrorsTest {
    @Test fun networkFailuresAreCategorizedWithoutLeakingExceptionDetails() {
        val secret = "secret-token-in-url"
        val errors = listOf(
            java.net.SocketTimeoutException(secret) to "超时",
            java.net.UnknownHostException(secret) to "域名解析",
            javax.net.ssl.SSLHandshakeException(secret) to "安全连接",
            java.net.ConnectException(secret) to "网络连接失败",
            java.net.SocketException(secret) to "网络连接已中断",
        )
        errors.forEach { (error, category) ->
            val label = PluginErrors.message(error)
            assertTrue(label.contains(category))
            assertFalse(label.contains(secret))
            assertTrue(label.contains("账号已保留"))
        }
    }
    @Test fun explicitLoginErrorsRemainDistinctFromNetworkFailures() {
        assertEquals("登录已失效，请重新导入 Cookie", PluginErrors.message(Exception("登录已失效，请重新导入 Cookie")))
        assertEquals("番茄接口错误 123", PluginErrors.message(Exception("番茄接口错误 123")))
        assertFalse(PluginErrors.message(Exception("sensitive request details")).contains("sensitive"))
    }
}
