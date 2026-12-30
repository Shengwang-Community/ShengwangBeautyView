package cn.shengwang.videobeauty.utils

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * 文件工具类
 * 提供从 assets 拷贝文件、解压 ZIP 文件、删除文件等功能
 */
object FileUtil {
    private const val TAG = "FileUtil"
    private const val BUFFER_SIZE = 8192

    /**
     * 进度回调接口
     * @param progress 进度百分比 (0-100)
     * @param message 进度消息
     */
    fun interface ProgressCallback {
        fun onProgress(progress: Int, message: String)
    }

    /**
     * 获取 assets 文件大小
     * @param context 上下文
     * @param path assets 文件路径
     * @return 文件大小（字节），失败返回 -1
     */
    fun getAssetFileSize(context: Context, path: String): Long = runCatching {
        val startTime = System.currentTimeMillis()
        val size = context.assets.open(path).use { it.available().toLong() }
        val elapsed = System.currentTimeMillis() - startTime
        Log.d(TAG, "getAssetFileSize: $path, size=${size / 1024}KB, time=${elapsed}ms")
        size
    }.getOrDefault(-1L)

    /**
     * 从 assets 目录拷贝文件到目标路径
     * @param context 上下文
     * @param assetsPath assets 中的文件路径
     * @param destPath 目标文件路径
     * @param callback 进度回调（可选）
     * @return 拷贝成功返回 true，失败返回 false
     */
    fun copyFileFromAssets(
        context: Context,
        assetsPath: String,
        destPath: String,
        callback: ProgressCallback? = null
    ): Boolean = runCatching {
        File(destPath).parentFile?.mkdirs()
        val totalSize = context.assets.open(assetsPath).use { it.available().toLong() }
        
        context.assets.open(assetsPath).use { input ->
            FileOutputStream(destPath).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var copied = 0L
                var lastProgress = -1
                
                generateSequence { input.read(buffer).takeIf { it != -1 } }.forEach { len ->
                    output.write(buffer, 0, len)
                    copied += len
                    val progress = (copied * 100 / totalSize).toInt()
                    if (progress != lastProgress) {
                        lastProgress = progress
                        callback?.onProgress(progress, "正在拷贝资源文件...")
                    }
                }
            }
        }
        true
    }.onFailure { Log.e(TAG, "copyFileFromAssets: ${it.message}") }.getOrDefault(false)

    /**
     * 解压 ZIP 文件并显示进度
     * @param zipPath ZIP 文件路径
     * @param destPath 解压目标目录
     * @param callback 进度回调（可选）
     * @param filterOnly 是否只更新滤镜、贴纸和模型目录（用于增量更新）
     * @return 解压成功返回 true，失败返回 false
     */
    fun unzipWithProgress(
        zipPath: String,
        destPath: String,
        callback: ProgressCallback? = null,
        templatesOnly: Boolean = false
    ): Boolean {
        return runCatching {
            // 按中央目录读取，兼容 STORED 空文件携带 data descriptor 的素材包。
            ZipFile(zipPath).use { zip ->
                val total = zip.size()
                check(total > 0) { "ZIP contains no entries: $zipPath" }
                val destination = File(destPath).canonicalFile
                check(destination.isDirectory || destination.mkdirs()) {
                    "Cannot create extraction directory: $destPath"
                }
                val destinationPrefix = destination.path + File.separator
                val entries = zip.entries()
                var count = 0
                var lastProgress = -1
                val buffer = ByteArray(BUFFER_SIZE)

                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name

                    // 模型也随素材包更新；否则升级 APK 后会继续使用缓存中的旧模型。
                    val isModel = name.startsWith("beauty_material_functional/model/")
                    if (!templatesOnly || isTemplateOrConfig(name) || isModel) {
                        val target = File(destination, name).canonicalFile
                        check(target.path.startsWith(destinationPrefix)) {
                            "ZIP entry is outside extraction directory: $name"
                        }
                        if (entry.isDirectory) {
                            check(target.isDirectory || target.mkdirs()) {
                                "Cannot create directory for ZIP entry: $name"
                            }
                        } else {
                            val parent = target.parentFile
                            check(parent != null && (parent.isDirectory || parent.mkdirs())) {
                                "Cannot create parent directory for ZIP entry: $name"
                            }
                            var size = 0L
                            val crc = CRC32()
                            zip.getInputStream(entry).use { input ->
                                FileOutputStream(target).use { out ->
                                    while (true) {
                                        val length = input.read(buffer)
                                        if (length == -1) break
                                        out.write(buffer, 0, length)
                                        crc.update(buffer, 0, length)
                                        size += length
                                    }
                                }
                            }
                            check(size == entry.size && crc.value == entry.crc) {
                                "ZIP entry verification failed: $name, " +
                                    "size=$size/${entry.size}, crc=${crc.value}/${entry.crc}"
                            }
                        }
                    }
                    count++

                    val progress = count * 100 / total
                    if (progress != lastProgress) {
                        lastProgress = progress
                        callback?.onProgress(progress, "正在解压资源文件...")
                    }
                }
                check(count == total) { "ZIP extraction incomplete: $count/$total entries" }
            }
            File(zipPath).delete()
            true
        }.onFailure { Log.e(TAG, "unzipWithProgress: ${it.message}") }.getOrDefault(false)
    }

    private fun isTemplateOrConfig(name: String): Boolean {
        val parts = name.split("/")
        if (parts.size == 2 && parts[0] == "beauty_material_functional" && parts[1] == "config.json") {
            return true
        }
        return parts.size >= 2 && parts[0] == "beauty_material_functional" &&
            (parts[1].startsWith("filter_") ||
                parts[1].startsWith("sticker_") ||
                parts[1].startsWith("beauty_") ||
                parts[1].startsWith("stylemakeup_") ||
                parts[1].startsWith("custommakeup_"))
    }

    /**
     * 递归删除文件或目录
     * @param file 要删除的文件或目录
     */
    fun deleteRecursively(file: File) {
        file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }

    /**
     * 根据前缀删除目录下的文件或文件夹
     * @param dir 目标目录
     * @param prefixes 文件名前缀列表
     */
    fun deleteByPrefix(dir: File, vararg prefixes: String) {
        dir.listFiles()?.filter { f -> prefixes.any { f.name.startsWith(it) } }
            ?.forEach { deleteRecursively(it) }
    }

    /**
     * 从 assets 拷贝 ZIP 文件并解压
     * @param context 上下文
     * @param assetsZip assets 中的 ZIP 文件名
     * @param destDir 目标目录
     * @param callback 进度回调（可选）
     * @return 解压后的目录路径，失败返回 null
     */
    fun copyAndUnzip(
        context: Context,
        assetsZip: String,
        destDir: String,
        callback: ProgressCallback? = null
    ): String? {
        val zipPath = "$destDir/$assetsZip"
        val unzipDir = "$destDir/${assetsZip.substringBeforeLast('.')}"
        
        return runCatching {
            if (!copyFileFromAssets(context, assetsZip, zipPath, callback)) return null
            if (!unzipWithProgress(zipPath, unzipDir, callback)) return null
            unzipDir
        }.onFailure { Log.e(TAG, "copyAndUnzip: ${it.message}") }.getOrNull()
    }
}
