package app.yume.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.yume.android.data.KV
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import app.yume.android.data.Chapter
import app.yume.android.data.EpisodeShort
import app.yume.android.data.Sort
import app.yume.android.data.Title
import app.yume.android.ui.AuthorScreen
import app.yume.android.ui.CatalogScreen
import app.yume.android.ui.DetailScreen
import app.yume.android.ui.FavoritesScreen
import app.yume.android.ui.FloatingBarHeight
import app.yume.android.ui.FloatingTabBar
import app.yume.android.ui.HomeScreen
import app.yume.android.ui.NovelReaderScreen
import app.yume.android.ui.PlayerScreen
import app.yume.android.ui.ProfileScreen
import app.yume.android.ui.ReaderScreen
import app.yume.android.ui.SettingsScreen

/** Экран поверх вкладок: карточка тайтла или читалка. */
sealed class Route {
    val uid: Int = Nav.nextId()

    class Detail(val title: Title, val resumeId: Int? = null) : Route()
    class Reader(val title: Title, val chapters: List<Chapter>, val start: Int, val localOnly: Boolean = false) : Route()
    class Player(val title: Title, val episodes: List<EpisodeShort>, val start: Int) : Route()
    class Novel(val title: Title, val chapters: List<Chapter>, val start: Int, val localOnly: Boolean = false) : Route()
    class Login : Route()
    class Friends : Route()
    class Offline : Route()
    class MyFiles : Route()
    class Library(val page: String) : Route()
    class NewInFavorites : Route()
    class SiteLog : Route()
    class AnySite : Route()
    class Stats : Route()
    class FriendProfile(val friend: app.yume.android.data.Friend) : Route()
    class Author(val authorId: Int, val name: String, val slug: String?) : Route()
}

object Nav {
    private var counter = 0
    fun nextId(): Int = ++counter

    val stack = mutableStateListOf<Route>()

    fun push(route: Route) {
        stack.add(route)
    }

    fun pop() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }
}

object Router {
    var tab by mutableIntStateOf(0)
        private set

    fun select(index: Int) {
        tab = index.coerceIn(0, YumeTab.entries.lastIndex)
        KV.putString("android.lastTab", tab.toString())
    }

    fun restore() {
        tab = KV.getString("android.lastTab", null)?.toIntOrNull()?.takeIf { it in YumeTab.entries.indices } ?: 0
    }
    var pendingQuery by mutableStateOf<String?>(null)
    var pendingSort by mutableStateOf<Sort?>(null)

    fun openCatalog(query: String = "", sort: Sort? = null) {
        pendingQuery = query
        pendingSort = sort ?: Sort.RATING
        select(1)
    }
}

private enum class YumeTab(val title: String, val icon: ImageVector) {
    Home("Главная", Icons.Filled.Home),
    Catalog("Каталог", Icons.Filled.Search),
    Favorites("Избранное", Icons.Filled.Favorite),
    Profile("Профиль", Icons.Filled.Person),
    Settings("Настройки", Icons.Filled.Settings),
}

