package github.zerorooot.nap511.ui.components.bar

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import github.zerorooot.nap511.ui.navigation.Route

private data class Destination(val route:Route,val label:String,val icon:ImageVector)
private val destinations=listOf(
    Destination(Route.MyFile,"网盘",Icons.Default.Cloud),
    Destination(Route.OfflineDownload,"磁力",Icons.Default.CloudDownload),
    Destination(Route.OfflineList,"任务",Icons.Default.CloudDone),
    Destination(Route.AdvancedSettings,"设置",Icons.Default.Settings)
)
fun isY115Destination(route:Route)=destinations.any{it.route==route}

@Composable
fun Y115Navigation(route:Route,visible:Boolean,onNavigate:(Route)->Unit,content:@Composable ()->Unit) {
    val show=visible && isY115Destination(route)
    val wide=LocalConfiguration.current.screenWidthDp>=840
    if(wide) {
        Row(Modifier.fillMaxSize()) {
            if(show) NavigationRail {
                destinations.forEach { item ->
                    NavigationRailItem(selected=route==item.route,onClick={onNavigate(item.route)},
                        icon={Icon(item.icon,null)},label={Text(item.label)})
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().then(if(show) Modifier.consumeWindowInsets(
                WindowInsets.navigationBars.only(WindowInsetsSides.Start)) else Modifier)) {content()}
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().then(if(show) Modifier.consumeWindowInsets(
                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier)) {content()}
            if(show) NavigationBar {
                destinations.forEach { item ->
                    NavigationBarItem(selected=route==item.route,onClick={onNavigate(item.route)},
                        icon={Icon(item.icon,null)},label={Text(item.label)})
                }
            }
        }
    }
}
