package com.azsaidi.shasha.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.azsaidi.shasha.data.Cloud
import com.azsaidi.shasha.data.Session
import com.azsaidi.shasha.data.Store

@Composable
fun ShashaNav() {
    val nav = rememberNavController()
    val context = LocalContext.current
    // "Back to home" at the end of a film: the main screen, Home tab.
    val homeAsked = remember { intArrayOf(GoHome.requests) }
    LaunchedEffect(GoHome.requests) {
        if (homeAsked[0] == GoHome.requests) return@LaunchedEffect
        homeAsked[0] = GoHome.requests
        runCatching { nav.popBackStack("home", inclusive = false) }
    }
    val downloadsAsked = remember { intArrayOf(GoDownloads.requests) }
    LaunchedEffect(GoDownloads.requests) {
        if (downloadsAsked[0] == GoDownloads.requests) return@LaunchedEffect
        downloadsAsked[0] = GoDownloads.requests
        runCatching { nav.popBackStack("home", inclusive = false) }
    }

    val start = remember {
        val accounts = Store.accounts()
        val current = Session.account
        val last = current
            ?: accounts.firstOrNull { it.id == Store.lastAccountId }
            ?: accounts.singleOrNull()
        when {
            last != null -> {
                if (current == null) Session.open(last)
                "home"
            }
            accounts.isEmpty() -> "login"
            else -> "accounts"
        }
    }

    fun resetTo(route: String) {
        nav.navigate(route) {
            popUpTo(nav.graph.id) { inclusive = true }
        }
    }

    // The Shasha account brought a playlist to a device without one, or took away the open one.
    val shown = remember { intArrayOf(Cloud.playlistsVersion) }
    LaunchedEffect(Cloud.playlistsVersion) {
        if (shown[0] == Cloud.playlistsVersion) return@LaunchedEffect
        shown[0] = Cloud.playlistsVersion
        val route = nav.currentDestination?.route ?: return@LaunchedEffect
        val choosing = route == "login" || route == "accounts"
        when {
            Session.account == null && (!choosing || Store.accounts().isEmpty() != (route == "login")) ->
                if (!route.startsWith("cloud")) resetTo(if (Store.accounts().isEmpty()) "login" else "accounts")
            Session.account != null && choosing && nav.previousBackStackEntry == null -> resetTo("home")
        }
    }

    NavHost(navController = nav, startDestination = start) {
        composable("cloud/{signUp}") { entry ->
            CloudScreen(
                signUp = entry.arguments?.getString("signUp") == "true",
                onBack = { nav.popBackStack() },
                onDone = {
                    when {
                        Session.account != null && nav.previousBackStackEntry?.destination?.route in listOf("home", "profile") -> nav.popBackStack()
                        Session.account != null -> resetTo("home")
                        else -> resetTo(if (Store.accounts().isEmpty()) "login" else "accounts")
                    }
                },
            )
        }
        composable("cloudPassword") {
            CloudScreen(signUp = false, changing = true, onBack = { nav.popBackStack() }, onDone = { nav.popBackStack() })
        }
        composable("cloudTv") {
            TvScanScreen(onBack = { nav.popBackStack() })
        }
        composable("controls") {
            ControlsScreen(onBack = { nav.popBackStack() })
        }
        composable("profile") {
            ProfileScreen(
                onBack = { nav.popBackStack() },
                onCloud = { signUp -> nav.navigate("cloud/$signUp") },
                onCloudPage = { route -> nav.navigate(route) },
            )
        }
        composable("accounts") {
            AccountsScreen(
                onOpen = { account ->
                    Session.open(account)
                    resetTo("home")
                },
                onAdd = { nav.navigate("login") },
                onEdit = { account -> nav.navigate("edit/${account.id}") },
                onEmpty = { resetTo("login") },
                onCloud = { signUp -> nav.navigate("cloud/$signUp") },
            )
        }
        composable("login") {
            LoginScreen(
                canGoBack = nav.previousBackStackEntry != null,
                onBack = { nav.popBackStack() },
                onLoggedIn = { account, auth ->
                    Session.open(account, auth)
                    // First sign-in: fetch everything now, with the progress bar showing.
                    Session.refreshAll()
                    resetTo("home")
                },
                onCloud = { signUp -> nav.navigate("cloud/$signUp") },
            )
        }
        composable("edit/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            val account = remember(id) { Store.accounts().firstOrNull { it.id == id } }
            if (account == null) {
                LaunchedEffect(Unit) { nav.popBackStack() }
            } else {
                LoginScreen(
                    canGoBack = true,
                    onBack = { nav.popBackStack() },
                    onLoggedIn = { updated, auth ->
                        Session.accountEdited(updated, auth)
                        toastSaved(context)
                        nav.popBackStack()
                    },
                    editing = account,
                )
            }
        }
        composable("home") {
            HomeScreen(
                onOpenMovie = { id -> nav.navigate("movie/$id") },
                onOpenSeries = { id -> nav.navigate("series/$id") },
                onSwitchAccount = { nav.navigate("accounts") },
                onEditAccount = { id -> nav.navigate("edit/$id") },
                onCloud = { signUp -> nav.navigate("cloud/$signUp") },
                onCloudPage = { route -> nav.navigate(route) },
                onProfile = { nav.navigate(if (Cloud.email == null) "cloud/false" else "profile") },
                onAccountRemoved = { resetTo(if (Store.accounts().isEmpty()) "login" else "accounts") },
            )
        }
        composable("movie/{id}") { entry ->
            MovieScreen(entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
        }
        composable("series/{id}") { entry ->
            SeriesScreen(entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
        }
    }

    // Long-press options menu, shared by every screen.
    ItemMenu.Host()
}

/** Asks the main screen to go back to Home (the player's "Back to home"). */
object GoHome {
    var requests by mutableIntStateOf(0)
        private set

    fun ask() {
        requests++
    }
}

/** To the Downloads page (Library tab), from a film's download button or the Home row. */
object GoDownloads {
    var requests by mutableIntStateOf(0)
        private set

    fun ask() {
        requests++
    }
}
