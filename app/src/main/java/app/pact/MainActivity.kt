package app.pact

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.pact.life.DateReminders
import app.pact.ui.apps.AppListScreen
import app.pact.ui.dashboard.DashboardScreen
import app.pact.ui.dates.DateEditScreen
import app.pact.ui.finance.FinanceScreen
import app.pact.ui.detail.AppDetailScreen
import app.pact.ui.groups.GroupEditScreen
import app.pact.ui.groups.GroupListScreen
import app.pact.modules.Module
import app.pact.timers.DayTimers
import app.pact.ui.modules.BlackAndWhiteContent
import app.pact.ui.modules.HelperContent
import app.pact.ui.modules.HotspotContent
import app.pact.ui.modules.CallsContent
import app.pact.ui.modules.CodeToMacContent
import app.pact.ui.modules.MacAlertsContent
import app.pact.ui.modules.LimitsContent
import app.pact.ui.modules.ModulePage
import app.pact.ui.modules.RecordingsScreen
import app.pact.ui.modules.ModulesScreen
import app.pact.ui.modules.PaymentContent
import app.pact.ui.modules.ProtectionContent
import app.pact.ui.modules.TimersContent
import app.pact.ui.modules.WebsitesContent
import app.pact.ui.home.HomeScreen
import app.pact.ui.outbox.OutboxScreen
import app.pact.ui.settings.Permissions
import app.pact.ui.settings.SettingsScreen
import app.pact.ui.setup.SetupScreen
import app.pact.ui.theme.PactTheme
import app.pact.util.canShowNotifications
import app.pact.util.hasAccessibility
import app.pact.util.hasNotificationAccess
import app.pact.util.hasUsageAccess
import app.pact.widget.ScreenWidget

