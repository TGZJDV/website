package com.tgzjdv.music.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.tgzjdv.music.ui.components.ExpressiveNavBar
import com.tgzjdv.music.ui.components.LiquidGlassNavBar
import com.tgzjdv.music.ui.components.MiniPlayer
import com.tgzjdv.music.ui.components.appNavDests
import com.tgzjdv.music.ui.components.navDestIndex
import com.tgzjdv.music.ui.components.navigateToTab
import com.tgzjdv.music.ui.screens.AdminScreen
import com.tgzjdv.music.ui.screens.EqualizerScreen
import com.tgzjdv.music.ui.screens.ForgotScreen
import com.tgzjdv.music.ui.screens.GenreScreen
import com.tgzjdv.music.ui.screens.HomeScreen
import com.tgzjdv.music.ui.screens.ImportSongScreen
import com.tgzjdv.music.ui.screens.LoginScreen
import com.tgzjdv.music.ui.screens.MeScreen
import com.tgzjdv.music.ui.screens.NfcWriteScreen
import com.tgzjdv.music.ui.screens.NowPlayingScreen
import com.tgzjdv.music.ui.screens.PlaylistDetailScreen
import com.tgzjdv.music.ui.screens.PlaylistsScreen
import com.tgzjdv.music.ui.screens.RegisterScreen
import com.tgzjdv.music.ui.screens.SearchScreen
import com.tgzjdv.music.ui.screens.SettingsScreen
import com.tgzjdv.music.ui.screens.SongDetailScreen
import com.tgzjdv.music.ui.screens.UploadScreen
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.LocalBottomBarInset
import com.tgzjdv.music.ui.theme.LocalGlassBackdrop
import com.tgzjdv.music.ui.theme.NavStyle
import com.tgzjdv.music.ui.theme.NavStyleStore
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.tgzjdv.music.data.BackgroundStore
import com.tgzjdv.music.data.BgMode
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.data.DeepLinkBus
import com.tgzjdv.music.playback.PlayerManager
import kotlinx.coroutines.delay
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import com.tgzjdv.music.ui.theme.AppPalette
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import com.tgzjdv.music.ui.theme.LocalIsExpressive
import com.tgzjdv.music.ui.theme.LocalIsDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ScaffoldDefaults

/** 路由表 */
object Routes {
    const val HOME = "home"
    const val SEARCH = "search"
    const val GENRES = "genres"
    const val PLAYLISTS = "playlists"
    const val ME = "me"
    const val LOGIN = "login"
    const val REGISTER = "register"
    const val FORGOT = "forgot"
    const val PLAY = "play"
    const val UPLOAD = "upload"
    const val ADMIN = "admin"
    const val PLAYLIST_DETAIL = "playlist/{id}"
    const val SONG_DETAIL = "song/{id}"
    const val EQUALIZER = "equalizer"
    const val SETTINGS = "settings"
    /** 管理员：导入在线歌曲 */
    const val IMPORT_SONG = "import_song"
    /** 把歌曲写入 NFC 标签 */
    const val NFC_WRITE = "nfc_write/{id}"

    const val GENRES_WITH_ARG = "genres?genre={genre}"

    fun playlist(id: Int) = "playlist/$id"
    fun song(id: Int) = "song/$id"
    fun nfcWrite(id: Int) = "nfc_write/$id"
    fun genres(genre: String?) =
        if (genre.isNullOrBlank()) GENRES else "$GENRES?genre=${Uri.encode(genre)}"
}

