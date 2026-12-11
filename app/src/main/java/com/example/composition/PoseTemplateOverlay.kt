package com.example.composition

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CameraAmber

private val POSE_DASH = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))

/**
 * High-speed vector semi-transparent pose reference overlay (no bitmaps, zero GC churn).
 * Drawn aligned to the active composition region and supports horizontal mirroring.
 */
@Composable
fun PoseTemplateCanvas(
  pose: PoseTemplate,
  isMirrored: Boolean,
  anchorRect: NormalizedRect?,
  modifier: Modifier = Modifier,
) {
  if (pose == PoseTemplate.NONE) return
  Canvas(modifier = modifier.fillMaxSize()) {
    val cx = anchorRect?.centerX?.let { it * size.width } ?: (size.width * 0.5f)
    val cy = anchorRect?.centerY?.let { it * size.height } ?: (size.height * 0.52f)
    val boxH = (anchorRect?.height ?: 0.62f).coerceIn(0.46f, 0.78f) * size.height
    val boxW = boxH * 0.58f
    val dir = if (isMirrored) -1f else 1f
    val stroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val glowStroke = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val lineColor = Color.White.copy(alpha = 0.52f)
    val glowColor = CameraAmber.copy(alpha = 0.16f)

    fun px(nx: Float) = cx + nx * boxW * dir
    fun py(ny: Float) = cy + (ny - 0.5f) * boxH

    when (pose) {
      PoseTemplate.SOLO_STANDING -> drawSoloStanding(::px, ::py, boxW, stroke, glowStroke, lineColor, glowColor)
      PoseTemplate.HALF_BODY_CHIC -> drawHalfBodyChic(::px, ::py, boxW, stroke, glowStroke, lineColor, glowColor)
      PoseTemplate.WALKING_CANDID -> drawWalkingCandid(::px, ::py, boxW, stroke, glowStroke, lineColor, glowColor)
      PoseTemplate.COUPLE_COZY -> drawCoupleCozy(::px, ::py, boxW, stroke, glowStroke, lineColor, glowColor)
      PoseTemplate.BESTIES_DUO -> drawBestiesDuo(::px, ::py, boxW, stroke, glowStroke, lineColor, glowColor)
      PoseTemplate.NONE -> Unit
    }
  }
}

private fun DrawScope.drawPersonContour(
  headX: Float,
  headY: Float,
  headR: Float,
  shoulders: Pair<Offset, Offset>,
  hips: Pair<Offset, Offset>,
  limbs: List<List<Offset>>,
  stroke: Stroke,
  glowStroke: Stroke,
  color: Color,
  glow: Color,
) {
  drawCircle(glow, headR, Offset(headX, headY), style = glowStroke)
  drawCircle(color, headR, Offset(headX, headY), style = stroke)

  val torso = Path().apply {
    moveTo(shoulders.first.x, shoulders.first.y)
    lineTo(shoulders.second.x, shoulders.second.y)
    lineTo(hips.second.x, hips.second.y)
    lineTo(hips.first.x, hips.first.y)
    close()
  }
  drawPath(torso, glow, style = glowStroke)
  drawPath(torso, color, style = stroke)

  for (pts in limbs) {
    if (pts.size < 2) continue
    val p = Path().apply {
      moveTo(pts[0].x, pts[0].y)
      for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
    }
    drawPath(p, glow, style = glowStroke)
    drawPath(p, color, style = stroke)
  }
}

