package com.pipi.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pipi.client.ui.theme.PipiColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
private val dateFormat = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
private val dateTimeFormat = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

fun formatTime(ms: Long): String = timeFormat.format(Date(ms))
fun formatDate(ms: Long): String = dateFormat.format(Date(ms))
fun formatDateTime(ms: Long): String = dateTimeFormat.format(Date(ms))

@Composable
fun pipiFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = PipiColors.SurfaceHigh,
    unfocusedContainerColor = PipiColors.SurfaceHigh,
    focusedBorderColor = PipiColors.Primary,
    unfocusedBorderColor = PipiColors.Outline,
    cursorColor = PipiColors.Primary,
    focusedTextColor = PipiColors.Text,
    unfocusedTextColor = PipiColors.Text,
    focusedLabelColor = PipiColors.Primary,
    unfocusedLabelColor = PipiColors.Muted,
    focusedPlaceholderColor = PipiColors.Muted,
    unfocusedPlaceholderColor = PipiColors.Muted,
)

@Composable
fun ScreenTitle(title: String, subtitle: String? = null, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = PipiColors.Text)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = PipiColors.Muted)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = PipiColors.Muted,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
fun Avatar(name: String, online: Boolean? = null, size: Int = 44) {
    val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val hue = (name.hashCode().toUInt() % 360u).toFloat()
    val color = Color.hsl(hue, 0.45f, 0.42f)
    Box(contentAlignment = Alignment.BottomEnd) {
        Box(
            modifier = Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center,
        ) {
            Text(initial, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
        }
        if (online != null) {
            Box(
                modifier = Modifier
                    .size((size / 3.2f).dp)
                    .clip(CircleShape)
                    .background(PipiColors.Background)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (online) PipiColors.Online else PipiColors.Offline),
            )
        }
    }
}

@Composable
fun MonoText(text: String, color: Color = PipiColors.Muted) {
    Text(text, color = color, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun EmptyState(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = PipiColors.Text, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = PipiColors.Muted, textAlign = TextAlign.Center)
    }
}

@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = PipiColors.Muted) },
        singleLine = true,
        shape = MaterialTheme.shapes.large,
        colors = pipiFieldColors(),
    )
}
