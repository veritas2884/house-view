package app.houseview.client

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.Date

// The system already sends minute ticks. A fresh reading on resume covers sleep.
@Composable
internal fun wallMinute(): Date {
    val context = LocalContext.current
    var now by remember { mutableStateOf(Date()) }
    LifecycleResumeEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { now = Date() }
        }
        val times = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, times, ContextCompat.RECEIVER_NOT_EXPORTED)
        now = Date()
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return now
}

@Composable
internal fun LockedClock(temperature: String?, condition: String?) {
    val now = wallMinute()
    val time = DateFormat.getTimeFormat(LocalContext.current).format(now)
    val locale = LocalConfiguration.current.locales[0]
    val date = DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEEMMMd"), now)
    val weather = listOfNotNull(temperature, condition)
        .filter { it.isNotBlank() && it != "—" }.joinToString("  ·  ").ifEmpty { "Weather unavailable" }
    val minute = (now.time / 60_000 % 9).toInt()
    val shift = if (ValueAnimator.areAnimatorsEnabled()) 3.dp else 0.dp
    Column(
        Modifier.fillMaxWidth().padding(5.dp)
            .offset(shift * (minute % 3 - 1), shift * (minute / 3 - 1))
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(date.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        BasicText(time, style = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Light,
            fontSize = 80.sp, textAlign = TextAlign.Center),
            autoSize = TextAutoSize.StepBased(24.sp, 80.sp, 2.sp),
            maxLines = 1)
        Text(weather, color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    }
}
