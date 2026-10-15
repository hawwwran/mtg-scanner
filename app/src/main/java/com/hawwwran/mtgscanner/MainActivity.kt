package com.hawwwran.mtgscanner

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
import com.hawwwran.mtgscanner.ui.detail.ScanDetailScreen
import com.hawwwran.mtgscanner.ui.rememberContainer
import com.hawwwran.mtgscanner.ui.scan.ScanScreen
import com.hawwwran.mtgscanner.ui.theme.MtgScannerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MtgScannerTheme { AppNavigation() } }
    }
}

@Composable
private fun AppNavigation() {
    val nav = rememberNavController()
    NavHost(nav, startDestination = "scan") {
        composable("scan") {
            ScanScreen(
                onOpenList = { nav.navigate("decks") },
                onOpenScan = { id -> nav.navigate("scans/$id") },
            )
        }
        composable("decks") {
            DecksScreen(
                onBack = { nav.popBackStack() },
                onOpenDeck = { deckId -> nav.navigate("decks/${deckId ?: UNSORTED_ID}") },
            )
        }
        composable("decks/{deckId}", arguments = listOf(navArgument("deckId") { type = NavType.LongType })) { entry ->
            val deckId = entry.arguments!!.getLong("deckId").takeIf { it != UNSORTED_ID }
            val decks = rememberContainer().decks
            DeckScreen(
                deckId = deckId,
                onBack = { nav.popBackStack() },
                onOpenScan = { id -> nav.navigate("scans/$id") },
                onScanInto = {
                    decks.setTarget(deckId)
                    nav.popBackStack("scan", inclusive = false)
                },
            )
        }
        composable("scans/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            ScanDetailScreen(id = entry.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
        }
    }
}