private fun DrawScope.drawSoloStanding(
  px: (Float) -> Float, py: (Float) -> Float, boxW: Float,
  stroke: Stroke, glow: Stroke, c: Color, gc: Color,
) {
  val r = boxW * 0.115f
  drawPersonContour(
    headX = px(0.03f), headY = py(0.14f), headR = r,
    shoulders = Offset(px(-0.17f), py(0.27f)) to Offset(px(0.19f), py(0.25f)),
    hips = Offset(px(-0.12f), py(0.51f)) to Offset(px(0.15f), py(0.51f)),
    limbs = listOf(
      listOf(Offset(px(-0.17f), py(0.27f)), Offset(px(-0.24f), py(0.41f)), Offset(px(-0.11f), py(0.50f))), // hand on hip
      listOf(Offset(px(0.19f), py(0.25f)), Offset(px(0.25f), py(0.42f)), Offset(px(0.21f), py(0.56f))),   // relaxed arm
      listOf(Offset(px(-0.09f), py(0.51f)), Offset(px(-0.12f), py(0.73f)), Offset(px(-0.13f), py(0.92f))), // weight leg
      listOf(Offset(px(0.10f), py(0.51f)), Offset(px(0.16f), py(0.71f)), Offset(px(0.05f), py(0.90f))),   // crossed leg
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
}

private fun DrawScope.drawHalfBodyChic(
  px: (Float) -> Float, py: (Float) -> Float, boxW: Float,
  stroke: Stroke, glow: Stroke, c: Color, gc: Color,
) {
  val r = boxW * 0.175f
  drawPersonContour(
    headX = px(-0.02f), headY = py(0.24f), headR = r,
    shoulders = Offset(px(-0.26f), py(0.43f)) to Offset(px(0.24f), py(0.46f)),
    hips = Offset(px(-0.21f), py(0.84f)) to Offset(px(0.20f), py(0.84f)),
    limbs = listOf(
      listOf(Offset(px(-0.26f), py(0.43f)), Offset(px(-0.30f), py(0.66f)), Offset(px(-0.08f), py(0.76f))),
      listOf(Offset(px(0.24f), py(0.46f)), Offset(px(0.29f), py(0.60f)), Offset(px(0.11f), py(0.37f))), // hand near cheek/collar
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
}

private fun DrawScope.drawWalkingCandid(
  px: (Float) -> Float, py: (Float) -> Float, boxW: Float,
  stroke: Stroke, glow: Stroke, c: Color, gc: Color,
) {
  val r = boxW * 0.11f
  drawPersonContour(
    headX = px(0.06f), headY = py(0.14f), headR = r,
    shoulders = Offset(px(-0.14f), py(0.26f)) to Offset(px(0.20f), py(0.28f)),
    hips = Offset(px(-0.11f), py(0.51f)) to Offset(px(0.14f), py(0.51f)),
    limbs = listOf(
      listOf(Offset(px(-0.14f), py(0.26f)), Offset(px(-0.28f), py(0.39f)), Offset(px(-0.23f), py(0.53f))),
      listOf(Offset(px(0.20f), py(0.28f)), Offset(px(0.30f), py(0.41f)), Offset(px(0.18f), py(0.50f))),
      listOf(Offset(px(-0.08f), py(0.51f)), Offset(px(-0.21f), py(0.72f)), Offset(px(-0.27f), py(0.91f))),
      listOf(Offset(px(0.10f), py(0.51f)), Offset(px(0.20f), py(0.72f)), Offset(px(0.28f), py(0.92f))),
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
}

private fun DrawScope.drawCoupleCozy(
  px: (Float) -> Float, py: (Float) -> Float, boxW: Float,
  stroke: Stroke, glow: Stroke, c: Color, gc: Color,
) {
  val r = boxW * 0.10f
  drawPersonContour(
    headX = px(-0.16f), headY = py(0.16f), headR = r,
    shoulders = Offset(px(-0.34f), py(0.28f)) to Offset(px(-0.03f), py(0.28f)),
    hips = Offset(px(-0.30f), py(0.54f)) to Offset(px(-0.05f), py(0.54f)),
    limbs = listOf(
      listOf(Offset(px(-0.34f), py(0.28f)), Offset(px(-0.38f), py(0.46f)), Offset(px(-0.33f), py(0.60f))),
      listOf(Offset(px(-0.26f), py(0.54f)), Offset(px(-0.26f), py(0.74f)), Offset(px(-0.27f), py(0.91f))),
      listOf(Offset(px(-0.10f), py(0.54f)), Offset(px(-0.10f), py(0.74f)), Offset(px(-0.11f), py(0.91f))),
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
  drawPersonContour(
    headX = px(0.14f), headY = py(0.21f), headR = r * 0.94f,
    shoulders = Offset(px(0.01f), py(0.32f)) to Offset(px(0.31f), py(0.32f)),
    hips = Offset(px(0.03f), py(0.56f)) to Offset(px(0.27f), py(0.56f)),
    limbs = listOf(
      listOf(Offset(px(0.01f), py(0.32f)), Offset(px(-0.07f), py(0.41f)), Offset(px(-0.12f), py(0.36f))), // leaning arm
      listOf(Offset(px(0.31f), py(0.32f)), Offset(px(0.34f), py(0.49f)), Offset(px(0.27f), py(0.58f))),
      listOf(Offset(px(0.08f), py(0.56f)), Offset(px(0.08f), py(0.75f)), Offset(px(0.07f), py(0.91f))),
      listOf(Offset(px(0.22f), py(0.56f)), Offset(px(0.24f), py(0.75f)), Offset(px(0.23f), py(0.91f))),
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
}

private fun DrawScope.drawBestiesDuo(
  px: (Float) -> Float, py: (Float) -> Float, boxW: Float,
  stroke: Stroke, glow: Stroke, c: Color, gc: Color,
) {
  val r = boxW * 0.098f
  drawPersonContour(
    headX = px(-0.19f), headY = py(0.18f), headR = r,
    shoulders = Offset(px(-0.36f), py(0.30f)) to Offset(px(-0.04f), py(0.31f)),
    hips = Offset(px(-0.32f), py(0.55f)) to Offset(px(-0.07f), py(0.55f)),
    limbs = listOf(
      listOf(Offset(px(-0.36f), py(0.30f)), Offset(px(-0.43f), py(0.20f)), Offset(px(-0.36f), py(0.10f))), // wave/peace sign
      listOf(Offset(px(-0.27f), py(0.55f)), Offset(px(-0.28f), py(0.75f)), Offset(px(-0.29f), py(0.91f))),
      listOf(Offset(px(-0.12f), py(0.55f)), Offset(px(-0.09f), py(0.75f)), Offset(px(-0.14f), py(0.91f))),
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
  drawPersonContour(
    headX = px(0.18f), headY = py(0.22f), headR = r,
    shoulders = Offset(px(0.02f), py(0.33f)) to Offset(px(0.34f), py(0.33f)),
    hips = Offset(px(0.06f), py(0.57f)) to Offset(px(0.30f), py(0.57f)),
    limbs = listOf(
      listOf(Offset(px(0.34f), py(0.33f)), Offset(px(0.41f), py(0.46f)), Offset(px(0.29f), py(0.55f))),
      listOf(Offset(px(0.11f), py(0.57f)), Offset(px(0.10f), py(0.76f)), Offset(px(0.09f), py(0.91f))),
      listOf(Offset(px(0.25f), py(0.57f)), Offset(px(0.29f), py(0.76f)), Offset(px(0.21f), py(0.91f))),
    ),
    stroke = stroke, glowStroke = glow, color = c, glow = gc,
  )
}

/** Miniature wireframe preview icon for Composition Scheme selection chips. */
@Composable
fun PlanWireframeIcon(scheme: CompositionScheme, tint: Color, modifier: Modifier = Modifier) {
  Canvas(modifier = modifier) {
    val w = size.width
    val h = size.height
    drawRoundRect(tint.copy(alpha = 0.45f), Offset.Zero, Size(w, h), CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
    when (scheme) {
      CompositionScheme.RULE_OF_THIRDS -> {
        drawLine(tint.copy(alpha = 0.35f), Offset(w / 3f, 0f), Offset(w / 3f, h), 0.8.dp.toPx())
        drawLine(tint.copy(alpha = 0.35f), Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), 0.8.dp.toPx())
        drawCircle(tint, 2.2.dp.toPx(), Offset(w / 3f, h * 0.36f))
      }
      CompositionScheme.HALF_PORTRAIT -> {
        drawCircle(tint, 2.2.dp.toPx(), Offset(w * 0.5f, h * 0.34f))
        drawRoundRect(tint.copy(alpha = 0.85f), Offset(w * 0.28f, h * 0.52f), Size(w * 0.44f, h * 0.42f), CornerRadius(2.dp.toPx()), style = Stroke(1.1.dp.toPx()))
      }
      CompositionScheme.ENV_WIDE -> {
        drawCircle(tint, 1.8.dp.toPx(), Offset(w * 0.32f, h * 0.62f))
        drawLine(tint.copy(alpha = 0.45f), Offset(0f, h * 0.72f), Offset(w, h * 0.72f), 0.8.dp.toPx(), pathEffect = POSE_DASH)
      }
      CompositionScheme.CENTER_SYMMETRY -> {
        drawLine(tint.copy(alpha = 0.35f), Offset(w * 0.5f, 0f), Offset(w * 0.5f, h), 0.8.dp.toPx())
        drawRoundRect(tint, Offset(w * 0.3f, h * 0.22f), Size(w * 0.4f, h * 0.56f), CornerRadius(2.dp.toPx()), style = Stroke(1.1.dp.toPx()))
      }
      CompositionScheme.AUTO_SMART -> {
        drawCircle(tint, 2.dp.toPx(), Offset(w * 0.5f, h * 0.5f))
        drawRoundRect(tint, Offset(w * 0.22f, h * 0.2f), Size(w * 0.56f, h * 0.6f), CornerRadius(2.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = POSE_DASH))
      }
    }
  }
}
