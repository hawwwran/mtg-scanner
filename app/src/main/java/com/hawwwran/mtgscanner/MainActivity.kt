package com.hawwwran.mtgscanner

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.hawwwran.mtgscanner.data.UNSORTED_ID
import com.hawwwran.mtgscanner.ui.decks.DeckScreen
import com.hawwwran.mtgscanner.ui.decks.DecksScreen
import com.hawwwran.mtgscanner.ui.decks.ForgeImportDialog
import com.hawwwran.mtgscanner.ui.detail.ScanDetailScreen
import com.hawwwran.mtgscanner.ui.history.CollectionValueScreen
import com.hawwwran.mtgscanner.ui.history.DeckValueScreen
import com.hawwwran.mtgscanner.ui.photo.DeckCoverScreen
import com.hawwwran.mtgscanner.ui.photo.RetakePhotoScreen
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.scan.ScanScreen
import com.hawwwran.mtgscanner.ui.settings.BackupProgress
import com.hawwwran.mtgscanner.ui.settings.SettingsScreen
import com.hawwwran.mtgscanner.ui.settings.TrashScreen
import com.hawwwran.mtgscanner.ui.theme.MtgScannerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MtgScannerTheme {
                AppNavigation()
                // Over whichever screen is shown: a deck's menu and Settings both ask it.
                ForgeImportDialog()
                BackupProgress()
            }
        }
    }
}

@Composable
private fun AppNavigation() {
    val nav = rememberNavController()
    val decks = rememberContainer().decks
    // Back from the scanner is the decks list, however it was reached (a deck's camera button,
    // Unsorted's, the list's own), and a deck opened from the scanner returns to it.
    // Single top: a double tap on the cover slot opened two camera screens.
    val openCover = { deckId: Long -> nav.navigate("decks/$deckId/cover") { launchSingleTop = true } }
    val openScanner = { deckId: Long? ->
        decks.setTarget(deckId)
        nav.navigate("scan") {
            popUpTo("decks")
            launchSingleTop = true
        }
    }
    NavHost(nav, startDestination = "decks") {
        composable("decks") {
            DecksScreen(
                onOpenDeck = { deckId, search ->
                    nav.navigate("decks/${deckId ?: UNSORTED_ID}" + search?.let { "?search=${Uri.encode(it)}" }.orEmpty())
                },
                onScanInto = openScanner,
                onScan = { openScanner(decks.target.value) },
                onSettings = { nav.navigate("settings") },
                onTakeCover = openCover,
                // Single top: a double tap opened two of them.
                onValueHistory = { deckId -> nav.navigate("decks/$deckId/value") { launchSingleTop = true } },
                onCollectionValue = { nav.navigate("value") { launchSingleTop = true } },
            )
        }
        composable("value") { CollectionValueScreen(onBack = { nav.popBackStack() }) }
        composable("decks/{deckId}/value", arguments = listOf(navArgument("deckId") { type = NavType.LongType })) { entry ->
            DeckValueScreen(deckId = entry.arguments!!.getLong("deckId").takeIf { it != UNSORTED_ID }, onBack = { nav.popBackStack() })
        }
        composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }, onTrash = { nav.navigate("trash") }) }
        composable("trash") { TrashScreen(onBack = { nav.popBackStack() }) }
        composable("scan") {
            ScanScreen(
                onBack = { nav.popBackStack() },
                onOpenDeck = { deckId -> nav.navigate("decks/${deckId ?: UNSORTED_ID}") },
                onOpenScan = { id -> nav.navigate("scans/$id") },
            )
        }
        // A deck opened from the decks list's search for the cards it found starts with that search.
        composable(
            "decks/{deckId}?search={search}",
            arguments = listOf(
                navArgument("deckId") { type = NavType.LongType },
                navArgument("search") {
                    type = NavType.StringType
                    nullable = true
                },
            ),
        ) { entry ->
            val deckId = entry.arguments!!.getLong("deckId").takeIf { it != UNSORTED_ID }
            DeckScreen(
                deckId = deckId,
                search = entry.arguments!!.getString("search"),
                onBack = { nav.popBackStack() },
                onOpenScan = { id -> nav.navigate("scans/$id") },
                onScanInto = { openScanner(deckId) },
                onTakeCover = { deckId?.let(openCover) },
                onValueHistory = { nav.navigate("decks/${deckId ?: UNSORTED_ID}/value") { launchSingleTop = true } },
            )
        }
        composable("decks/{deckId}/cover", arguments = listOf(navArgument("deckId") { type = NavType.LongType })) { entry ->
            // Pops only itself: a second onDone (a late gallery result) mustn't pop the decks list too.
            val onDone: () -> Unit = { nav.popBackStack("decks/{deckId}/cover", inclusive = true) }
            DeckCoverScreen(deckId = entry.arguments!!.getLong("deckId"), onDone = onDone)
        }
        composable("scans/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            val id = entry.arguments!!.getLong("id")
            ScanDetailScreen(id = id, onBack = { nav.popBackStack() }, onTakePhoto = { nav.navigate("scans/$id/photo") })
        }
        composable("scans/{id}/photo", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            RetakePhotoScreen(id = entry.arguments!!.getLong("id"), onDone = { nav.popBackStack() })
        }
    }
}
