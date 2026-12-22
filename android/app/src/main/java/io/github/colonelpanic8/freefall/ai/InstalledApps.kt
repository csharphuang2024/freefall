package io.github.colonelpanic8.freefall.ai

import android.content.Context
import android.content.Intent

/** Resolves installed launchable apps by label / package name and starts them. */
internal data class LaunchableApp(
    val label: String,
    val packageName: String,
    val className: String,
)

internal class AppLauncher(context: Context) {
    private val context = context.applicationContext
    private val pm = context.packageManager

    @Volatile private var cachedApps: List<LaunchableApp>? = null

    fun apps(): List<LaunchableApp> {
        cachedApps?.let { return it }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list =
            runCatching {
                pm
                    .queryIntentActivities(intent, 0)
                    .mapNotNull { resolve ->
                        val activity = resolve.activityInfo ?: return@mapNotNull null
                        val label = runCatching { resolve.loadLabel(pm).toString() }.getOrNull()?.trim().orEmpty()
                        if (activity.packageName.isNullOrBlank() || activity.name.isNullOrBlank()) return@mapNotNull null
                        LaunchableApp(label.ifBlank { activity.packageName }, activity.packageName, activity.name)
                    }.distinctBy { it.packageName to it.className }
                    .sortedBy { normalize(it.label) }
            }.getOrDefault(emptyList())
        cachedApps = list
        return list
    }

    fun resolve(query: String): List<LaunchableApp> {
        val raw = normalize(query)
        if (raw.isEmpty()) return emptyList()
        val q = normalize(ALIASES[raw] ?: raw)
        val apps = apps()
        val exactLabel = apps.filter { normalize(it.label) == q }
        if (exactLabel.isNotEmpty()) return exactLabel
        val exactPackage = apps.filter { normalize(it.packageName) == q }
        if (exactPackage.isNotEmpty()) return exactPackage
        val byLabel = apps.filter { normalize(it.label).contains(q) }
        if (byLabel.isNotEmpty()) return byLabel.sortedByDescending { normalize(it.label).length }
        val byPackage = apps.filter { normalize(it.packageName).contains(q) }
        if (byPackage.isNotEmpty()) return byPackage
        return apps
            .filter {
                val label = normalize(it.label)
                label.length >= 2 && q.contains(label)
            }.sortedByDescending { normalize(it.label).length }
    }

    fun launch(app: LaunchableApp): Boolean {
        val intent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setClassName(app.packageName, app.className)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun normalize(value: String): String = value.trim().lowercase().replace(Regex("[\\s\\-_·•:：/]+"), "")

    private companion object {
        val ALIASES =
            mapOf(
                "吃鸡" to "和平精英",
                "刺激战场" to "和平精英",
                "pubg" to "和平精英",
                "pubgm" to "和平精英",
                "wechat" to "微信",
                "tiktok" to "抖音",
                "douyin" to "抖音",
                "b站" to "哔哩哔哩",
                "bilibili" to "哔哩哔哩",
                "qq" to "QQ",
            )
    }
}
