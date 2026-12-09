package com.example.subwayminipopup.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.service.SubwayOverlayService

private data class Tab(val icon: String, val label: String)

private val TABS = listOf(
    Tab("🚇", "전광판"),
    Tab("🗺️", "노선도"),
    Tab("⏱️", "도착 정보"),
    Tab("🚌", "버스"),
)

/** 앱 맨 바깥: 아래 탭(전광판 / 노선도 / 도착 정보 / 버스) */
@Composable
fun AppRoot(
    fontScale: Float,
    onFontScaleChange: (Float) -> Unit,
    themeMode: Int = AppPrefs.THEME_DARK,
    onThemeModeChange: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var arrivalRequest by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = tab != 0) { tab = 0 }

    fun openArrivals(name: String?) {
        arrivalRequest = name
        tab = 2
    }

    fun setDestination(name: String) {
        prefs.destination = name
        prefs.pushRecent(name)
        SubwayOverlayService.send(ctx, SubwayOverlayService.ACTION_SET_DESTINATION, name)
        tab = 0
    }

    Box(Modifier.fillMaxSize().background(SubwayPalette.Background)) {
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = SubwayPalette.Text,
            bottomBar = {
                Column {
                    Hairline()
                    NavigationBar(containerColor = SubwayPalette.Card, tonalElevation = 0.dp) {
                        TABS.forEachIndexed { i, t ->
                            NavigationBarItem(
                                selected = tab == i,
                                onClick = { tab = i },
                                icon = { Text(t.icon, fontSize = 22.sp) },
                                label = {
                                    Text(
                                        t.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (tab == i) FontWeight.ExtraBold else FontWeight.Medium,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedTextColor = SubwayPalette.Text,
                                    unselectedTextColor = SubwayPalette.SubText,
                                    indicatorColor = SubwayPalette.Blue.copy(alpha = 0.25f),
                                ),
                            )
                        }
                    }
                }
            },
        ) { pad ->
            when (tab) {
                0 -> HomeScreen(
                    fontScale = fontScale,
                    onFontScaleChange = onFontScaleChange,
                    pad = pad,
                    onOpenArrivals = ::openArrivals,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                )
                1 -> LineMapScreen(
                    pad = pad,
                    onPickDestination = ::setDestination,
                    onOpenArrivals = { openArrivals(it) },
                )
                2 -> ArrivalScreen(
                    pad = pad,
                    requested = arrivalRequest,
                    onRequestHandled = { arrivalRequest = null },
                )
                else -> BusScreen(pad = pad)
            }
        }
    }
}
