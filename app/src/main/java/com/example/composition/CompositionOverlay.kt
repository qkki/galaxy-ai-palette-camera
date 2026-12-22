package com.example.composition

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CameraEnhance
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSuccess
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary
import java.util.Locale
import kotlin.math.abs

private val MintAccent = Color(0xFFB7F36D)
private val WireframeGreen = Color(0xFF34D399)

/**
 * Reference-grade 4-Step AI Photography Guidance Overlay:
 * - Top 4-Step Progress Bar: (1) Distance -> (2) Height -> (3) Angle -> (4) Pose + Mute toggle
 * - Stage 1 (Distance): Live estimated meter readout + Near-Optimal-Far bar + "就这样拍" button
 * - Stage 2 (Height): Precision vertical/horizontal height crosshair + Waist/Chest/Eye cue
 * - Stage 3 (Angle): Dual-circle 1:1 AR overlap reticle
 * - Stage 4 (Pose): Framing lock box + "可以拍了" + Pose Reference picker & countdown arc
 */
@Composable
fun CompositionOverlay(
  state: CompositionUiState,
  uiRotationDegrees: Float = 0f,
  onResetSubjectLock: () -> Unit = {},
  onToggleVoice: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val ar = state.arTarget
  val tilt = state.tilt
  val g = state.guided
  val directive = state.semanticDirective

  val animOx by animateFloatAsState(ar.offsetX, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f), label = "arX")
  val animOy by animateFloatAsState(ar.offsetY, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f), label = "arY")
  val animHeightDelta by animateFloatAsState(g.heightDeltaNorm, spring(stiffness = Spring.StiffnessMediumLow), label = "hDelta")
  val animUiRot by animateFloatAsState(uiRotationDegrees, spring(stiffness = Spring.StiffnessMediumLow), label = "uiRot")
  val reticleColor by animateColorAsState(if (ar.isLocked) MintAccent else CameraAmber, label = "arCol")

  Box(modifier = modifier.fillMaxSize().testTag("composition_overlay")) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val center = Offset(size.width * 0.5f, size.height * 0.5f)
      val sw = size.width
      val sh = size.height

      // Faint minimalist rule-of-thirds intersections
      listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f).forEach { (px, py) ->
        drawCircle(Color.White.copy(alpha = 0.24f), 1.8.dp.toPx(), Offset(px * sw, py * sh))
      }

      val reticleFrozenAtCenter = ar.isLocked || state.isReticleHardLocked || state.isLensTransitioning || state.pendingZoomTargetRatio != null

      // Green wireframe framing box BEFORE zoom switch (zoom-in crop or pull-back wide box)
      val previewBox = state.pendingZoomFrameBox
      if (previewBox != null && state.pendingZoomTargetRatio != null) {
        val left = previewBox.left * sw
        val top = previewBox.top * sh
        val boxW = (previewBox.width * sw).coerceAtLeast(48.dp.toPx())
        val boxH = (previewBox.height * sh).coerceAtLeast(48.dp.toPx())
        drawRoundRect(
          color = WireframeGreen.copy(alpha = 0.08f),
          topLeft = Offset(left, top),
          size = Size(boxW, boxH),
          cornerRadius = CornerRadius(12.dp.toPx()),
        )
        drawRoundRect(
          color = WireframeGreen,
          topLeft = Offset(left, top),
          size = Size(boxW, boxH),
          cornerRadius = CornerRadius(12.dp.toPx()),
          style = Stroke(
            width = 2.6.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(14.dp.toPx(), 7.dp.toPx()), 0f),
          ),
        )
        val cornerLen = (minOf(boxW, boxH) * 0.22f).coerceIn(18.dp.toPx(), 34.dp.toPx())
        val cw = 3.6.dp.toPx()
        val right = left + boxW
        val bottom = top + boxH
        // Top-left
        drawLine(WireframeGreen, Offset(left, top), Offset(left + cornerLen, top), cw, StrokeCap.Round)
        drawLine(WireframeGreen, Offset(left, top), Offset(left, top + cornerLen), cw, StrokeCap.Round)
        // Top-right
        drawLine(WireframeGreen, Offset(right - cornerLen, top), Offset(right, top), cw, StrokeCap.Round)
        drawLine(WireframeGreen, Offset(right, top), Offset(right, top + cornerLen), cw, StrokeCap.Round)
        // Bottom-left
        drawLine(WireframeGreen, Offset(left, bottom - cornerLen), Offset(left, bottom), cw, StrokeCap.Round)
        drawLine(WireframeGreen, Offset(left, bottom), Offset(left + cornerLen, bottom), cw, StrokeCap.Round)
        // Bottom-right
        drawLine(WireframeGreen, Offset(right, bottom - cornerLen), Offset(right, bottom), cw, StrokeCap.Round)
        drawLine(WireframeGreen, Offset(right - cornerLen, bottom), Offset(right, bottom), cw, StrokeCap.Round)
      }

      if (state.isLensTransitioning) {
        if (reticleFrozenAtCenter) {
          val ringRadius = 21.dp.toPx()
          drawCircle(WireframeGreen.copy(alpha = 0.20f), ringRadius + 6.dp.toPx(), center)
          drawCircle(WireframeGreen, ringRadius, center, style = Stroke(2.4.dp.toPx()))
          drawCircle(WireframeGreen, 4.5.dp.toPx(), center)
        } else {
          drawCircle(Color.White.copy(alpha = 0.8f), 4.dp.toPx(), center)
        }
        return@Canvas
      }

      // Subject framing bracket (amber during locking/distance, mint-green in Angle/Pose lock)
      val subjBox = state.primarySubject?.box
      if (subjBox != null && previewBox == null && (g.stage == GuidanceStage.LOCKING || g.stage == GuidanceStage.DISTANCE || g.stage == GuidanceStage.POSE)) {
        val boxColor = if (g.stage == GuidanceStage.POSE || state.isReticleHardLocked) MintAccent.copy(alpha = 0.85f) else CameraAmber.copy(alpha = 0.78f)
        val rectLeft = subjBox.left * sw
        val rectTop = subjBox.top * sh
        val rectW = (subjBox.width * sw).coerceAtLeast(36.dp.toPx())
        val rectH = (subjBox.height * sh).coerceAtLeast(36.dp.toPx())
        drawRoundRect(
          color = boxColor,
          topLeft = Offset(rectLeft, rectTop),
          size = Size(rectW, rectH),
          cornerRadius = CornerRadius(10.dp.toPx()),
          style = Stroke(width = if (g.stage == GuidanceStage.POSE) 1.8.dp.toPx() else 1.4.dp.toPx()),
        )
      }

      when (g.stage) {
        GuidanceStage.LOCKING, GuidanceStage.DISTANCE -> {
          if (reticleFrozenAtCenter) {
            drawCircle(WireframeGreen.copy(alpha = 0.18f), 25.dp.toPx(), center)
            drawCircle(WireframeGreen, 19.dp.toPx(), center, style = Stroke(2.2.dp.toPx()))
            drawCircle(WireframeGreen, 4.dp.toPx(), center)
          } else {
            drawCircle(Color.White.copy(alpha = 0.85f), 3.5.dp.toPx(), center)
          }
          drawHorizonTicks(center, tilt.rollDegrees - uiRotationDegrees, if (tilt.isLeveled) MintAccent else Color.White.copy(alpha = 0.55f))
        }
        GuidanceStage.HEIGHT -> {
          // Reference-video Height Precision Crosshair & Vertical Balance Indicator
          val crossColor = if (g.heightOk) MintAccent else Color.White.copy(alpha = 0.85f)
          val spanX = 95.dp.toPx()
          val spanY = 120.dp.toPx()
          drawLine(crossColor.copy(alpha = 0.75f), Offset(center.x - spanX, center.y), Offset(center.x + spanX, center.y), 1.3.dp.toPx())
          drawLine(crossColor.copy(alpha = 0.75f), Offset(center.x, center.y - spanY), Offset(center.x, center.y + spanY), 1.3.dp.toPx())

          // Moving vertical bubble gauge showing phone height offset vs target level
          val indicatorY = (center.y + animHeightDelta * 74.dp.toPx()).coerceIn(center.y - spanY, center.y + spanY)
          if (reticleFrozenAtCenter) {
            drawCircle(WireframeGreen.copy(alpha = 0.18f), 23.dp.toPx(), center)
            drawCircle(WireframeGreen, 18.dp.toPx(), center, style = Stroke(2.2.dp.toPx()))
            drawCircle(WireframeGreen, 4.dp.toPx(), center)
          } else {
            drawCircle(crossColor, 6.dp.toPx(), Offset(center.x, center.y), style = Stroke(1.6.dp.toPx()))
          }
          drawLine(
            color = if (g.heightOk) MintAccent else CameraAmber,
            start = Offset(center.x - 16.dp.toPx(), indicatorY),
            end = Offset(center.x + 16.dp.toPx(), indicatorY),
            strokeWidth = 2.6.dp.toPx(),
            cap = StrokeCap.Round,
          )
        }
        GuidanceStage.ANGLE -> {
          // Two-circle overlap AR Reticle ("移动手机，让两个圆重合") — strictly pinned to center when locked!
          val target = if (reticleFrozenAtCenter) center else Offset(
            (center.x + animOx * sw).coerceIn(28.dp.toPx(), sw - 28.dp.toPx()),
            (center.y + animOy * sh).coerceIn(48.dp.toPx(), sh - 48.dp.toPx()),
          )
          if (!reticleFrozenAtCenter) {
            drawLine(reticleColor.copy(alpha = 0.75f), center, target, 1.4.dp.toPx(), cap = StrokeCap.Round)
          }
          val ringRadius = if (reticleFrozenAtCenter) 21.dp.toPx() else 23.dp.toPx()
          if (reticleFrozenAtCenter) drawCircle(MintAccent.copy(alpha = 0.22f), ringRadius + 7.dp.toPx(), target)
          drawCircle(if (reticleFrozenAtCenter) MintAccent else reticleColor, ringRadius, target, style = Stroke(width = if (reticleFrozenAtCenter) 2.5.dp.toPx() else 1.8.dp.toPx()))
          drawCircle(if (reticleFrozenAtCenter) MintAccent else Color.White, 5.dp.toPx(), center)
          drawHorizonTicks(center, tilt.rollDegrees - uiRotationDegrees, if (tilt.isLeveled) MintAccent else Color.White.copy(alpha = 0.65f))
        }
        GuidanceStage.POSE -> {
          val ringRadius = 21.dp.toPx()
          drawCircle(MintAccent.copy(alpha = 0.16f), ringRadius + 6.dp.toPx(), center)
          drawCircle(MintAccent, ringRadius, center, style = Stroke(2.2.dp.toPx()))
          if (state.bestTakeProgress > 0.02f) {
            val progRadius = ringRadius + 5.dp.toPx()
            drawArc(
              color = MintAccent,
              startAngle = -90f,
              sweepAngle = 360f * state.bestTakeProgress,
              useCenter = false,
              topLeft = Offset(center.x - progRadius, center.y - progRadius),
              size = Size(progRadius * 2f, progRadius * 2f),
              style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round),
            )
          }
          drawCircle(MintAccent, 4.5.dp.toPx(), center)
        }
      }
    }

    val snapQuarter = ((uiRotationDegrees.toInt() % 360) + 360) % 360
    val bannerAlign = when (snapQuarter) {
      90 -> Alignment.CenterEnd
      270 -> Alignment.CenterStart
      180 -> Alignment.BottomCenter
      else -> Alignment.TopCenter
    }

    // Top 4-Step Progress Bar + Primary Guidance Pill (rotates cleanly on landscape)
    Column(
      modifier = Modifier
        .align(bannerAlign)
        .padding(top = 8.dp, start = 10.dp, end = 10.dp)
        .rotateWithLayout(snapQuarter, animUiRot),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        GuidedFourStepStepper(
          guided = g,
          modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Box(
          modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color(0xAD101216))
            .border(0.75.dp, if (state.isVoiceEnabled) MintAccent.copy(alpha = 0.7f) else CameraGlassBorder, CircleShape)
            .clickable { onToggleVoice() }
            .testTag("voice_coach_toggle_button"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            if (state.isVoiceEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
            stringResource(R.string.cd_toggle_voice_coach),
            tint = if (state.isVoiceEnabled) MintAccent else CameraTextSecondary,
            modifier = Modifier.size(16.dp),
          )
        }
      }

      // Auto-Perceived Scene Category Pill (Person / Object / Scenery) + Optimal Auto-Plan tag
      val detectedSubj = state.primarySubject
      val sceneIcon = when (detectedSubj?.scene) {
        CompositionSceneType.PORTRAIT -> Icons.Rounded.Person
        CompositionSceneType.PET -> Icons.Rounded.Pets
        CompositionSceneType.ARCHITECTURE -> Icons.Rounded.Apartment
        CompositionSceneType.LANDSCAPE -> Icons.Rounded.Landscape
        CompositionSceneType.GENERAL -> Icons.Rounded.Category
        null -> Icons.Rounded.CenterFocusStrong
      }
      val sceneDisplay = if (detectedSubj != null) {
        val macroStr = stringResource(detectedSubj.scene.macro.labelRes)
        val detailStr = stringResource(detectedSubj.scene.labelRes)
        val optimalSchemeStr = state.activePlan?.let { stringResource(it.labelRes) }
        if (optimalSchemeStr != null) {
          stringResource(R.string.scene_perceived_with_plan_fmt, macroStr, detailStr, optimalSchemeStr)
        } else {
          stringResource(R.string.scene_perceived_fmt, macroStr, detailStr)
        }
      } else {
        stringResource(R.string.scene_scanning_types)
      }

      Row(
        modifier = Modifier
          .clip(CircleShape)
          .background(Color(0xAD101216))
          .border(0.6.dp, if (detectedSubj != null) MintAccent.copy(alpha = 0.55f) else CameraGlassBorder, CircleShape)
          .padding(horizontal = 10.dp, vertical = 4.dp)
          .testTag("scene_perception_badge"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        Icon(sceneIcon, null, tint = if (detectedSubj != null) MintAccent else CameraAmber, modifier = Modifier.size(14.dp))
        Text(
          text = sceneDisplay,
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = if (detectedSubj != null) Color.White else CameraTextSecondary,
        )
      }

      // Main Stage Prompt Capsule
      val pendingTarget = state.pendingZoomTargetRatio
      val headlineText = when {
        pendingTarget != null -> {
          val fmtRes = if (state.pendingZoomIsPullOut) R.string.zoom_preview_pull_out_fmt else R.string.zoom_preview_switch_fmt
          String.format(Locale.CHINA, stringResource(fmtRes), pendingTarget)
        }
        state.isLensTransitioning -> stringResource(R.string.comp_status_lens_switching)
        g.stage == GuidanceStage.LOCKING -> stringResource(R.string.stage_locking)
        g.stage == GuidanceStage.DISTANCE -> when {
          g.distanceOk -> stringResource(R.string.dist_ok)
          g.estimatedMeters > 2.7f -> stringResource(R.string.comp_hint_move_closer)
          g.estimatedMeters < 0.7f -> stringResource(R.string.comp_hint_step_back)
          else -> stringResource(R.string.dist_checking)
        }
        g.stage == GuidanceStage.HEIGHT -> when {
          g.heightOk -> stringResource(R.string.height_ok)
          g.heightDeltaNorm < -0.15f -> String.format(Locale.CHINA, stringResource(R.string.height_move_down_cm), g.phoneHeightCmDelta.coerceAtLeast(5))
          g.heightDeltaNorm > 0.15f -> String.format(Locale.CHINA, stringResource(R.string.height_move_up_cm), g.phoneHeightCmDelta.coerceAtLeast(5))
          else -> stringResource(R.string.height_checking)
        }
        g.stage == GuidanceStage.ANGLE -> if (ar.isLocked || state.isReticleHardLocked) stringResource(R.string.comp_hint_ar_locked) else stringResource(R.string.angle_align_circles)
        g.stage == GuidanceStage.POSE -> when {
          state.bestTakeProgress > 0.02f -> stringResource(R.string.pose_capturing_soon)
          else -> stringResource(R.string.pose_ready_title)
        }
        else -> stringResource(directive.diagnosis.labelRes)
      }

      val isPositiveCue = pendingTarget != null || (!state.isLensTransitioning && (
        (g.stage == GuidanceStage.DISTANCE && g.distanceOk) ||
          (g.stage == GuidanceStage.HEIGHT && g.heightOk) ||
          (g.stage == GuidanceStage.ANGLE && (ar.isLocked || state.isReticleHardLocked)) ||
          g.stage == GuidanceStage.POSE
        ))

      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(14.dp))
          .background(Color(0xBF121418))
          .border(0.75.dp, if (pendingTarget != null) WireframeGreen else if (isPositiveCue) MintAccent.copy(alpha = 0.8f) else CameraGlassBorder, RoundedCornerShape(14.dp))
          .clickable { onResetSubjectLock() }
          .padding(horizontal = 14.dp, vertical = 7.dp)
          .testTag("composition_hint_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (isPositiveCue) {
          Icon(Icons.Rounded.CheckCircle, null, tint = if (pendingTarget != null) WireframeGreen else MintAccent, modifier = Modifier.size(16.dp))
        }
        Text(
          headlineText,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = if (pendingTarget != null) WireframeGreen else if (isPositiveCue) MintAccent else CameraTextPrimary,
        )
        Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.45f))
        Text(
          stringResource(R.string.comp_score_format, state.aestheticScore),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = if (state.aestheticScore >= 85) MintAccent else CameraAmber,
          modifier = Modifier.testTag("live_aesthetic_score"),
        )
      }

      // High-visibility Backlight Auto-Flash & Effective Distance Banner
      val flashTipRes = state.flashDistanceTipRes
      if (state.isBacklitFlashActive && flashTipRes != null) {
        val flashTint = if (state.isFlashDistanceOptimal) MintAccent else CameraAmber
        Row(
          modifier = Modifier
            .clip(CircleShape)
            .background(Color(0xCC16181D))
            .border(0.8.dp, flashTint.copy(alpha = 0.85f), CircleShape)
            .padding(horizontal = 11.dp, vertical = 5.dp)
            .testTag("flash_backlight_alert_banner"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Icon(Icons.Rounded.FlashOn, null, tint = flashTint, modifier = Modifier.size(14.dp))
          Text(
            text = "${stringResource(R.string.flash_auto_on_prefix)} · ${stringResource(flashTipRes)}",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = flashTint,
          )
        }
      }

      // Secondary Vertical Height Cue / Zoom Preview Locked Tip / Pose Instruction Sub-Prompt
      val subCue = when {
        pendingTarget != null -> stringResource(R.string.zoom_preview_locked_tip)
        state.isLensTransitioning -> null
        g.stage == GuidanceStage.HEIGHT -> stringResource(g.targetHeightCue.labelRes)
        g.stage == GuidanceStage.POSE -> {
          val poseArray = listOf(R.string.pose_tip_1, R.string.pose_tip_2, R.string.pose_tip_3, R.string.pose_tip_4)
          stringResource(poseArray[g.activePoseTipIndex.coerceIn(0, poseArray.lastIndex)])
        }
        else -> directive.directorCue.messageRes?.let { stringResource(it) }
      }
      if (subCue != null) {
        Text(
          text = subCue,
          style = MaterialTheme.typography.labelSmall,
          color = if (pendingTarget != null) WireframeGreen else Color.White.copy(alpha = 0.92f),
          modifier = Modifier
            .clip(CircleShape)
            .background(Color(0x99101216))
            .padding(horizontal = 11.dp, vertical = 4.dp)
            .testTag("director_cue_banner"),
        )
      }
    }
  }
}

