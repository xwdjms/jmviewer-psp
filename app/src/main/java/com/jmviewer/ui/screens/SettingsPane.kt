package com.jmviewer.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.net.JmClient
import com.jmviewer.net.JmConstants
import com.jmviewer.update.UpdateCheckResult
import com.jmviewer.ui.Action
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.ui.target
import com.jmviewer.vm.SettingsViewModel
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

private val READ_MODE_LABELS = listOf("从左到右", "从右到左")
private val LAYOUT_LABELS = listOf("单页", "双页", "连续")

@Composable
internal fun SettingsPane(settings: SettingsViewModel) {
    val tick by settings.refresh.collectAsState()
    val prefs = settings.prefs
    var username by remember(tick) { mutableStateOf(prefs.username) }
    var password by remember(tick) { mutableStateOf("") }
    var apiHost by remember(tick) { mutableStateOf(prefs.apiHost.orEmpty()) }
    var imageHost by remember(tick) { mutableStateOf(prefs.imageHost.orEmpty()) }
    var webHost by remember(tick) { mutableStateOf(prefs.webHost.orEmpty()) }
    var cookie by remember(tick) { mutableStateOf(prefs.cookie) }
    var version by remember(tick) { mutableStateOf(prefs.appVersion) }
    var status by remember { mutableStateOf("") }
    var probes by remember { mutableStateOf<List<JmClient.HostProbe>>(emptyList()) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    val currentVersion = remember { settings.currentVersionName() }
    val uriHandler = LocalUriHandler.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("设置", color = primary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.weight(1f))
            Text(
                if (prefs.username.isNotBlank() || prefs.cookie.isNotBlank()) {
                    "已登录：${prefs.username.ifBlank { "Cookie 会话" }}"
                } else {
                    "未登录"
                },
                color = secondary,
                fontSize = 14.sp,
            )
        }

        Group("账号") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("用户名") },
                )
                TextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("密码") },
                )
                Action(label = "登录", onClick = {
                    status = "登录中…"
                    settings.login(username, password) { message, _ ->
                        status = message
                    }
                })
                Action(label = "退出", enabled = prefs.username.isNotBlank() || prefs.cookie.isNotBlank(), onClick = {
                    settings.logout()
                    status = "已退出登录"
                })
            }
        }

        Group("更新") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "当前版本：$currentVersion",
                    color = primary,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                val available = updateResult as? UpdateCheckResult.Available
                val release = available?.release
                val actionUrl = release?.let { it.apkUrl?.takeIf(String::isNotBlank) ?: it.htmlUrl }
                if (actionUrl != null && release != null) {
                    Action(label = if (release.apkUrl.isNullOrBlank()) "打开发布页" else "下载新版", onClick = {
                        runCatching { uriHandler.openUri(actionUrl) }.onFailure {
                            updateResult = UpdateCheckResult.Failure("无法打开浏览器，请手动访问 ${release.htmlUrl}")
                        }
                    })
                }
                Action(
                    label = if (updateBusy) "检测中…" else "检测更新",
                    enabled = !updateBusy,
                    onClick = {
                        updateBusy = true
                        updateResult = null
                        settings.checkForUpdate { result ->
                            updateResult = result
                            updateBusy = false
                        }
                    },
                )
            }
            when (val result = updateResult) {
                is UpdateCheckResult.UpToDate -> Text(
                    "已是最新版本（${result.latestVersion}）",
                    color = secondary,
                    fontSize = 14.sp,
                )

                is UpdateCheckResult.Failure -> Text(
                    "检测失败：${result.message}",
                    color = secondary,
                    fontSize = 14.sp,
                )

                is UpdateCheckResult.Available -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "发现新版本 v${result.release.version}（当前 ${result.currentVersion}）",
                        color = primary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val apk = result.release
                    if (!apk.apkName.isNullOrBlank()) {
                        val size = if (apk.apkSize > 0) " · %.1f MB".format(apk.apkSize / 1024f / 1024f) else ""
                        Text(
                            "安装包：${apk.apkName}$size",
                            color = secondary,
                            fontSize = 13.sp,
                        )
                    }
                    if (!apk.apkSha256.isNullOrBlank()) {
                        Text(
                            "SHA-256：${apk.apkSha256}",
                            color = secondary,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val notes = apk.body.trim()
                    if (notes.isNotEmpty()) {
                        Text(
                            notes.take(600),
                            color = secondary,
                            fontSize = 13.sp,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                null -> {}
            }
        }

        Group("线路（留空 = 自动）") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(apiHost, { apiHost = it }, Modifier.weight(1f), placeholder = { Text("API 域名") })
                TextField(imageHost, { imageHost = it }, Modifier.weight(1f), placeholder = { Text("图片域名") })
                TextField(webHost, { webHost = it }, Modifier.weight(1f), placeholder = { Text("网页域名") })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(version, { version = it }, Modifier.weight(1f), placeholder = { Text("App 版本，如 2.1.13") })
                Action(label = "保存", onClick = {
                    settings.setApiHost(apiHost.ifBlank { null })
                    settings.setImageHost(imageHost.ifBlank { null })
                    settings.setWebHost(webHost.ifBlank { null })
                    settings.setAppVersion(version.ifBlank { JmConstants.DEFAULT_APP_VERSION })
                    status = "线路已保存"
                })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(label = "测试连接", onClick = {
                    status = "正在测试…"
                    settings.testConnection { status = it }
                })
                Action(label = "探测 API 线路", onClick = {
                    status = "正在探测…"
                    settings.probeApiLines(null) { probes = it; status = "API 探测完成" }
                })
                Action(label = "探测图片线路", onClick = {
                    status = "正在探测…"
                    settings.probeImageLines("") { probes = it; status = "图片探测完成" }
                })
            }
            if (probes.isNotEmpty()) {
                probes.forEach { p ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (p.ok) "✓" else "✗",
                            color = if (p.ok) primary else Color(0xFFD06464),
                            fontSize = 14.sp,
                        )
                        Text("${p.host}  ${p.latencyMs}ms  ${p.detail}", color = secondary, fontSize = 14.sp)
                    }
                }
            }
        }

        Group("Cookie") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(cookie, { cookie = it }, Modifier.weight(1f), placeholder = { Text("粘贴已有 Cookie（可选）") })
                Action(label = "保存", onClick = {
                    settings.setCookie(cookie)
                    status = "Cookie 已保存"
                })
            }
        }

        Group("阅读") {
            SwitchRow("从右向左翻页", prefs.rightToLeft) { settings.setRtl(it) }
            OptionRow("阅读方向", READ_MODE_LABELS, prefs.readMode) { settings.setReadMode(it) }
            OptionRow("页面布局", LAYOUT_LABELS, prefs.pageLayout) { settings.setPageLayout(it) }
            SwitchRow("预加载", prefs.preload) { settings.setPreload(it) }
            StepRow("预加载页数", prefs.preloadCount, 1..20) { settings.setPreloadCount(it) }
            SwitchRow("手势缩放", prefs.zoomEnabled) { settings.setZoom(it) }
            SwitchRow("全屏", prefs.fullscreen) { settings.setFullscreen(it) }
            SwitchRow("保持屏幕常亮", prefs.keepScreenOn) { settings.setKeepScreenOn(it) }
            SwitchRow("显示页码", prefs.showPageNumber) { settings.setShowPageNumber(it) }
            SwitchRow("自动标记已读", prefs.autoMarkRead) { settings.setAutoMarkRead(it) }
            StepRow("最大图片边长", prefs.maxImageSide, 1024..4096, step = 128) { settings.setMaxSide(it) }
        }

        Text(
            if (status.isBlank()) "立体阅读：在当前章节的阅读窗里，拖动「强度」并打开「实时 3D」即可在 PICO 头显里看到左右眼视差画面。" else status,
            color = secondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 28.dp),
        )
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title.isNotEmpty()) Text(title, color = secondary, fontSize = 15.sp)
        Column(
            Modifier
                .fillMaxWidth()
                .background(
                    Color.White.copy(alpha = if (primary.red > .5f) .08f else .24f),
                    RoundedCornerShape(19.dp),
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun SwitchRow(name: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).target { change(!checked) }.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f), color = primary, fontSize = 16.sp)
        Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun OptionRow(name: String, labels: List<String>, current: Int, choose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, color = secondary, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            labels.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .background(
                            if (current == i) primary.copy(alpha = .16f) else primary.copy(alpha = .05f),
                            RoundedCornerShape(13.dp),
                        )
                        .target(RoundedCornerShape(13.dp)) { choose(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (current == i) primary else secondary,
                        fontSize = 15.sp,
                        fontWeight = if (current == i) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRow(name: String, value: Int, range: IntRange, step: Int = 1, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), color = primary, fontSize = 16.sp)
        Row(
            Modifier
                .height(40.dp)
                .background(primary.copy(alpha = .065f), RoundedCornerShape(11.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton("−", value > range.first) { change((value - step).coerceIn(range)) }
            Spacer(Modifier.weight(1f))
            Text("$value", color = primary, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            StepButton("+", value < range.last) { change((value + step).coerceIn(range)) }
        }
    }
}

@Composable
private fun StepButton(symbol: String, enabled: Boolean, click: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 2.dp)
            .background(if (enabled) Color.White.copy(alpha = .18f) else Color.Transparent, RoundedCornerShape(9.dp))
            .then(if (enabled) Modifier.target(RoundedCornerShape(9.dp)) { click() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = primary.copy(alpha = if (enabled) .86f else .28f), fontSize = 20.sp)
    }
}
