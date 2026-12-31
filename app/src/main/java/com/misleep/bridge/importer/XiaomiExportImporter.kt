package com.misleep.bridge.importer

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import java.io.File

class XiaomiImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

object XiaomiImportSummaryStore {
    private const val FILE_NAME = "mi_import_summary.json"
    private val gson = Gson()

    fun save(context: Context, summary: XiaomiImportSummary) {
        File(context.filesDir, FILE_NAME).writeText(gson.toJson(summary))
    }

    fun load(context: Context): XiaomiImportSummary? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return try {
            gson.fromJson(file.readText(), XiaomiImportSummary::class.java)
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Local-only importer for the password-protected Mi Fitness account copy.
 * The archive password is never stored or logged; it is copied into a
 * temporary char[] and cleared immediately after extraction.
 */
class XiaomiExportImporter(private val context: Context) {

    fun importArchive(uri: Uri, password: String, sourceName: String): XiaomiImportSummary {
        val tempZip = File(context.cacheDir, "mi_export_upload.zip")
        val destination = File(context.filesDir, "mi_exports/current")
        val passwordChars = password.toCharArray()
        try {
            copyUriToFile(uri, tempZip)
            if (destination.exists()) destination.deleteRecursively()
            if (!destination.mkdirs() && !destination.exists()) {
                throw XiaomiImportException("无法创建本地解包目录")
            }

            val zip = ZipFile(tempZip)
            val encrypted = try {
                zip.isEncrypted
            } catch (t: Throwable) {
                throw XiaomiImportException("无法读取 ZIP 结构：${t.message}", t)
            }
            if (encrypted && passwordChars.isEmpty()) {
                throw XiaomiImportException("这个 ZIP 已加密，请输入小米提供的导出密码")
            }
            val headers = try {
                zip.fileHeaders
            } catch (t: Throwable) {
                throw XiaomiImportException("无法读取 ZIP 目录：${t.message}", t)
            }
            if (headers.isEmpty()) {
                throw XiaomiImportException("ZIP 中没有文件")
            }
            for (header in headers) {
                val name = header.fileName
                if (name.startsWith("/") || name.startsWith("\\") ||
                    name.contains("..") || name.contains("\\")
                ) {
                    throw XiaomiImportException("ZIP 内含不安全的路径：$name")
                }
            }
            if (encrypted) {
                zip.setPassword(passwordChars)
            }
            try {
                zip.extractAll(destination.absolutePath)
            } catch (t: ZipException) {
                throw XiaomiImportException("解包失败：密码不正确或 ZIP 损坏", t)
            }

            val summary = XiaomiFitnessCsvParser.parse(destination, sourceName)
            XiaomiImportSummaryStore.save(context, summary)
            return summary
        } catch (t: XiaomiImportException) {
            if (destination.exists()) destination.deleteRecursively()
            throw t
        } catch (t: Throwable) {
            if (destination.exists()) destination.deleteRecursively()
            throw XiaomiImportException("导入失败：${t.message ?: t.javaClass.simpleName}", t)
        } finally {
            passwordChars.fill('\u0000')
            tempZip.delete()
        }
    }

    private fun copyUriToFile(uri: Uri, target: File) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw XiaomiImportException("无法打开所选文件")
        input.use { source ->
            target.outputStream().use { sink ->
                source.copyTo(sink, DEFAULT_BUFFER_SIZE)
            }
        }
    }
}
