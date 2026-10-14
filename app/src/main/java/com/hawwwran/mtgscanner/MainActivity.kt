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
import com.hawwwran.mtgscanner.ui.detail.ScanDetailScreen
import com.hawwwran.mtgscanner.ui.list.ScanListScreen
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
                onOpenList = { nav.navigate("scans") },
                onOpenScan = { id -> nav.navigate("scans/$id") },
            )
        }
        composable("scans") {
            ScanListScreen(
                onBack = { nav.popBackStack() },
                onOpenScan = { id -> nav.navigate("scans/$id") },
            )
        }
        composable("scans/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            ScanDetailScreen(id = entry.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
        }
    }
}