/** 应用外壳：底部导航 + 迷你播放条 + 路由 */
@Composable
fun AppRoot() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route

    // 全屏播放与登录流程隐藏底部导航
    val hideBars = route == Routes.PLAY || route == Routes.LOGIN ||
        route == Routes.REGISTER || route == Routes.FORGOT

    // 底栏样式（设置里可切）
    val navStyle by NavStyleStore.style.collectAsState()
    // 自定义背景（相册图片 / UAPI 随机图片）
    val bgState by BackgroundStore.state.collectAsState()

    // ⚠️ 这里必须分成两个开关：
    //   glassBars 控制「底栏/迷你播放条要不要显示成玻璃」→ 与 hideBars 有关
    //   glassMode 控制「页面内的面板要不要用玻璃材质」→ **与 hideBars 无关**
    // 之前两者共用一个变量，进播放页时 hideBars=true 会让 LocalGlassBackdrop 变 null，
    // 正在淡出的上一页所有面板会当场退回普通样式（淡入时"元素变普通"就是这个）
    val glassBars = !hideBars && navStyle == NavStyle.LIQUID_GLASS
    val glassMode = navStyle == NavStyle.LIQUID_GLASS
    val backdrop = rememberLayerBackdrop()
    // ⚠️ 页面**内部**的面板（卡片/按钮）必须采样另一份「背景层」：
    // 它们位于内容层内部，若采样内容层＝在自己的采样层里画自己 → HWUI 栈溢出闪退。
    // 这一份只画背景，是内容层的**兄弟节点**，所以安全。
    val bgBackdrop = rememberLayerBackdrop()

    // NFC / App Links 深链：取到歌曲 id → 拉详情 → 播放并跳到播放页
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        DeepLinkBus.pendingSongId.collect { pendingId ->
            val songId = pendingId ?: return@collect
            // 先消费掉，保证不管后面成功失败都只处理一次
            DeepLinkBus.consume()
            runCatching { ApiClient.songDetail(songId) }
                .onSuccess { detail ->
                    // 冷启动贴标签时 MediaController 可能还没连好，等最多 5 秒再播放
                    var waited = 0
                    while (!PlayerManager.state.value.connected && waited < 5_000) {
                        delay(100)
                        waited += 100
                    }
                    PlayerManager.playSong(detail.song, listOf(detail.song))
                    nav.navigate(Routes.PLAY) { launchSingleTop = true }
                }
                .onFailure {
                    Toast.makeText(context, "歌曲不存在或已删除", Toast.LENGTH_SHORT).show()
                }
        }
    }

    // 沉浸歌词：整屏（不受 Scaffold inset 限制），否则横屏左侧 80px 会露出页面底色
    val immersiveFullscreen = ImmersiveUi.fullscreen
    // ⚠️ 玻璃模式下 Scaffold 是透明的（为了夹缝透明），所以必须自己垫一层整屏背景，
    //    否则透明区域露出的是窗口黑底而不是用户背景/页面底色。
    Box(modifier = Modifier.fillMaxSize()) {
    AppBackground(bgState, cheap = true)
    Scaffold(
        contentWindowInsets = if (immersiveFullscreen) {
            WindowInsets(0, 0, 0, 0)
        } else {
            ScaffoldDefaults.contentWindowInsets
        },
        // M3 Expressive 模式下用 Expressive 调色板的背景色（略偏冷的深蓝黑），其余样式保持原色
        containerColor = when {
            // 沉浸歌词：底色用纯黑，任何重组瞬间都不会闪出浅色
            immersiveFullscreen -> androidx.compose.ui.graphics.Color.Black
            navStyle == NavStyle.M3_EXPRESSIVE -> MaterialTheme.colorScheme.background
            // 液态玻璃：底色透明，底栏/迷你播放条的「夹缝」才能透出背景层
            navStyle == NavStyle.LIQUID_GLASS -> androidx.compose.ui.graphics.Color.Transparent
            else -> AppPalette.surface
        },
        bottomBar = {
            // 经典样式仍走 Scaffold 的 bottomBar（预留空间，行为与改动前一致）
            if (!hideBars && !immersiveFullscreen && navStyle == NavStyle.CLASSIC) {
                Column {
                    MiniPlayer(onOpen = { nav.navigate(Routes.PLAY) })
                    BottomNavBar(nav, route)
                }
            }

        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            // ⓪ 背景采样层：只画背景，**不含任何内容/玻璃元素**。
            //    页面内部的卡片与按钮采它 → 真玻璃且绝不成环。
            //    （加一点微弱的径向光，否则纯色背景下玻璃折射看不出来）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(bgBackdrop),
            ) {
                AppBackground(bgState, cheap = true)
            }

            // 内容层：整屏，并作为底栏/迷你播放条的玻璃采样源
            CompositionLocalProvider(
                LocalBottomBarInset provides if (glassBars || navStyle == NavStyle.M3_EXPRESSIVE) 152.dp else 0.dp,
                // 页面内部的卡片/面板采「背景层」（安全）；底栏等浮层用另一份（见下）
                LocalGlassBackdrop provides if (glassMode) bgBackdrop else null,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(backdrop),
                ) {
                    // ⚠️ 背景必须是采样层**内部的子节点**：
                    // 写成 .background() 挂在这个 Box 上时，它排 layerBackdrop 之前，
                    // 不会被录进采样层 —— 层在底栏那个位置就是透明的，
                    // 于是玻璃画出来的模糊副本是透明的，底下「清晰的原内容」直接透出来，
                    // 看上去就像「背板没加模糊」。
                    //
                    // 同时这里也要画**用户自定义背景**：否则内容层的不透明底色会把
                    // 背景采样层里的背景图整个盖住，用户就看不到自己设的背景。
                    AppBackground(bgState)

                    // 过渡 spec 必须在 composable 作用域先取好（transition lambda 不是 Composable）
                    val expressiveNow = LocalIsExpressive.current
                    val navSpatial = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
                    val navEffects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

                    NavHost(
                        navController = nav,
                        startDestination = Routes.HOME,
                        modifier = Modifier.fillMaxSize().padding(if (immersiveFullscreen) PaddingValues(0.dp) else padding),
                        // M3 Expressive：整页「缩放+淡入」切换（参考 InstallerX 的 ScaleNavTransition）；
                        // 其余样式保持系统默认过渡，行为不变。
                        enterTransition = {
                            if (expressiveNow) {
                                scaleIn(
                                    initialScale = 0.92f,
                                    animationSpec = navSpatial,
                                ) + fadeIn(animationSpec = navEffects)
                            } else {
                                fadeIn()
                            }
                        },
                        exitTransition = {
                            if (expressiveNow) {
                                scaleOut(
                                    targetScale = 1.04f,
                                    animationSpec = navSpatial,
                                ) + fadeOut(animationSpec = navEffects)
                            } else {
                                fadeOut()
                            }
                        },
                        popEnterTransition = {
                            if (expressiveNow) {
                                scaleIn(
                                    initialScale = 1.04f,
                                    animationSpec = navSpatial,
                                ) + fadeIn(animationSpec = navEffects)
                            } else {
                                fadeIn()
                            }
                        },
                        popExitTransition = {
                            if (expressiveNow) {
                                scaleOut(
                                    targetScale = 0.92f,
                                    animationSpec = navSpatial,
                                ) + fadeOut(animationSpec = navEffects)
                            } else {
                                fadeOut()
                            }
                        },
                    ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        onSongDetail = { nav.navigate(Routes.song(it)) },
                        onGenreClick = { nav.navigate(Routes.genres(it)) },
                        onUpload = { nav.navigate(Routes.UPLOAD) },
                        onSeeAll = { nav.navigate(Routes.SEARCH) },
                    )
                }
                composable(Routes.SEARCH) {
                    SearchScreen(onSongDetail = { nav.navigate(Routes.song(it)) })
                }
                composable(
                    route = Routes.GENRES_WITH_ARG,
                    arguments = listOf(navArgument("genre") {
                        type = NavType.StringType
                        defaultValue = ""
                    }),
                ) { entry ->
                    GenreScreen(
                        initialGenre = entry.arguments?.getString("genre")?.ifBlank { null },
                        onSongDetail = { nav.navigate(Routes.song(it)) },
                    )
                }
                composable(Routes.PLAYLISTS) {
                    PlaylistsScreen(
                        onOpenPlaylist = { nav.navigate(Routes.playlist(it)) },
                        onLogin = { nav.navigate(Routes.LOGIN) },
                    )
                }
                composable(
                    route = Routes.PLAYLIST_DETAIL,
                    arguments = listOf(navArgument("id") { type = NavType.IntType }),
                ) { entry ->
                    PlaylistDetailScreen(
                        playlistId = entry.arguments?.getInt("id") ?: 0,
                        onBack = { nav.popBackStack() },
                        onSongDetail = { nav.navigate(Routes.song(it)) },
                    )
                }
                composable(Routes.ME) {
                    MeScreen(
                        onLogin = { nav.navigate(Routes.LOGIN) },
                        onUpload = { nav.navigate(Routes.UPLOAD) },
                        onAdmin = { nav.navigate(Routes.ADMIN) },
                        onImportSong = { nav.navigate(Routes.IMPORT_SONG) },
                        onSongDetail = { nav.navigate(Routes.song(it)) },
                        onOpenPlaylist = { nav.navigate(Routes.playlist(it)) },
                        onEqualizer = { nav.navigate(Routes.EQUALIZER) },
                        onSettings = { nav.navigate(Routes.SETTINGS) },
                    )
                }
                composable(Routes.EQUALIZER) {
                    EqualizerScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.IMPORT_SONG) {
                    ImportSongScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(onBack = { nav.popBackStack() })
                }
                composable(
                    route = Routes.SONG_DETAIL,
                    arguments = listOf(navArgument("id") { type = NavType.IntType }),
                ) { entry ->
                    SongDetailScreen(
                        songId = entry.arguments?.getInt("id") ?: 0,
                        onBack = { nav.popBackStack() },
                        onLogin = { nav.navigate(Routes.LOGIN) },
                        onNfcWrite = { id -> nav.navigate(Routes.nfcWrite(id)) },
                    )
                }
                composable(
                    route = Routes.NFC_WRITE,
                    arguments = listOf(navArgument("id") { type = NavType.IntType }),
                ) { entry ->
                    NfcWriteScreen(
                        songId = entry.arguments?.getInt("id") ?: 0,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.UPLOAD) {
                    UploadScreen(
                        onLogin = { nav.navigate(Routes.LOGIN) },
                        onDone = { id -> nav.navigate(Routes.song(id)) },
                    )
                }
                composable(Routes.ADMIN) {
                    AdminScreen(
                        onBack = { nav.popBackStack() },
                        onLogin = { nav.navigate(Routes.LOGIN) },
                    )
                }
                composable(Routes.PLAY) {
                    NowPlayingScreen(
                        onBack = { nav.popBackStack() },
                        onLogin = { nav.navigate(Routes.LOGIN) },
                        // 播放页顶栏的音效按钮 → 均衡器页
                        onEqualizer = { nav.navigate(Routes.EQUALIZER) },
                    )
                }
                composable(Routes.LOGIN) {
                    LoginScreen(
                        onDone = { nav.popBackStack() },
                        onGoRegister = { nav.navigate(Routes.REGISTER) },
                        onGoForgot = { nav.navigate(Routes.FORGOT) },
                    )
                }
                composable(Routes.REGISTER) {
                    RegisterScreen(onDone = { nav.popBackStack() }, onBack = { nav.popBackStack() })
                }
                composable(Routes.FORGOT) {
                    ForgotScreen(onDone = { nav.popBackStack() }, onBack = { nav.popBackStack() })
                }
                    }
                }
            }

            // M3 Expressive：底栏改成浮层（不再占 Scaffold 槽位）→ 内容会滚到卡片下面
            if (!hideBars && !immersiveFullscreen && navStyle == NavStyle.M3_EXPRESSIVE) {
                Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    MiniPlayer(onOpen = { nav.navigate(Routes.PLAY) })
                    ExpressiveNavBar(nav, route)
                }
            }
            // 玻璃样式：迷你播放条 + 底栏浮在内容之上（内容从它们背后滚过）
            if (glassBars) {
                Column(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                ) {
                    MiniPlayer(onOpen = { nav.navigate(Routes.PLAY) }, glass = true, backdrop = backdrop)
                    LiquidGlassNavBar(nav, route, backdrop)
                }
            }
        }
    }
    }
}

