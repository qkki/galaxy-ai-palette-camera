package com.example.composition

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSuccess
import com.example.ui.theme.CameraTextPrimary
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Composition reticle, rule-of-thirds points, FILL_CENTER subject box, and guidance pill (zero compose when OFF). */
@Composable
fun CompositionOverlay(state: CompositionUiState, modifier: Modifier = Modifier) {
  if (!state.isEnabled) return
  val subject = state.primarySubject
  val tilt = state.tilt

  Box(modifier = modifier.fillMaxSize().testTag("composition_overlay")) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val fw = (subject?.frameDimensions?.width ?: 480).coerceAtLeast(1).toFloat()
      val fh = (subject?.frameDimensions?.height ?: 640).coerceAtLeast(1).toFloat()
      val scale = max(size.width / fw, size.height / fh)
      val scaledW = fw * scale; val scaledH = fh * scale
      val ox = (size.width - scaledW) * 0.5f; val oy = (size.height - scaledH) * 0.5f
      fun pt(nx: Float, ny: Float) = Offset(ox + nx * scaledW, oy + ny * scaledH)

      listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f).forEach { (px, py) ->
        val p = pt(px, py)
        val isTgt = subject != null && abs(px - state.targetPoint.first) < 0.05f && abs(py - state.targetPoint.second) < 0.05f
        val c = if (isTgt) (if (state.isOptimalReady) CameraSuccess else CameraAmber) else Color.White.copy(alpha = 0.42f)
        drawCircle(c, if (isTgt) 5.dp.toPx() else 2.8.dp.toPx(), p)
        if (isTgt) drawCircle(c.copy(alpha = 0.45f), 11.dp.toPx(), p, style = Stroke(1.3.dp.toPx()))
      }

      subject?.let { subj ->
        val tl = pt(subj.box.left, subj.box.top)
        val br = pt(subj.box.right, subj.box.bottom)
        val c = when {
          state.isOptimalReady -> CameraSuccess
          subj.scene == CompositionSceneType.PET -> Color(0xFF38BDF8)
          subj.scene == CompositionSceneType.ARCHITECTURE -> Color(0xFFA78BFA)
          else -> CameraAmber
        }
        drawSceneSubjectFrame(tl, br, subj.scene, c)
        if (!state.isOptimalReady) {
          drawLine(c.copy(alpha = 0.5f), pt(subj.box.centerX, subj.box.centerY), pt(state.targetPoint.first, state.targetPoint.second), 1.2.dp.toPx(), pathEffect = DASH)
        }
      }

      val center = Offset(size.width * 0.5f, size.height * 0.5f)
      val rc = if (tilt.isLeveled) CameraSuccess else Color.White.copy(alpha = 0.80f)
      if (tilt.mode == LevelMode.OVERHEAD) drawOverheadCrosshair(center, tilt.overheadOffsetX, tilt.overheadOffsetY, rc, tilt.isLeveled)
      else drawHorizonReticle(center, tilt.rollDegrees, rc, tilt.isLeveled)
    }

    val hintRes = state.hint.messageRes
    AnimatedVisibility(
      visible = hintRes != null || subject != null,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 86.dp),
    ) {
      Row(
        modifier = Modifier.clip(CircleShape).background(Color(0xA6101216))
          .border(0.75.dp, if (state.isOptimalReady) CameraSuccess.copy(alpha = 0.7f) else CameraGlassBorder, CircleShape)
          .padding(horizontal = 12.dp, vertical = 6.dp).testTag("composition_hint_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(if (state.isOptimalReady) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome, null, tint = if (state.isOptimalReady) CameraSuccess else CameraAmber, modifier = Modifier.size(14.dp))
        subject?.let { Text(stringResource(it.scene.labelRes), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = CameraAmber) }
        if (hintRes != null) {
          if (subject != null) Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.55f))
          Text(stringResource(hintRes), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = if (state.isOptimalReady) CameraSuccess else CameraTextPrimary)
        }
      }
    }
  }
}

private val DASH = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))

