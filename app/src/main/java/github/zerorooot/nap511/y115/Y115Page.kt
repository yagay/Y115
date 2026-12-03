package github.zerorooot.nap511.y115

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.theme.Nap511Theme

@Composable
fun Y115Theme(settings:SettingsRepository,content:@Composable ()->Unit){
    val state by settings.settingUiStateFlow.collectAsStateWithLifecycle()
    val dark=when(state.themeMode){
        "亮色模式"->false
        "暗色模式"->true
        else->isSystemInDarkTheme()
    }
    Nap511Theme(darkTheme=dark,dynamicColor=state.dynamicColorEnabled,content=content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Y115Page(title:String,onBack:()->Unit,dialog:Boolean=false,
    actions:@Composable RowScope.()->Unit={},content:@Composable ()->Unit){
    Scaffold(contentWindowInsets=if(dialog) WindowInsets(0,0,0,0) else ScaffoldDefaults.contentWindowInsets,
        topBar={TopAppBar(title={Text(title)},navigationIcon={TextButton(onClick=onBack){Text("返回")}},
            actions=actions,windowInsets=if(dialog) WindowInsets(0,0,0,0) else TopAppBarDefaults.windowInsets)}
    ){padding->Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()){content()}}
}