/** 经典底栏：Material3 NavigationBar（原有样式，保持不变） */
@Composable
private fun BottomNavBar(nav: NavHostController, currentRoute: String?) {
    val selectedIndex = navDestIndex(currentRoute)

    NavigationBar(containerColor = AppPalette.surface2) {
        appNavDests.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            NavigationBarItem(
                selected = selected,
                onClick = { if (!selected) navigateToTab(nav, item.route) },
                icon = { Icon(item.icon, contentDescription = item.label) },
                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AppPrimary,
                    selectedTextColor = AppPrimary,
                    unselectedIconColor = AppPalette.muted,
                    unselectedTextColor = AppPalette.muted,
                    indicatorColor = AppPalette.surface3,
                ),
            )
        }
    }
}

/**
 * 应用背景：纯色底 → 用户自定义背景（相册 / UAPI 随机图）→ 压暗 → 微弱径向光。
 *
 * ⚠️ 这个组件被画在**两处**：
 *   ① 背景采样层（供页面内部的液态玻璃面板采样）
 *   ② 内容层（否则内容层的不透明底会把背景图盖住，用户看不到自己设的背景）
 * 两处内容必须一致，否则玻璃折射出来的和肉眼看到的会对不上。
 *
 * @param cheap 背景采样层用 `true`：
 *   实测「绘制录制」占单帧 31ms（瓶颈），因为每个玻璃元素每帧都要把背景子树重录进自己的
 *   图层 —— 其中最贵的是全屏大图绘制。采样层只是被**模糊后**采样，肉眼根本分不出清晰度，
 *   所以这里故意用低分辨率解码 + 低滤镜质量，把这块成本降一个数量级。
 *   内容层（用户真正看到的）仍然用完整画质。
 */
