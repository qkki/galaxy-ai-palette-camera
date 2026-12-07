package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.camera.FilterPreset
import com.example.camera.ToneStyleParams
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraCoolCyan
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSurface
import com.example.ui.theme.CameraSurfaceElevated
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SlideOutTonePad(
  visible: Boolean,
  params: ToneStyleParams,
  onStyleAxisChange: (colorShift: Float, toneShift: Float) -> Unit,
  onIntensityChange: (Float) -> Unit,
  onCollapse: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var swipeAcc by remember { mutableFloatStateOf(0f) }

  AnimatedVisibility(
    visible = visible,
    enter = fadeIn(tween(180)) + expandVertically(expandFrom = Alignment.Bottom, animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)),
    exit = fadeOut(tween(150)) + shrinkVertically(shrinkTowards = Alignment.Bottom, animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium)),
    modifier = modifier,
  ) {
    Surface(
      shape = RoundedCornerShape(22.dp),
      color = CameraSurface.copy(alpha = 0.90f),
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)
        .border(0.75.dp, CameraGlassBorder, RoundedCornerShape(22.dp))
        .draggable(
          orientation = Orientation.Vertical,
          state = rememberDraggableState { d -> swipeAcc += d; if (swipeAcc > 42f) { swipeAcc = 0f; onCollapse() } },
          onDragStopped = { swipeAcc = 0f },
        ),
    ) {
      Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ToneControlSquarePad(params.preset, params.colorShift, params.toneShift, onStyleAxisChange, Modifier.size(168.dp))
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(stringResource(R.string.label_intensity_axis), style = MaterialTheme.typography.labelMedium, color = CameraTextSecondary)
          Slider(
            value = params.intensity,
            onValueChange = onIntensityChange,
            valueRange = 0f..100f,
            modifier = Modifier.weight(1f).height(28.dp).testTag("style_intensity_slider"),
            colors = SliderDefaults.colors(thumbColor = CameraTextPrimary, activeTrackColor = CameraAmber, inactiveTrackColor = CameraSurfaceElevated),
          )
          Text("${params.intensity.roundToInt()}", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary, modifier = Modifier.width(28.dp))
        }
      }
    }
  }
}

@Composable
fun ToneControlSquarePad(
  preset: FilterPreset,
  colorShift: Float,
  toneShift: Float,
  onStyleAxisChange: (colorShift: Float, toneShift: Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  val haptic = LocalHapticFeedback.current
  val padDesc = stringResource(R.string.cd_tone_2d_pad)
  val (leftTint, rightTint) = when (preset) {
    FilterPreset.BW_CLASSIC -> Color(0xFF5A6578) to Color(0xFF8C7A68)
    FilterPreset.FUJI_PORTRAIT -> Color(0xFF3E949E) to Color(0xFFE69D73)
    FilterPreset.COOL_CINEMA -> Color(0xFF287FA8) to Color(0xFFD98B48)
    else -> CameraCoolCyan to CameraAmber
  }

  Box(
    modifier = modifier.aspectRatio(1f).clip(RoundedCornerShape(20.dp)).border(1.dp, CameraGlassBorder, RoundedCornerShape(20.dp))
      .testTag("tone_style_2d_pad").semantics { contentDescription = padDesc }
      .pointerInput(Unit) {
        detectTapGestures { off ->
          val nx = ((off.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
          val ny = (1f - (off.y / size.height) * 2f).coerceIn(-1f, 1f)
          if (abs(nx) < 0.08f && abs(ny) < 0.08f) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onStyleAxisChange(0f, 0f) }
          else onStyleAxisChange(nx, ny)
        }
      }
      .pointerInput(Unit) {
        var wasCenter = false
        detectDragGestures(
          onDragStart = { off -> onStyleAxisChange(((off.x / size.width) * 2f - 1f).coerceIn(-1f, 1f), (1f - (off.y / size.height) * 2f).coerceIn(-1f, 1f)) },
          onDrag = { ch, _ ->
            ch.consume()
            val nx = ((ch.position.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
            val ny = (1f - (ch.position.y / size.height) * 2f).coerceIn(-1f, 1f)
            val near = abs(nx) < 0.05f && abs(ny) < 0.05f
            if (near && !wasCenter) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            wasCenter = near; onStyleAxisChange(nx, ny)
          },
        )
      }
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val w = size.width; val h = size.height
      drawRect(Brush.horizontalGradient(listOf(leftTint.copy(alpha = 0.52f), Color(0xFF282B33), rightTint.copy(alpha = 0.55f))))
      drawRect(Brush.verticalGradient(listOf(Color(0xFFF6F2EA).copy(alpha = 0.38f), Color.Transparent, Color(0xFF060709).copy(alpha = 0.72f))))
      for (ix in 1 until 12) for (iy in 1 until 12) {
        val c = ix == 6 && iy == 6; val ax = ix == 6 || iy == 6
        drawCircle(Color.White.copy(alpha = when { c -> 0.65f; ax -> 0.34f; else -> 0.22f }), if (c) 2.2.dp.toPx() else 1.1.dp.toPx(), Offset(w * ix / 12f, h * iy / 12f))
      }
      val center = Offset(((colorShift + 1f) * 0.5f * w).coerceIn(12.dp.toPx(), w - 12.dp.toPx()), ((1f - toneShift) * 0.5f * h).coerceIn(12.dp.toPx(), h - 12.dp.toPx()))
      drawCircle(Color.Black.copy(alpha = 0.38f), 13.dp.toPx(), center)
      drawCircle(Color.White, 10.5.dp.toPx(), center, style = Stroke(2.2.dp.toPx()))
      drawCircle(if (colorShift >= 0f) rightTint else leftTint, 5.dp.toPx(), center)
    }
    Text(stringResource(R.string.axis_bright), fontSize = 9.sp, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
    Text(stringResource(R.string.axis_contrast), fontSize = 9.sp, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
    Text(stringResource(R.string.axis_cool), fontSize = 9.sp, color = Color.White.copy(alpha = 0.78f), modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
    Text(stringResource(R.string.axis_warm), fontSize = 9.sp, color = Color.White.copy(alpha = 0.78f), modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
  }
}
