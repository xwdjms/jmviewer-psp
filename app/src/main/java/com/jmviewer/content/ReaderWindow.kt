package com.jmviewer.content

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jmviewer.stereo.StereoOptions
import com.jmviewer.ui.Action
import com.jmviewer.ui.WindowName
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.vm.ReaderState
import com.jmviewer.vm.ReaderViewModel
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.SliderDefaults
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.depth
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 独立阅读窗口：漫画页作为 SIDE_BY_SIDE 立体面板。
 *
 * - 翻页模式（默认）：一屏一跨页，窗口宽度随页宽自适应（双页 = 单页宽 × 2），点击画面左/右半边翻页。
 * - 滚动模式（条漫）：整章拼成一条长卷，**捏住画面上下拖 = 连续滚动**（带惯性），不再点击翻页；
 *   画面区只上传当前可见那一段（原始分辨率），没下载完的页先画懒加载占位符，后台补齐后原地替换。
 * - 控制区在画面下方（不进画面），两行紧凑排布：第一行按钮 + 开关，第二行三条滑块。
 * - 实时 3D 默认关闭（进入先看平面页，点开关后才算深度）；景深 = 立体强度。
 */
@Composable
internal fun WindowContainerScope.ReaderWindow() {
    PicoTheme {
        val vm: ReaderViewModel = viewModel()
        val state by vm.state.collectAsState()
        val args = bundle ?: android.os.Bundle.EMPTY
        val albumId = args.getString("albumId").orEmpty()
        val chapterId = args.getString("chapterId").orEmpty()
        val startPage = args.getInt("page", 0)
        LaunchedEffect(albumId, chapterId) {
            if (albumId.isNotBlank() && chapterId.isNotBlank()) {
                vm.load(albumId, chapterId, startPage)
            }
        }
        ReaderBody(vm, state)
    }
}

private const val TOOLBAR_DP = 150f
private const val PICTURE_HEIGHT_DP = 920f

