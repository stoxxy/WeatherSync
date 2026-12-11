package com.weathersync.features.navigation.integration

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.weathersync.common.ui.printToLog
import com.weathersync.common.ui.setContentWithSnackbar
import com.weathersync.features.navigation.BaseNavRule
import com.weathersync.features.navigation.presentation.ui.NavManager
import com.weathersync.features.navigation.presentation.ui.Route
import com.weathersync.features.navigation.presentation.ui.defaultTopLevelRoutes
import com.weathersync.utils.CustomResult
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavIntegrationTests {
    @get: Rule
    val composeRule = createComposeRule()

    @get: Rule
    val baseNavRule = BaseNavRule()
    @get: Rule
    val baseNavIntegrationRule = BaseNavIntegrationRule()
    private val snackbarScope = TestScope()

    @Test
    fun loadUser_isUICorrect() {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(activity = mockk(),
                    navController = baseNavIntegrationRule.navController, navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.assertRouteEquals(Route.Home)
        }
    }

    @Test
    fun completedModelImportWhileHomeVisibleRecreatesHomeAndStartsLoading() {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(activity = mockk(),
                    navController = baseNavIntegrationRule.navController, navManagerViewModel = baseNavRule.viewModel)
            }) {
            waitForIdle()
            runOnIdle {
                baseNavIntegrationRule.assertRouteEquals(Route.Home)
                assertEquals(1, baseNavRule.homeViewModels.size)
                assertEquals(CustomResult.Success, baseNavRule.homeViewModels.single().uiState.value.currentWeatherFetchResult)
                baseNavRule.homeModelRevisions.value = "replacement-model"
            }
            waitForIdle()
            runOnIdle {
                assertEquals(2, baseNavRule.homeViewModels.size)
                assertNotSame(baseNavRule.homeViewModels.first(), baseNavRule.homeViewModels.last())
                assertEquals(CustomResult.Success, baseNavRule.homeViewModels.last().uiState.value.currentWeatherFetchResult)
                coVerify(exactly = 1) { baseNavRule.homeRepositories.last().cachedSnapshot() }
                coVerify(exactly = 1) { baseNavRule.homeRepositories.last().calculateLimit(any(), false) }
            }
        }
    }

    @Test
    fun navigateToSubscription_clickOnBackButton() = runBlocking {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(
                    activity = mockk(),
                    navController = baseNavIntegrationRule.navController,
                    navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                launch {
                    baseNavRule.subscriptionInfoDatastore.setIsSubscribed(false)
                    waitForIdle()
                    onNodeWithContentDescription(Route.Premium.route,
                        useUnmergedTree = true).assertIsDisplayed().performClick()
                    assertRouteEquals(Route.Premium)
                    assertEquals(3, navController.backStack.size)

                    onNodeWithContentDescription(Icons.AutoMirrored.Default.ArrowBack.name).performClick()
                    waitForIdle()
                    assertRouteEquals(Route.Home)

                    // 2 since back stack contains of graph and current route
                    assertEquals(2, navController.backStack.size)
                }
            }
        }
    }
    @Test
    fun isSubscribed_premiumButtonNotDisplayed() = runBlocking {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(
                    activity = mockk(),
                    navController = baseNavIntegrationRule.navController,
                    navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                launch {
                    baseNavRule.subscriptionInfoDatastore.setIsSubscribed(true)
                    waitForIdle()
                    onNodeWithContentDescription(Route.Premium.route, useUnmergedTree = true).assertDoesNotExist()
                }
            }
        }
    }
    /*@Test
    fun navigateToSubscription_isSubscribedNavigatedBack() = runBlocking {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(
                    activity = mockk(),
                    navController = baseNavIntegrationRule.navController,
                    navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                launch {
                    baseNavRule.subscriptionInfoDatastore.setIsSubscribed(false)
                    waitForIdle()

                    onNodeWithContentDescription(Route.Premium.route,
                        useUnmergedTree = true).performClick()
                    assertRouteEquals(Route.Premium)
                    assertEquals(3, navController.backStack.size)

                    baseNavRule.subscriptionInfoDatastore.setIsSubscribed(true)
                    waitForIdle()

                    assertRouteEquals(Route.Home)

                    // 2 since back stack contains graph and current route
                    assertEquals(2, navController.backStack.size)
                }
            }
        }
    }*/

    @Test
    fun navigateToSameScreen_backStackIsSame() {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(activity = mockk(),
                    navController = baseNavIntegrationRule.navController, navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                val sizeBefore = navController.backStack.size
                navigateToRoute(composeRule = composeRule, Route.Home)
                val sizeAfter = navController.backStack.size
                assertEquals(sizeAfter, sizeBefore)
            }
        }
    }
    @Test
    fun pressBackOutsideOfHome_isInOutsideOfApp() = runTest {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(activity = mockk(),
                    navController = baseNavIntegrationRule.navController, navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                navigateToRoute(composeRule = composeRule, Route.ActivityPlanning)
                navController.popBackStack()
                assertRouteEquals(null)
            }
        }
    }
    @Test
    fun pressBackInHome_isInOutsideOfApp() = runTest {
        setContentWithSnackbar(composeRule = composeRule, snackbarScope = snackbarScope,
            uiContent = {
                NavManager(activity = mockk(),
                    navController = baseNavIntegrationRule.navController, navManagerViewModel = baseNavRule.viewModel)
            }) {
            baseNavIntegrationRule.apply {
                assertRouteEquals(Route.Home)
                navController.popBackStack()
                assertRouteEquals(null)
            }
        }
    }

}