private fun DrawScope.drawSceneSubjectFrame(tl: Offset, br: Offset, scene: CompositionSceneType, color: Color) {
  val w = (br.x - tl.x).coerceAtLeast(24f); val h = (br.y - tl.y).coerceAtLeast(24f)
  val c = min(w, h) * 0.22f; val sw = 2.dp.toPx()
  drawLine(color, tl, Offset(tl.x + c, tl.y), sw); drawLine(color, tl, Offset(tl.x, tl.y + c), sw)
  drawLine(color, Offset(br.x, tl.y), Offset(br.x - c, tl.y), sw); drawLine(color, Offset(br.x, tl.y), Offset(br.x, tl.y + c), sw)
  drawLine(color, Offset(tl.x, br.y), Offset(tl.x + c, br.y), sw); drawLine(color, Offset(tl.x, br.y), Offset(tl.x, br.y - c), sw)
  drawLine(color, br, Offset(br.x - c, br.y), sw); drawLine(color, br, Offset(br.x, br.y - c), sw)

  when (scene) {
    CompositionSceneType.PORTRAIT -> drawLine(color.copy(alpha = 0.45f), Offset(tl.x + w * 0.2f, tl.y + h * 0.28f), Offset(br.x - w * 0.2f, tl.y + h * 0.28f), 1.dp.toPx())
    CompositionSceneType.PET -> drawCircle(color.copy(alpha = 0.55f), 4.dp.toPx(), Offset((tl.x + br.x) * 0.5f, (tl.y + br.y) * 0.5f), style = Stroke(1.3.dp.toPx()))
    CompositionSceneType.ARCHITECTURE -> drawLine(color.copy(alpha = 0.42f), Offset((tl.x + br.x) * 0.5f, tl.y), Offset((tl.x + br.x) * 0.5f, br.y), 1.dp.toPx(), pathEffect = DASH)
    CompositionSceneType.GENERAL -> Unit
  }
}

private fun DrawScope.drawHorizonReticle(center: Offset, roll: Float, color: Color, leveled: Boolean) {
  val span = 34.dp.toPx(); val gap = 10.dp.toPx(); val sw = if (leveled) 2.2.dp.toPx() else 1.5.dp.toPx()
  drawLine(color.copy(alpha = 0.42f), Offset(center.x - span - 10.dp.toPx(), center.y), Offset(center.x - span - 2.dp.toPx(), center.y), 1.3.dp.toPx())
  drawLine(color.copy(alpha = 0.42f), Offset(center.x + span + 2.dp.toPx(), center.y), Offset(center.x + span + 10.dp.toPx(), center.y), 1.3.dp.toPx())
  rotate(degrees = -roll, pivot = center) {
    drawLine(color, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), sw)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), sw)
    drawCircle(color, if (leveled) 3.dp.toPx() else 2.2.dp.toPx(), center)
  }
}

private fun DrawScope.drawOverheadCrosshair(center: Offset, ox: Float, oy: Float, color: Color, leveled: Boolean) {
  val maxTravel = 44.dp.toPx(); val cross = 11.dp.toPx(); val sw = if (leveled) 2.2.dp.toPx() else 1.5.dp.toPx()
  drawCircle(color.copy(alpha = 0.55f), 16.dp.toPx(), center, style = Stroke(1.3.dp.toPx()))
  drawLine(color.copy(alpha = 0.55f), Offset(center.x - cross, center.y), Offset(center.x + cross, center.y), 1.1.dp.toPx())
  drawLine(color.copy(alpha = 0.55f), Offset(center.x, center.y - cross), Offset(center.x, center.y + cross), 1.1.dp.toPx())
  val bubble = Offset(center.x + (ox * 160f).coerceIn(-maxTravel, maxTravel), center.y - (oy * 160f).coerceIn(-maxTravel, maxTravel))
  drawCircle(color, 9.dp.toPx(), bubble, style = Stroke(sw))
  if (leveled) drawCircle(color.copy(alpha = 0.35f), 15.dp.toPx(), center)
}