@Composable
private fun AppBackground(bgState: BackgroundStore.State, cheap: Boolean = false) {
    val ctx = LocalContext.current

    // M3 Expressive：不画用户自定义背景（也不压暗），直接铺主题背景色。
    // 原因：NavHost 内容带状态栏 inset，缝隙里露出的正是这层全局背景 —— 之前是
    // 自定义背景图 + 白雾，于是状态栏那条和纯色的 Expressive 页面拼成一道突兀的色带。
    if (LocalIsExpressive.current) {
        // M3 Expressive：**也显示用户自定义背景**（以前直接平铺纯色，导致"m3 主题把背景隐藏了"）。
        // 为了不影响 Expressive 的层级感，图上面压一层半透明主题色。
        val expressiveModel: Any? = when (bgState.mode) {
            BgMode.LOCAL -> bgState.localUri?.takeIf { it.isNotBlank() }
            BgMode.UAPI -> BackgroundStore.uapiFile()?.takeIf { it.exists() }
            BgMode.NONE -> null
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        )
        if (expressiveModel != null) {
            AsyncImage(
                model = expressiveModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                                MaterialTheme.colorScheme.background.copy(alpha = 0.90f),
                            )
                        )
                    ),
            )
        }
        return
    }

    // 采样层用小尺寸解码；内容层用原始尺寸
    fun req(model: Any) = if (cheap) {
        ImageRequest.Builder(ctx).data(model).size(320, 720).build()
    } else {
        model
    }

    val model: Any? = when (bgState.mode) {
        BgMode.LOCAL -> bgState.localUri?.takeIf { it.isNotBlank() }
        BgMode.UAPI -> BackgroundStore.uapiFile()?.takeIf { it.exists() }
        BgMode.NONE -> null
    }

    // ⚠️ 性能关键：背景子树会被**每个玻璃元素每帧重放一遍**（实测「绘制录制」占单帧 31ms+）。
    // 所以这里尽量少画全屏层：
    //   原来 4 层全屏填充（底色 + 图 + 压暗 + 径向光）
    //   → 现在 2 层（底色 + 带压暗滤镜的图）
    // 压暗用 ColorFilter 直接合进图片那一次绘制，省掉一整层全屏填充。
    Box(modifier = Modifier.fillMaxSize().background(AppPalette.surface))

    if (model != null) {
        AsyncImage(
            model = req(model),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            filterQuality = if (cheap) FilterQuality.Low else FilterQuality.Medium,
            // 用滤镜代替一层全屏黑色矩形：同样把背景压暗 58%，但不用多画一层
            // 深色模式压暗；Expressive 浅色模式改用白色薄雾，避免背景图把浅色界面压成灰黑
            colorFilter = ColorFilter.tint(
                if (LocalIsDarkTheme.current) {
                    Color.Black.copy(alpha = 0.58f)
                } else {
                    Color.White.copy(alpha = 0.52f)
                },
                BlendMode.SrcAtop,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        // 没有自定义背景时，保留那点微弱径向光，给玻璃一点可折射的层次
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.055f),
                            Color.Transparent,
                        ),
                        center = Offset(0.30f * 1080f, 0.18f * 2400f),
                        radius = 1500f,
                    ),
                ),
        )
    }
}
