package com.dijia1124.plusplusbattery.ui.nav

import androidx.compose.ui.graphics.vector.ImageVector

data class NavRoute(
    val route: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val label: String,
)
