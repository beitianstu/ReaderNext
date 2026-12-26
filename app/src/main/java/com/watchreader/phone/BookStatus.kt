package com.watchreader.phone

internal enum class BookStatus {
    Unknown, Syncing, Synced, Pending, Error, Downloading, Downloaded, Paused;

    companion object {
        fun afterDownloadCheck(current: BookStatus?, fileExists: Boolean): BookStatus = when {
            current == Downloading -> Downloading
            current == Paused || current == Error -> current
            fileExists -> Downloaded
            else -> Unknown
        }

        fun sync(message: String): BookStatus = when {
            message.contains("失败") || message.contains("不可用") -> Error
            message.startsWith("正在") -> Syncing
            message.contains("待上传") || message.contains("待同步") || message.contains("较新进度") ||
                message.contains("重新同步") -> Pending
            message == "已与番茄同步" || message == "进度已是最新" || message == "已读取云端进度" -> Synced
            else -> Unknown
        }
    }
}
