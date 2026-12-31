package com.x.core

import com.x.feature.wechat.ApiMediaService
import com.x.feature.wechat.FavoriteVoiceFeature
import java.io.File
import java.nio.file.Files

/** 媒体缓存目录清理，供删除模块全部数据时调用，不触碰 AI 缓存目录。 */
object MediaCacheAdmin {
    private val names = listOf(
            ApiMediaService.CACHE_DIRECTORY,
            FavoriteVoiceFeature.CACHE_DIRECTORY)

    fun clear(cacheDir: File) {
        val canonical = cacheDir.canonicalFile
        names.forEach { name ->
            val directory = File(canonical, name)
            if (Files.isSymbolicLink(directory.toPath())) return@forEach
            if (directory.exists()) check(directory.deleteRecursively() && !directory.exists()) { "媒体缓存清除失败" }
        }
        HostMediaCache.clear(cacheDir)
    }
}
