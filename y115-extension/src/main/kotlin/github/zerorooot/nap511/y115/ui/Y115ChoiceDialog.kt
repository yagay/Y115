package github.zerorooot.nap511.y115
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun Y115ChoiceDialog(title:String,choices:List<String>,onDismiss:()->Unit,onChoose:(Int)->Unit) {
    AlertDialog(onDismissRequest=onDismiss,title={Text(title)},text={Column {
        choices.forEachIndexed { index,label ->
            ListItem(headlineContent={Text(label)},modifier=Modifier.fillMaxWidth().clickable{onDismiss();onChoose(index)})
        }
    }},confirmButton={TextButton(onClick=onDismiss){Text("取消")}})
}
