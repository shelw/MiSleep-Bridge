package com.misleep.bridge.ui

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import org.json.JSONObject

/**
 * Xiaomi HyperOS 超级岛（Super Island）客户端适配。
 *
 * 依据小米澎湃 OS 开发者平台《开发指南》的客户端实现方式：
 * 在原生通知上附加 `miui.focus.param`（param_v2 JSON）和
 * `miui.focus.pics` 图片 Bundle，系统在支持岛通知且应用已开通
 * 小米超级岛服务（或设备白名单）时按岛样式展示，否则退回普通通知。
 *
 * 这里只做“能力探测 + 参数构造”，不申请任何额外权限、不读取其他应用数据。
 * 未获小米超级岛权限时系统不会显示岛样式，调用方无需据此隐藏普通通知。
 */
object XiaomiSuperIsland {

    private const val KEY_ISLAND = "miui.focus.param"
    private const val KEY_PICS = "miui.focus.pics"
    private const val PIC_KEY = "miui.focus.pic_misleep"
    private const val PROTOCOL_KEY = "notification_focus_protocol"
    private const val ISLAND_FEATURE_KEY = "persist.sys.feature.island"

    @Volatile
    private var cachedPermission: Pair<Long, Boolean>? = null

    /** OS3+（protocol >= 3）且系统声明支持岛功能时返回 true。 */
    fun isIslandAvailable(context: Context): Boolean =
        protocolVersion(context) >= 3 && isFeatureIsland()

    fun protocolVersion(context: Context): Int = try {
        Settings.System.getInt(context.contentResolver, PROTOCOL_KEY, 0)
    } catch (_: Throwable) {
        0
    }

    fun isFeatureIsland(): Boolean = try {
        val clazz = Class.forName("android.os.SystemProperties")
        val method = clazz.getDeclaredMethod(
            "getBoolean", String::class.java, Boolean::class.javaPrimitiveType
        )
        method.invoke(null, ISLAND_FEATURE_KEY, false) as? Boolean ?: false
    } catch (_: Throwable) {
        false
    }

    /**
     * 通过 SystemUI 提供的查询接口判断当前应用是否已获得焦点通知权限。
     * 权限可能被用户在系统设置中关闭，因此每次发布通知前检查并做短时缓存。
     */
    fun hasFocusPermission(context: Context, maxAgeMs: Long = 60_000L): Boolean {
        val now = System.currentTimeMillis()
        val cached = cachedPermission
        if (cached != null && now - cached.first in 0 until maxAgeMs) return cached.second
        val result = try {
            val uri = Uri.parse("content://miui.statusbar.notification.public")
            val extras = Bundle().apply { putString("package", context.packageName) }
            val bundle = context.contentResolver.call(uri, "canShowFocus", null, extras)
            bundle?.getBoolean("canShowFocus", false) ?: false
        } catch (_: Throwable) {
            false
        }
        cachedPermission = now to result
        return result
    }

    /**
     * 构造 `miui.focus.param` JSON。字段取自官方《开发指南》与
     * 《小米超级岛通知模板库》：摘要态使用大岛 A 区图文组件 + 小岛图标组件，
     * 展开态使用文本组件1（baseInfo type=1）。
     */
    fun buildParamJson(
        title: String,
        detail: String,
        ongoing: Boolean,
        error: Boolean
    ): String {
        val match = Regex("^心率\\s+(\\d+)\\s*bpm$").find(title)
        val frontTitle: String
        val mainTitle: String
        val contentTitle: String
        if (match != null) {
            frontTitle = "心率"
            mainTitle = match.groupValues[1]
            contentTitle = "bpm"
        } else {
            frontTitle = "MiSleep"
            mainTitle = title.take(8)
            contentTitle = ""
        }
        val root = JSONObject()
        val param = JSONObject()
        param.put("protocol", 1)
        param.put("business", "misleep")
        param.put("islandFirstFloat", false)
        param.put("enableFloat", false)
        param.put("updatable", true)
        param.put("ticker", title.take(24))
        param.put("tickerPic", PIC_KEY)
        param.put("aodTitle", title.take(24))
        param.put("aodPic", PIC_KEY)

        val textInfo = JSONObject().apply {
            put("frontTitle", frontTitle)
            put("title", mainTitle)
            put("content", contentTitle)
            put("narrowFont", true)
            put("showHighlightColor", true)
        }
        val left = JSONObject().apply {
            put("type", 1)
            put("picInfo", JSONObject().apply {
                put("type", 1)
                put("pic", PIC_KEY)
            })
            put("textInfo", textInfo)
        }
        val bigArea = JSONObject().apply { put("imageTextInfoLeft", left) }
        val smallArea = JSONObject().apply {
            put("picInfo", JSONObject().apply {
                put("type", 1)
                put("pic", PIC_KEY)
            })
        }
        val island = JSONObject().apply {
            put("islandProperty", 1)
            put("islandOrder", true)
            put("islandTimeout", if (ongoing) 3600 else 60)
            put("bigIslandArea", bigArea)
            put("smallIslandArea", smallArea)
        }
        param.put("param_island", island)
        param.put("baseInfo", JSONObject().apply {
            put("type", 1)
            put("title", title.take(40))
            put("content", detail.take(120))
        })
        root.put("param_v2", param)
        return root.toString()
    }

    /** 返回需要放进 `miui.focus.pics` Bundle 的 key 与资源 id。 */
    fun picKey(): String = PIC_KEY
}
