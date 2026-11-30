package com.autka.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.autka.data.access.BackendAccessViewModel
import com.autka.feature.detail.OfferDetailRoute
import com.autka.feature.importcalc.ImportCalculatorRoute
import com.autka.feature.listings.ListingsRoute
import com.autka.feature.listings.ListingsViewModel
import com.autka.feature.map.MapRoute
import com.autka.feature.sourcehealth.SourceHealthRoute
import com.autka.feature.vin.VinDecoderRoute
import com.autka.ui.components.LocalBackendSignedIn

private object Routes {
    const val LISTINGS = "listings"
    const val DETAIL = "detail/{offerId}"
    const val MAP = "map"
    const val IMPORT_CALCULATOR = "import-calculator"
    const val VIN_DECODER = "vin-decoder"
    const val SOURCE_HEALTH = "source-health"
    fun detail(offerId: String) = "detail/$offerId"
}

@Composable
fun AutkaApp(access: BackendAccessViewModel, onSignIn: () -> Unit) {
    val navController = rememberNavController()
    val listingsViewModel: ListingsViewModel = hiltViewModel()
    val signedIn by access.signedIn.collectAsStateWithLifecycle()
    val accessOperation by access.operation.collectAsStateWithLifecycle()
    val requiresSignIn = access.enabled && signedIn == false
    val hasSession = signedIn == true

    LaunchedEffect(access, listingsViewModel) {
        access.completedSignIns.collect { listingsViewModel.refresh() }
    }

    CompositionLocalProvider(LocalBackendSignedIn provides hasSession) {
        NavHost(navController = navController, startDestination = Routes.LISTINGS) {
            composable(Routes.LISTINGS) {
                ListingsRoute(
                    onOfferClick = { id -> navController.navigate(Routes.detail(id)) },
                    onMapClick = { navController.navigate(Routes.MAP) },
                    onImportCalculatorClick = { navController.navigate(Routes.IMPORT_CALCULATOR) },
                    onVinDecoderClick = { navController.navigate(Routes.VIN_DECODER) },
                    onSourceHealthClick = { navController.navigate(Routes.SOURCE_HEALTH) },
                    viewModel = listingsViewModel,
                    onSignIn = onSignIn.takeIf { requiresSignIn },
                    canSearchOnline = !access.enabled || hasSession,
                    onSignOut = if (hasSession && accessOperation != BackendAccessViewModel.Operation.Working) {
                        access::signOut
                    } else {
                        null
                    },
                    accessOperation = accessOperation,
                )
            }
            composable(
                route = Routes.DETAIL,
                arguments = listOf(navArgument("offerId") { type = NavType.StringType }),
            ) {
                OfferDetailRoute(onBack = { navController.popBackStack() })
            }
            composable(Routes.MAP) {
                MapRoute(
                    onBack = { navController.popBackStack() },
                    onOfferClick = { id -> navController.navigate(Routes.detail(id)) },
                    viewModel = listingsViewModel,
                )
            }
            composable(Routes.IMPORT_CALCULATOR) {
                ImportCalculatorRoute(onBack = { navController.popBackStack() })
            }
            composable(Routes.VIN_DECODER) {
                VinDecoderRoute(onBack = { navController.popBackStack() })
            }
            composable(Routes.SOURCE_HEALTH) {
                SourceHealthRoute(onBack = { navController.popBackStack() })
            }
        }
    }
}
