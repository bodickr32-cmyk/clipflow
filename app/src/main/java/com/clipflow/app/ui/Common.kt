package com.clipflow.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clipflow.app.data.ClipStatus

private val avatarColors = listOf(C.Lime, C.Violet, Color(0xFF4FD1C5), Color(0xFFFF8A4C))

@Composable
fun Avatar(initials: String, seed: String, size: Dp = 46.dp, ring: Boolean = false) {
    val color = avatarColors[(seed.hashCode() and 0x7fffffff) % avatarColors.size]
    Box(
        Modifier.size(size).clip(CircleShape).background(color)
            .then(if (ring) Modifier.border(2.dp, C.Lime, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Text(initials, color = C.Bg, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.34f).sp) }
}

@Composable
fun StatusBadge(status: ClipStatus) {
    val (label, bg, fg) = when (status) {
        ClipStatus.QUEUED -> Triple("В очереди", C.VioletSoft, C.VioletText)
        ClipStatus.UPLOADING -> Triple("Загружается", C.VioletSoft, C.VioletText)
        ClipStatus.PROCESSING -> Triple("Обработка", C.VioletSoft, C.VioletText)
        ClipStatus.IN_DRAFTS -> Triple("В черновиках", C.LimeSoft, C.Lime)
        ClipStatus.READY -> Triple("Пора публиковать", C.LimeSoft, C.Lime)
        ClipStatus.SENT -> Triple("Открыт в TikTok", C.LimeSoft, C.Lime)
        ClipStatus.PUBLISHED -> Triple("Опубликован", C.LimeSoft, C.Lime)
        ClipStatus.FAILED -> Triple("Ошибка", C.RedSoft, C.Red)
    }
    Text(
        label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(bg).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    number: Boolean = false,
    minLines: Int = 1,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = modifier,
        minLines = minLines,
        singleLine = minLines == 1,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = when { number -> KeyboardType.Number; secret -> KeyboardType.Password; else -> KeyboardType.Text },
        ),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = C.Lime, unfocusedBorderColor = C.Line,
            focusedContainerColor = C.Surface, unfocusedContainerColor = C.Surface,
            focusedLabelColor = C.Lime, unfocusedLabelColor = C.Muted, cursorColor = C.Lime,
        ),
    )
}