@Composable
private fun GuidedFourStepStepper(
  guided: GuidedStepState,
  modifier: Modifier = Modifier,
) {
  val steps = listOf(
    GuidanceStage.DISTANCE to guided.distanceOk,
    GuidanceStage.HEIGHT to guided.heightOk,
    GuidanceStage.ANGLE to guided.angleOk,
    GuidanceStage.POSE to guided.poseOk,
  )
  Row(
    modifier = modifier
      .clip(CircleShape)
      .background(Color(0xB8101216))
      .border(0.6.dp, CameraGlassBorder, CircleShape)
      .padding(horizontal = 8.dp, vertical = 5.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    steps.forEachIndexed { idx, (stage, completed) ->
      val active = guided.stage == stage
      val pillBg = when {
        active -> MintAccent
        else -> Color.Transparent
      }
      val fg = when {
        active -> CameraBlack
        completed || guided.stage.stepIndex > stage.stepIndex -> MintAccent
        else -> CameraTextPrimary.copy(alpha = 0.55f)
      }
      Row(
        modifier = Modifier
          .clip(CircleShape)
          .background(pillBg)
          .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Box(
          modifier = Modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(
              when {
                active -> CameraBlack.copy(alpha = 0.14f)
                completed || guided.stage.stepIndex > stage.stepIndex -> MintAccent
                else -> Color.White.copy(alpha = 0.22f)
              }
            ),
          contentAlignment = Alignment.Center,
        ) {
          if (completed || guided.stage.stepIndex > stage.stepIndex) {
            Icon(Icons.Rounded.Check, null, tint = CameraBlack, modifier = Modifier.size(10.dp))
          } else {
            Text("${stage.stepIndex}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = fg)
          }
        }
        Text(
          stringResource(stage.labelRes),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
          color = fg,
        )
      }
      if (idx < steps.lastIndex) {
        Box(Modifier.width(8.dp).height(1.dp).background(Color.White.copy(alpha = 0.28f)))
      }
    }
  }
}

@Composable
private fun DistanceAndHeightGuidanceCard(
  guided: GuidedStepState,
) {
  Column(
    modifier = Modifier
      .widthIn(max = 320.dp)
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .background(Color(0xD914161A))
      .border(0.75.dp, CameraGlassBorder, RoundedCornerShape(16.dp))
      .padding(horizontal = 14.dp, vertical = 10.dp)
      .testTag("distance_guidance_card"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = String.format(Locale.CHINA, stringResource(R.string.dist_approx_m), guided.estimatedMeters),
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.Bold,
      color = Color.White,
    )

    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(stringResource(R.string.dist_near), style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
      Canvas(modifier = Modifier.weight(1f).height(18.dp)) {
        val cy = size.height * 0.65f
        drawLine(Color.White.copy(alpha = 0.25f), Offset(0f, cy), Offset(size.width, cy), 4.dp.toPx(), StrokeCap.Round)
        drawLine(MintAccent.copy(alpha = 0.85f), Offset(size.width * 0.24f, cy), Offset(size.width * 0.58f, cy), 4.dp.toPx(), StrokeCap.Round)

        val px = (guided.distanceProgress * size.width).coerceIn(6.dp.toPx(), size.width - 6.dp.toPx())
        val tri = Path().apply {
          moveTo(px, cy - 3.dp.toPx())
          lineTo(px - 5.dp.toPx(), cy - 11.dp.toPx())
          lineTo(px + 5.dp.toPx(), cy - 11.dp.toPx())
          close()
        }
        drawPath(tri, Color.White)
      }
      Text(stringResource(R.string.dist_far), style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
    }

    // Live vertical phone elevation sensor bar & quantified height prompt
    val heightPrompt = when {
      abs(guided.heightDeltaNorm) <= 0.24f -> stringResource(R.string.height_sensor_ok_fmt, stringResource(guided.targetHeightCue.labelRes))
      guided.heightDeltaNorm < 0f -> String.format(Locale.CHINA, stringResource(R.string.height_sensor_lower_fmt), guided.phoneHeightCmDelta.coerceAtLeast(5))
      else -> String.format(Locale.CHINA, stringResource(R.string.height_sensor_raise_fmt), guided.phoneHeightCmDelta.coerceAtLeast(5))
    }
    val heightIcon = when {
      abs(guided.heightDeltaNorm) <= 0.24f -> Icons.Rounded.CheckCircle
      guided.heightDeltaNorm < 0f -> Icons.Rounded.ArrowDownward
      else -> Icons.Rounded.ArrowUpward
    }
    val heightColor = if (abs(guided.heightDeltaNorm) <= 0.24f) MintAccent else CameraAmber
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(10.dp))
        .background(Color.White.copy(alpha = 0.06f))
        .padding(horizontal = 10.dp, vertical = 6.dp)
        .testTag("vertical_height_sensor_row"),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(heightIcon, null, tint = heightColor, modifier = Modifier.size(15.dp))
      Text(
        text = heightPrompt,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = heightColor,
        modifier = Modifier.weight(1f),
      )
      Icon(Icons.Rounded.SwapVert, null, tint = CameraTextSecondary, modifier = Modifier.size(14.dp))
    }
  }
}

private fun Modifier.rotateWithLayout(snapQuarter: Int, animatedDegrees: Float): Modifier =
  this.layout { measurable, constraints ->
    val swapAxes = snapQuarter == 90 || snapQuarter == 270
    val childConstraints = if (swapAxes) {
      constraints.copy(
        minWidth = constraints.minHeight,
        maxWidth = constraints.maxHeight,
        minHeight = constraints.minWidth,
        maxHeight = constraints.maxWidth,
      )
    } else constraints
    val placeable = measurable.measure(childConstraints)
    val layoutW = if (swapAxes) placeable.height else placeable.width
    val layoutH = if (swapAxes) placeable.width else placeable.height
    layout(layoutW, layoutH) {
      placeable.placeWithLayer(
        x = (layoutW - placeable.width) / 2,
        y = (layoutH - placeable.height) / 2,
      ) {
        rotationZ = animatedDegrees
      }
    }
  }

/**
 * Bottom Guided Composition Strip above Lens Bar:
 * - Stage 1 Distance & Vertical Height Gauge Card (auto-advances; no redundant button)
 * - Auto-selected optimal composition scheme (no manual Plan 1/2/3 cards)
 * - Expandable Pose Reference Sheet ("姿势参考")
 * - Action row: Recompose ("重新构图"), Auto-Lens & Best-Take chips, and Pose Reference trigger
 */
@Composable
fun CompositionControlStrip(
  state: CompositionUiState,
  onRecompose: () -> Unit = {},
  onTogglePoseSheet: () -> Unit = {},
  onSelectPoseTip: (Int) -> Unit = {},
  onToggleAutoLens: () -> Unit,
  onToggleBestTake: () -> Unit,
  isCompactLandscape: Boolean = false,
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val haptic = LocalHapticFeedback.current
  val g = state.guided

  Column(
    modifier = modifier.widthIn(max = 600.dp).padding(horizontal = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    // Stage 1 Distance & Height Card lives strictly inside bottom deck column (zero overlap!)
    if (g.stage == GuidanceStage.DISTANCE && !state.isLensTransitioning) {
      if (isCompactLandscape) {
        val hTag = when {
          abs(g.heightDeltaNorm) <= 0.24f -> stringResource(R.string.height_ok)
          g.heightDeltaNorm < 0f -> String.format(Locale.CHINA, stringResource(R.string.height_move_down_cm), g.phoneHeightCmDelta.coerceAtLeast(5))
          else -> String.format(Locale.CHINA, stringResource(R.string.height_move_up_cm), g.phoneHeightCmDelta.coerceAtLeast(5))
        }
        Row(
          modifier = Modifier
            .clip(CircleShape)
            .background(Color(0xD914161A))
            .border(0.75.dp, CameraGlassBorder, CircleShape)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .testTag("distance_guidance_card"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(String.format(Locale.CHINA, stringResource(R.string.dist_approx_m), g.estimatedMeters), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color.White)
          Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
          Text(hTag, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = if (abs(g.heightDeltaNorm) <= 0.24f) MintAccent else CameraAmber)
        }
      } else {
        DistanceAndHeightGuidanceCard(guided = g)
      }
    }

    // Expandable Pose Reference Card Drawer
    AnimatedVisibility(visible = g.showPoseSheet, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
      val poseTips = listOf(R.string.pose_tip_1, R.string.pose_tip_2, R.string.pose_tip_3, R.string.pose_tip_4)
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(16.dp))
          .background(Color(0xDE12141A))
          .border(0.75.dp, MintAccent.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
          .padding(10.dp)
          .testTag("pose_reference_sheet"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        poseTips.forEachIndexed { idx, res ->
          val active = g.activePoseTipIndex == idx
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(if (active) MintAccent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.05f))
              .border(0.6.dp, if (active) MintAccent else Color.Transparent, RoundedCornerShape(10.dp))
              .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectPoseTip(idx) }
              .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(Icons.Rounded.AccessibilityNew, null, tint = if (active) MintAccent else CameraTextSecondary, modifier = Modifier.size(16.dp))
            Text(stringResource(res), style = MaterialTheme.typography.labelSmall, color = if (active) MintAccent else CameraTextPrimary)
          }
        }
      }
    }

    // Recompose · Auto-Lens · Auto-Take · Pose Tips Row
    Row(
      modifier = Modifier
        .clip(CircleShape)
        .background(Color(0xAD101216))
        .border(0.6.dp, CameraGlassBorder, CircleShape)
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      HudFeatureChip(
        icon = Icons.Rounded.CropFree,
        label = if (g.stage == GuidanceStage.POSE) stringResource(R.string.hud_continue_comp) else stringResource(R.string.hud_recompose),
        active = false,
        testTag = "recompose_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onRecompose() },
      )
      HudFeatureChip(
        icon = Icons.Rounded.CenterFocusStrong,
        label = stringResource(R.string.ar_auto_lens),
        active = state.autoLensEnabled,
        testTag = "auto_lens_toggle_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleAutoLens() },
      )
      HudFeatureChip(
        icon = Icons.Rounded.CameraEnhance,
        label = stringResource(R.string.ar_best_take),
        active = state.autoBestTakeEnabled,
        testTag = "best_take_toggle_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleBestTake() },
      )
      HudFeatureChip(
        icon = Icons.Rounded.AccessibilityNew,
        label = stringResource(R.string.hud_pose_tips),
        active = g.showPoseSheet,
        testTag = "pose_reference_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onTogglePoseSheet() },
      )
    }
  }
}

@Composable
private fun HudFeatureChip(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  active: Boolean,
  testTag: String,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .clip(CircleShape)
      .background(if (active) MintAccent.copy(alpha = 0.22f) else Color.Transparent)
      .border(0.6.dp, if (active) MintAccent else CameraGlassBorder, CircleShape)
      .clickable(onClick = onClick)
      .padding(horizontal = 9.dp, vertical = 4.dp)
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Icon(icon, null, tint = if (active) MintAccent else CameraTextSecondary, modifier = Modifier.size(13.dp))
    Text(label, style = MaterialTheme.typography.labelSmall, color = if (active) MintAccent else CameraTextSecondary)
  }
}

private fun DrawScope.drawHorizonTicks(center: Offset, roll: Float, color: Color) {
  val span = 30.dp.toPx(); val gap = 14.dp.toPx()
  rotate(degrees = -roll, pivot = center) {
    drawLine(color, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), 1.4.dp.toPx(), StrokeCap.Round)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), 1.4.dp.toPx(), StrokeCap.Round)
  }
}