@Composable
fun YumeApp() {
    val favorites = app.yume.android.data.FavoritesStore.items
    androidx.compose.runtime.LaunchedEffect(Prefs.platform, favorites.map { it.id }) {
        app.yume.android.data.FavUpdater.refreshIfDue()
    }
    androidx.compose.runtime.LaunchedEffect(app.yume.android.data.AuthStore.user?.id, app.yume.android.data.AuthStore.confirmed) {
        if (app.yume.android.data.AuthStore.confirmed) app.yume.android.data.SiteListSync.syncAll()
    }
    val dark = when (Prefs.theme) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    YumeTheme(dark = dark, accent = Prefs.accent) {
        BackHandler(enabled = Nav.stack.isNotEmpty()) { Nav.pop() }
        Box(Modifier.fillMaxSize()) {
            Box(if (Nav.stack.isEmpty()) Modifier else Modifier.clearAndSetSemantics {}) {
                MainScaffold()
            }
            for (route in Nav.stack.toList()) {
                key(route.uid) {
                    val visible = androidx.compose.runtime.remember {
                        androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visibleState = visible,
                        enter = if (Prefs.reduceMotion) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.slideInHorizontally(
                            androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
                        ) { it / 4 } + androidx.compose.animation.fadeIn(),
                    ) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        when (route) {
                            is Route.Detail -> DetailScreen(route.title, route.resumeId, route.uid)
                            is Route.Reader -> ReaderScreen(route, onClose = { Nav.pop() })
                            is Route.Player -> PlayerScreen(route, onClose = { Nav.pop() })
                            is Route.SiteLog -> app.yume.android.ui.SiteLogScreen(onClose = { Nav.pop() })
                            is Route.AnySite -> app.yume.android.ui.AnySiteScreen(onClose = { Nav.pop() })
                            is Route.Stats -> app.yume.android.ui.StatsScreen(onClose = { Nav.pop() })
                            is Route.Library -> app.yume.android.ui.LibraryScreen(route.page)
                            is Route.NewInFavorites -> app.yume.android.ui.NewInFavoritesScreen(onClose = { Nav.pop() })
                            is Route.MyFiles -> app.yume.android.ui.MyFilesScreen { Nav.pop() }
                            is Route.Offline -> app.yume.android.ui.OfflineLibraryScreen(onClose = { Nav.pop() })
                            is Route.Friends -> app.yume.android.ui.FriendsScreen(onClose = { Nav.pop() })
                            is Route.FriendProfile -> app.yume.android.ui.FriendProfileScreen(route, onClose = { Nav.pop() })
                            is Route.Login -> app.yume.android.ui.LoginScreen(onClose = { Nav.pop() })
                            is Route.Novel -> NovelReaderScreen(route, onClose = { Nav.pop() })
                            is Route.Author -> AuthorScreen(route)
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainScaffold() {
    val tabs = YumeTab.entries
    val states = rememberSaveableStateHolder()
    val glass = Prefs.glass && android.os.Build.VERSION.SDK_INT >= 31
    val haze = androidx.compose.runtime.remember { dev.chrisbanes.haze.HazeState() }
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val wide = maxWidth >= 720.dp && maxHeight >= 400.dp
            val large = LocalDensity.current.fontScale > 1.18f || maxWidth < 356.dp
            val rail = if (wide) 112.dp else 0.dp
            val reserve = if (wide) 0.dp else FloatingBarHeight + 16.dp
            val source = if (glass && !wide) Modifier.haze(state = haze) else Modifier
            Box(Modifier.fillMaxSize().padding(start = rail).then(source).padding(bottom = reserve)) {
                androidx.compose.animation.Crossfade(
                    targetState = Router.tab,
                    animationSpec = androidx.compose.animation.core.tween(if (Prefs.reduceMotion) 0 else 160),
                    label = "tabs",
                ) { index ->
                    val stateKey = if (tabs[index] == YumeTab.Settings) "settings" else "$index-${Prefs.platform}"
                    states.SaveableStateProvider(stateKey) {
                        when (tabs[index]) {
                            YumeTab.Home -> HomeScreen()
                            YumeTab.Catalog -> CatalogScreen()
                            YumeTab.Favorites -> FavoritesScreen()
                            YumeTab.Profile -> ProfileScreen()
                            YumeTab.Settings -> SettingsScreen()
                        }
                    }
                }
            }
            val placement = if (wide) Modifier.align(Alignment.CenterStart).width(rail).padding(horizontal = 8.dp)
                else Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp)
            val blur = if (glass && !wide) Modifier.hazeChild(
                state = haze,
                shape = androidx.compose.foundation.shape.CircleShape,
                style = HazeStyle(tint = HazeTint(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)), blurRadius = 24.dp),
            ) else Modifier
            FloatingTabBar(
                titles = tabs.map { it.title }, icons = tabs.map { it.icon },
                selected = Router.tab, onSelect = Router::select,
                glass = glass && !wide, wide = wide, compact = large,
                modifier = placement.then(blur),
            )
        }
    }
}