class MainActivity : ComponentActivity() {
    /** A page the widget asked for; the nav graph opens it once and clears it. */
    private val openRequest = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openRequest.value = intent?.getStringExtra(ScreenWidget.EXTRA_OPEN)
        setContent {
            PactTheme {
                PactNav(openRequest.value) { openRequest.value = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(ScreenWidget.EXTRA_OPEN)?.let { openRequest.value = it }
    }
}

@Composable
private fun PactNav(openRequest: String?, onOpened: () -> Unit) {
    val context = LocalContext.current
    val usageOk = remember { mutableStateOf(hasUsageAccess(context)) }
    val accessOk = remember { mutableStateOf(hasAccessibility(context)) }
    val notificationOk = remember { mutableStateOf(hasNotificationAccess(context)) }
    val noticeOk = remember { mutableStateOf(canShowNotifications(context)) }

    LifecycleResumeEffect(Unit) {
        usageOk.value = hasUsageAccess(context)
        accessOk.value = hasAccessibility(context)
        notificationOk.value = hasNotificationAccess(context)
        noticeOk.value = canShowNotifications(context)
        onPauseOrDispose { }
    }
    val permissions = Permissions(usageOk.value, accessOk.value, notificationOk.value, noticeOk.value)

    val navController = rememberNavController()
    // Only a fresh install starts on the permissions. Accessibility alone being off must not:
    // the payment switch turns it off on purpose, and the dashboard doesn't need it.
    val startDest = remember {
        if (usageOk.value) "home" else "setup"
    }
    val fade = tween<Float>(160)

    LaunchedEffect(openRequest) {
        if (openRequest == ScreenWidget.OPEN_SCREEN_TIME && startDest == "home") {
            navController.navigate("screen-time") { launchSingleTop = true }
        }
        if (openRequest == DayTimers.OPEN && startDest == "home") {
            navController.navigate("module/${Module.DAILY_TIMERS.id}") { launchSingleTop = true }
        }
        if (openRequest == "recordings") navController.navigate("recordings") { launchSingleTop = true }
        // A date reminder was tapped.
        if (openRequest?.startsWith(DateReminders.OPEN_DATE) == true && startDest == "home") {
            val id = openRequest.removePrefix(DateReminders.OPEN_DATE)
            if ((context.applicationContext as PactApp).dates.get(id) != null) {
                navController.navigate("date/${Uri.encode(id)}") { launchSingleTop = true }
            }
        }
        if (openRequest != null) onOpened()
    }

    NavHost(navController = navController, startDestination = startDest) {
        composable(
            route = "setup",
            enterTransition = { fadeIn(fade) },
            exitTransition = { fadeOut(fade) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(fade) },
        ) {
            SetupScreen(
                usageOk = usageOk.value,
                accessOk = accessOk.value,
                notificationOk = notificationOk.value,
                noticeOk = noticeOk.value,
                onContinue = {
                    // Back to where it was opened from (Settings); on a fresh install there is nothing behind it.
                    if (navController.previousBackStackEntry != null) {
                        navController.popBackStack()
                    } else {
                        navController.navigate("home") {
                            popUpTo("setup") { inclusive = true }
                        }
                    }
                },
            )
        }
        composable(
            route = "home",
            enterTransition = { fadeIn(fade) },
            exitTransition = { fadeOut(tween(120)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(120)) },
        ) {
            HomeScreen(
                permissionsMissing = permissions.missing.isNotEmpty(),
                accessibilityMissingOnly = permissions.missing == listOf("Accessibility"),
                onOpenSettings = { navController.navigate("settings") { launchSingleTop = true } },
                onOpenDate = { id -> navController.navigate("date/${Uri.encode(id)}") { launchSingleTop = true } },
                onNewDate = { navController.navigate("date/new") { launchSingleTop = true } },
                onNewReminder = { navController.navigate("date/new-reminder") { launchSingleTop = true } },
                onOpenFinance = { navController.navigate("finance") { launchSingleTop = true } },
            )
        }
        composable(
            route = "settings",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            SettingsScreen(
                permissions = permissions,
                onBack = { navController.popBackStack() },
                onOpenModules = { navController.navigate("modules") { launchSingleTop = true } },
                onOpenPermissions = { navController.navigate("setup") { launchSingleTop = true } },
            )
        }
        composable(
            route = "modules",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            ModulesScreen(
                onBack = { navController.popBackStack() },
                onOpenModule = { m ->
                    navController.navigate(
                        when (m) {
                            Module.SCREEN_TIME -> "screen-time"
                            Module.OUTBOX -> "outbox"
                            else -> "module/${m.id}"
                        },
                    )
                },
            )
        }
        composable(
            route = "date/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType }),
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) { entry ->
            val id = Uri.decode(entry.arguments?.getString("id") ?: return@composable)
            DateEditScreen(
                dateId = id.takeIf { it != "new" && it != "new-reminder" },
                reminder = id == "new-reminder",
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            route = "finance",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            FinanceScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "screen-time",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            DashboardScreen(
                usageOk = usageOk.value,
                accessOk = accessOk.value,
                notificationOk = notificationOk.value,
                onBack = { navController.popBackStack() },
                onOpenSetup = { navController.navigate("setup") },
                onOpenApps = {
                    navController.navigate("apps") { launchSingleTop = true }
                },
            )
        }
        composable(
            route = "outbox",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            OutboxScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "recordings",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            RecordingsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "module/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType }),
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) { entry ->
            val module = Module.byId(entry.arguments?.getString("id").orEmpty()) ?: return@composable
            ModulePage(module = module, onBack = { navController.popBackStack() }) { app ->
                when (module) {
                    Module.LIMITS -> LimitsContent(
                        onOpenApps = { navController.navigate("apps") { launchSingleTop = true } },
                        onOpenGroups = { navController.navigate("groups") { launchSingleTop = true } },
                    )
                    Module.DAILY_TIMERS -> TimersContent()
                    Module.WEBSITES -> WebsitesContent(app)
                    Module.BLACK_AND_WHITE -> BlackAndWhiteContent(app)
                    Module.PAYMENT -> PaymentContent(app)
                    Module.PROTECTION -> ProtectionContent(app, onOpenSetup = { navController.navigate("setup") })
                    Module.HELPER -> HelperContent(app)
                    Module.HOTSPOT -> HotspotContent(app)
                    Module.MAC_ALERTS -> MacAlertsContent(app)
                    Module.CODE_TO_MAC -> CodeToMacContent()
                    Module.CALLS -> CallsContent(onOpenRecordings = { navController.navigate("recordings") { launchSingleTop = true } })
                    Module.SCREEN_TIME, Module.OUTBOX -> Unit
                }
            }
        }
        composable(
            route = "apps",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            AppListScreen(
                usageOk = usageOk.value,
                onBack = { navController.popBackStack() },
                onOpenApp = { pkg ->
                    navController.navigate("detail/${Uri.encode(pkg)}")
                },
            )
        }
        composable(
            route = "detail/{pkg}",
            arguments = listOf(navArgument("pkg") { type = NavType.StringType }),
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) { entry ->
            val pkg = Uri.decode(entry.arguments?.getString("pkg") ?: return@composable)
            AppDetailScreen(
                packageName = pkg,
                onBack = { navController.popBackStack() },
                onOpenGroup = { id ->
                    navController.navigate("group/${Uri.encode(id)}")
                },
            )
        }
        composable(
            route = "groups",
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) {
            GroupListScreen(
                onBack = { navController.popBackStack() },
                onNewGroup = { navController.navigate("group/new") },
                onOpenGroup = { id ->
                    navController.navigate("group/${Uri.encode(id)}")
                },
            )
        }
        composable(
            route = "group/{groupId}",
            arguments = listOf(navArgument("groupId") { type = NavType.StringType }),
            enterTransition = { fadeIn(fade) + slideInHorizontally(tween(200)) { it / 12 } },
            exitTransition = { fadeOut(tween(100)) },
            popEnterTransition = { fadeIn(fade) },
            popExitTransition = { fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { it / 12 } },
        ) { entry ->
            val raw = Uri.decode(entry.arguments?.getString("groupId") ?: return@composable)
            val id = raw.takeIf { it != "new" }
            GroupEditScreen(
                groupId = id,
                onBack = { navController.popBackStack() },
            )
        }
    }
}