@Composable
private fun ReaderBody(vm: ReaderViewModel, state: ReaderState) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val session = remember { ComicSession(context) }
    val scope = rememberCoroutineScope()
    DisposableEffect(session) { onDispose { session.close() } }

    WindowName("阅读", if (state.albumName.isNotBlank()) "${state.albumName} · ${state.chapterName}" else "")

    var strength by remember { mutableFloatStateOf(.6f) }
    var reverse by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(1f) }
    var doublePage by remember { mutableStateOf(false) }
    var scroll by remember { mutableStateOf(false) }
    var live3d by remember { mutableStateOf(false) }
    var lastRequestedSize by remember { mutableStateOf("") }
    var flingJob by remember { mutableStateOf<Job?>(null) }

    val spread = if (doublePage && !scroll) 2 else 1
    val navigator = LocalSpatialNavigator.current

    fun push() = session.updateOptions(StereoOptions(strength, reverse, brightness))

    // Launch spread starts at an aligned page boundary, same rule as the session.
    val alignedPage = if (state.total <= 0) 0 else (state.currentPage / spread) * spread

    LaunchedEffect(state.pages, alignedPage, state.chapterId, state.scrambleId, spread) {
        session.display(state.chapterId, state.scrambleId, state.pages, alignedPage, true, spread)
    }
    // 双页/单页切换、换章后把 currentPage 对齐回页边界，进度条和页码保持一致。
    LaunchedEffect(spread, state.chapterId, state.total) {
        if (state.total > 0 && !scroll) {
            val target = (state.currentPage / spread) * spread
            if (target != state.currentPage) vm.setPage(target)
        }
    }

    // 滚动模式：视口停在第几页就记成第几页的进度（换章/退出后从这页继续）。
    LaunchedEffect(scroll, session.scrollPage, state.total) {
        if (scroll && state.total > 0 && session.scrollPage != state.currentPage) {
            vm.setPage(session.scrollPage)
        }
    }

    // Window width follows the page aspect: single page = page width, double page = 2× width.
    // 滚动模式（条漫）用固定的大窗，窗口不随页宽变化。
    val pageAspect = session.singleAspect
    LaunchedEffect(pageAspect, spread, scroll, state.chapterId) {
        if (scroll) {
            if (lastRequestedSize == "scroll") return@LaunchedEffect
            lastRequestedSize = "scroll"
            with(density) {
                SpatialContainerUtils.resizeCurrentWindowContainer(
                    context, 860.dp.roundToPx(), (PICTURE_HEIGHT_DP + TOOLBAR_DP).dp.roundToPx(),
                )
            }
            return@LaunchedEffect
        }
        if (pageAspect <= .05f) return@LaunchedEffect
        // Snap to 0.01 so sub-pixel jitter from decoding never re-triggers a resize.
        val snapped = (pageAspect * spread * 100).roundToInt() / 100f
        val key = snapped.toString()
        if (key == lastRequestedSize) return@LaunchedEffect
        lastRequestedSize = key
        val pictureHeight = PICTURE_HEIGHT_DP
        // Tall webtoon strips are not squeezed horizontally: width follows the real page aspect,
        // clamped to a readable range (very tall strips still fit by height). The lower bound keeps
        // the control row (buttons + switches + three sliders) fully visible.
        val width = (pictureHeight * snapped).coerceIn(760f, 1900f)
        val height = pictureHeight + TOOLBAR_DP
        with(density) {
            SpatialContainerUtils.resizeCurrentWindowContainer(
                context, width.dp.roundToPx(), height.dp.roundToPx(),
            )
        }
    }

    LaunchedEffect(scroll) {
        flingJob?.cancel()
        session.applyScrollMode(scroll)
    }

    fun next() {
        val target = alignedPage + spread
        if (target < state.total) vm.setPage(target) else if (state.hasNextChapter) vm.nextChapter()
    }

    fun prev() {
        val target = alignedPage - spread
        if (target >= 0) vm.setPage(target) else if (state.hasPrevChapter) vm.prevChapter()
    }

    /** 滚动模式：滚一屏（约 90%，留一点重叠）；滚到头就接下一章/上一章。 */
    fun scrollStep(down: Boolean) {
        val moved = session.scrollByScreens(if (down) .9f else -.9f)
        if (moved != 0f) return
        if (down) { if (state.hasNextChapter) vm.nextChapter() } else if (state.hasPrevChapter) vm.prevChapter()
    }

    fun step(down: Boolean) = if (scroll) scrollStep(down) else if (down) next() else prev()

    fun jump(page: Int) {
        if (state.total <= 0) return
        if (scroll) {
            flingJob?.cancel()
            session.scrollToPage(page)
            return
        }
        val target = (page.coerceIn(0, state.total - 1) / spread) * spread
        vm.jumpTo(target)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // ---------- 画面区：翻页模式点左/右半边翻页；滚动模式捏住上下拖 ----------
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val converter = LocalPhysicalLengthConverter.current
                val widthMeters = converter.dpToLength(maxWidth, LengthUnit.Meters)
                val heightMeters = converter.dpToLength(maxHeight, LengthUnit.Meters)
                val boxWidthPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
                SpatialView(
                    modifier = Modifier.fillMaxSize().depth(8.dp),
                    initial = { content, _ ->
                        session.attach(widthMeters, heightMeters)
                        content.addEntity(session.panel)
                    },
                )
                LaunchedEffect(widthMeters, heightMeters) {
                    session.resize(widthMeters, heightMeters)
                }

                if (scroll) {
                    // 捏住画面往下滑 = 看后面的内容（连续滚动 + 惯性）。点击不再翻页。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(boxWidthPx, state.hasNextChapter, state.hasPrevChapter) {
                                var moved = 0f
                                var startedAt = 0L
                                var chapterAsked = false
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        flingJob?.cancel()
                                        flingJob = null
                                        moved = 0f
                                        chapterAsked = false
                                        startedAt = System.nanoTime()
                                    },
                                    onDragEnd = {
                                        val seconds = ((System.nanoTime() - startedAt) / 1e9f).coerceAtLeast(.001f)
                                        // 手指往上甩 = 内容继续往上走 = 继续往下看
                                        val velocity = -moved / seconds
                                        if (abs(velocity) > 120f) {
                                            var v = velocity
                                            flingJob = scope.launch {
                                                while (!session.closed && abs(v) > 40f) {
                                                    val step = v * .016f
                                                    val done = session.scrollByWidthFraction(step / boxWidthPx)
                                                    if (done == 0f) break
                                                    v *= .93f
                                                    delay(16)
                                                }
                                            }
                                        }
                                    },
                                    onDragCancel = { flingJob?.cancel(); flingJob = null },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        // 手指下移 → 画面跟着下移 → 看到更靠前的内容
                                        val done = session.scrollByWidthFraction(-dragAmount / boxWidthPx)
                                        moved += dragAmount
                                        if (done == 0f && !chapterAsked) {
                                            // 已经拖到长卷尽头：继续往同一方向拖 = 换章
                                            chapterAsked = true
                                            if (dragAmount < 0f) {
                                                if (state.hasNextChapter) vm.nextChapter()
                                            } else if (state.hasPrevChapter) vm.prevChapter()
                                        } else if (done != 0f) {
                                            chapterAsked = false
                                        }
                                    },
                                )
                            },
                    )
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { prev() },
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { next() },
                                ),
                        )
                    }
                }
            }
            val badgeText = when {
                state.loading -> "正在加载章节…"
                state.error != null -> "加载失败：${state.error}"
                scroll -> {
                    val base = "第 ${session.scrollPage + 1}/${state.total.coerceAtLeast(1)} 页 · 滚动"
                    if (session.stripBusy) "$base · 加载中…" else base
                }
                else -> session.status
            }
            val badgeBusy = state.loading || if (scroll) session.stripBusy else session.busy
            StatusBadge(badgeText, badgeBusy, Modifier.align(Alignment.TopCenter))
        }

        // ---------- 控制区：独立在画面下方，不覆盖画面 ----------
        // 窗口本身不开材质背景（enableMaterialBackground = false）以保证画面区通透，
        // 所以控制区自己铺一层磨砂玻璃材质；文字沿用主题的深色 label，压在亮色磨砂上才看得清。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(20.dp))
                .backgroundMaterial(style = Material.Thick)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0x22000000)),
            )
            // 当前显示的页（滚动模式取视口页顶，翻页模式取跨页起点）。
            val shownPage = if (scroll) session.scrollPage else alignedPage
            val endPage = (alignedPage + spread).coerceAtMost(state.total).coerceAtLeast(1)
            val pageText = if (!scroll && spread > 1 && state.total > 0) "${alignedPage + 1}-$endPage/${state.total}"
            else "${shownPage + 1}/${state.total.coerceAtLeast(1)}"
            // 第一行：翻页 + 模式 + 开关。全部用 weight/自动宽度，窗口变窄也不会被挤出。
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Action(label = "返回", onClick = { navigator.closeWindowContainer() })
                Action(
                    label = if (scroll) "上一屏" else "上一页",
                    enabled = if (scroll) session.scrollRange > 0f || state.hasPrevChapter
                    else alignedPage > 0 || state.hasPrevChapter,
                    onClick = { step(false) },
                )
                Text(
                    text = pageText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = primary,
                    maxLines = 1,
                )
                Action(
                    label = if (scroll) "下一屏" else "下一页",
                    enabled = if (scroll) !session.atStripEnd || state.hasNextChapter
                    else alignedPage + spread < state.total || state.hasNextChapter,
                    onClick = { step(true) },
                )
                Action(
                    label = if (doublePage && !scroll) "双页" else "单页",
                    selected = doublePage && !scroll,
                    onClick = { scroll = false; doublePage = !doublePage },
                )
                Action(
                    label = "滚动",
                    selected = scroll,
                    onClick = { if (!scroll) doublePage = false; scroll = !scroll },
                )
                Spacer(Modifier.weight(1f))
                Text("实时3D", fontSize = 16.sp, color = secondary, maxLines = 1)
                Switch(
                    checked = live3d,
                    onCheckedChange = {
                        live3d = it
                        session.useLiveEstimate(it)
                    },
                )
                Text("反向", fontSize = 16.sp, color = secondary, maxLines = 1)
                Switch(checked = reverse, onCheckedChange = { reverse = it; push() })
            }

            // 第二行：进度 + 景深 + 亮度，三条滑块按权重平分剩余宽度。
            Row(
                modifier = Modifier.fillMaxWidth().height(36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("进度", fontSize = 15.sp, color = secondary)
                var dragValue by remember { mutableFloatStateOf(shownPage.toFloat()) }
                LaunchedEffect(shownPage) { dragValue = shownPage.toFloat() }
                Slider(
                    modifier = Modifier.weight(1f),
                    value = dragValue,
                    valueRange = 0f..(state.total - 1).coerceAtLeast(1).toFloat(),
                    sliderSpec = SliderDefaults.Small,
                    enabled = state.total > 1,
                    onValueChange = { dragValue = it },
                    onValueChangeFinished = { jump(dragValue.roundToInt()) },
                )
                Text("景深", fontSize = 15.sp, color = secondary)
                Slider(
                    modifier = Modifier.weight(1f),
                    value = strength,
                    valueRange = 0f..1f,
                    sliderSpec = SliderDefaults.Small,
                    onValueChange = { strength = it; push() },
                    onValueChangeFinished = {},
                )
                Text("${(strength * 100).roundToInt()}", fontSize = 13.sp, color = secondary)
                Text("亮度", fontSize = 15.sp, color = secondary)
                Slider(
                    modifier = Modifier.weight(1f),
                    value = brightness,
                    valueRange = .12f..1f,
                    sliderSpec = SliderDefaults.Small,
                    onValueChange = { brightness = it; push() },
                    onValueChangeFinished = {},
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, busy: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(top = 14.dp)
            .width(360.dp)
            .clip(RoundedCornerShape(8.dp))
            .backgroundMaterial(style = Material.Thin)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = text,
                color = primary,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
            )
        }
    }
}
