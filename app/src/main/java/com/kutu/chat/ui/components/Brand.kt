package com.kutu.chat.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kutu.chat.domain.Providers
import com.kutu.chat.ui.theme.KutuBrand

/**
 * CodeMate logosu: ultra sade monokrom obsidyen kare üzerinde fırçalanmış platin/gümüş `< ◆ >` amblemi.
 * Launcher ikonuyla birebir aynı geometrik kimliği paylaşır.
 */
@Composable
fun KutuLogo(size: Dp = 56.dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(KutuBrand.obsidianGradient)
            .border(
                width = (size * 0.025f).coerceIn(0.75.dp, 1.5.dp),
                brush = Brush.linearGradient(
                    listOf(Color(0x55FFFFFF), Color(0x18CBD5E1), Color(0x3894A3B8)),
                ),
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val silverBrush = Brush.linearGradient(
                colors = listOf(Color(0xFFFFFFFF), Color(0xFFD8DEE8), Color(0xFF949DAA)),
                start = Offset(w * 0.2f, h * 0.2f),
                end = Offset(w * 0.8f, h * 0.82f),
            )
            val strokeW = (w * 0.088f).coerceAtLeast(1.4f)
            val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)

            // Üst yüzey ince cam yansıması
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x28FFFFFF), Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.16f),
                    radius = w * 0.65f,
                ),
                radius = w * 0.65f,
                center = Offset(w * 0.5f, h * 0.16f),
            )

            // Sol köşeli parantez (<)
            val leftChevron = Path().apply {
                moveTo(w * 0.36f, h * 0.31f)
                lineTo(w * 0.18f, h * 0.50f)
                lineTo(w * 0.36f, h * 0.69f)
            }
            drawPath(leftChevron, brush = silverBrush, style = stroke)

            // Sağ köşeli parantez (>)
            val rightChevron = Path().apply {
                moveTo(w * 0.64f, h * 0.31f)
                lineTo(w * 0.82f, h * 0.50f)
                lineTo(w * 0.64f, h * 0.69f)
            }
            drawPath(rightChevron, brush = silverBrush, style = stroke)

            // Merkez elmas çekirdek (◆)
            val diamond = Path().apply {
                moveTo(w * 0.50f, h * 0.32f)
                lineTo(w * 0.625f, h * 0.50f)
                lineTo(w * 0.50f, h * 0.68f)
                lineTo(w * 0.375f, h * 0.50f)
                close()
            }
            drawPath(diamond, brush = silverBrush)

            // Sağ yüzey metalik faset gölgesi
            val rightFacet = Path().apply {
                moveTo(w * 0.50f, h * 0.32f)
                lineTo(w * 0.625f, h * 0.50f)
                lineTo(w * 0.50f, h * 0.68f)
                close()
            }
            drawPath(rightFacet, color = Color(0x29090B0E))
        }
    }
}

/** Sağlayıcıyı ayırt eden küçük renkli nokta. */
@Composable
fun ProviderDot(provider: String, size: Dp = 8.dp, modifier: Modifier = Modifier) {
    val color = Providers.byId(provider)?.color?.let { Color(it) } ?: MaterialTheme.colorScheme.outline
    Box(modifier = modifier.size(size).clip(CircleShape).background(color))
}

/** "Yazıyor" göstergesi: sırayla zıplayan üç nokta. */
@Composable
fun TypingDots(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val offset by transition.animateFloat(
                initialValue = 0f, targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 1100
                        0f at index * 140 using FastOutSlowInEasing
                        -6f at index * 140 + 220 using FastOutSlowInEasing
                        0f at index * 140 + 440
                    },
                    repeatMode = RepeatMode.Restart,
                ),
                label = "dot$index",
            )
            Box(
                Modifier.size(8.dp).graphicsLayer { translationY = offset * density }.clip(CircleShape).background(color.copy(alpha = 0.85f)),
            )
        }
    }
}
