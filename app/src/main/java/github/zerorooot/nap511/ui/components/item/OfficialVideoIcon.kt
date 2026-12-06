package github.zerorooot.nap511.ui.components.item

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Text icon for the official native quality category when no server preview image exists. */
@Composable
internal fun OfficialVideoIcon(label:String,modifier:Modifier=Modifier){
    Box(modifier=modifier,contentAlignment=Alignment.Center){
        Text(
            text=label,
            color=MaterialTheme.colorScheme.onPrimaryContainer,
            fontSize=12.sp,
            fontWeight=FontWeight.SemiBold,
            maxLines=1,
            softWrap=false,
            modifier=Modifier.background(MaterialTheme.colorScheme.primaryContainer,RoundedCornerShape(5.dp))
                .padding(horizontal=4.dp,vertical=3.dp)
        )
    }
}
