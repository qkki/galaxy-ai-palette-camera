package com.example.ui.components

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FilterFrames
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.camera.AiRetouchEngine
import com.example.camera.CameraUiState
import com.example.camera.FilterPreset
import com.example.camera.PhotoProcessor
import com.example.camera.RetouchStyle
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import com.example.ui.theme.CameraDanger
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSuccess
import com.example.ui.theme.CameraSurface
import com.example.ui.theme.CameraSurfaceElevated
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SessionAlbumOverlay(
  photos: List<PhotoProcessor.SavedPhotoItem>,
  bestScoreUri: Uri?,
  lowScoreCount: Int,
  isBusy: Boolean,
  onOpenInSystemGallery: (Uri) -> Unit,
  onDeletePhoto: (Uri) -> Unit,
  onCleanLowScore: () -> Unit,
  onSaveRetouch: (Uri, RetouchStyle, FilterPreset) -> Unit,
  onSavePolaroidMagnet: (Uri, String, Int) -> Unit,
  onClose: () -> Unit,
) {
  BackHandler { onClose() }
  val context = LocalContext.current
  val haptic = LocalHapticFeedback.current
  val pagerState = rememberPagerState(initialPage = (photos.size - 1).coerceAtLeast(0)) { photos.size }
  var selectedRetouch by remember { mutableStateOf(RetouchStyle.NONE) }
  var isHoldingOriginal by remember { mutableStateOf(false) }
  var confirmCleanWastes by remember { mutableStateOf(false) }

  LaunchedEffect(photos.size) {
    if (photos.isNotEmpty() && pagerState.currentPage >= photos.size) pagerState.scrollToPage(photos.size - 1)
    if (lowScoreCount == 0) confirmCleanWastes = false
  }
  LaunchedEffect(pagerState.currentPage) {
    selectedRetouch = RetouchStyle.NONE
    isHoldingOriginal = false
  }

  val safeIndex = pagerState.currentPage.coerceIn(0, (photos.size - 1).coerceAtLeast(0))
  val activePhoto = photos.getOrNull(safeIndex) ?: return
  val mpLabel = String.format(Locale.US, "%.0fMP", (activePhoto.width * activePhoto.height) / 1_000_000.0)
  val isBestPick = bestScoreUri == activePhoto.uri
  val isLowScore = activePhoto.aestheticScore < CameraUiState.LOW_SCORE_THRESHOLD

  Box(modifier = Modifier.fillMaxSize().background(CameraBlack).statusBarsPadding().navigationBarsPadding().testTag("session_album_overlay")) {
    HorizontalPager(state = pagerState, key = { photos[it].uri }, modifier = Modifier.fillMaxSize()) { page ->
      val item = photos[page]
      val baseBmp by produceState<Bitmap?>(initialValue = item.thumbnail, key1 = item.uri) {
        value = withContext(Dispatchers.IO) { PhotoProcessor.decodeUriPreview(context, item.uri, maxEdge = 1600) } ?: item.thumbnail
      }
      val pageRetouch = if (page == safeIndex) selectedRetouch else RetouchStyle.NONE
      val displayBmp by produceState<Bitmap?>(initialValue = baseBmp, key1 = baseBmp, key2 = pageRetouch) {
        val src = baseBmp
        value = if (src == null || pageRetouch == RetouchStyle.NONE) src
        else withContext(Dispatchers.Default) { AiRetouchEngine.renderRetouch(src, pageRetouch) }
      }
      DisposableEffect(displayBmp, baseBmp) {
        val owned = if (displayBmp !== baseBmp && displayBmp !== item.thumbnail) displayBmp else null
        onDispose { if (owned != null && !owned.isRecycled) owned.recycle() }
      }

      val shown = if (isHoldingOriginal && page == safeIndex) baseBmp else displayBmp
      shown?.let { bmp ->
        Box(
          modifier = Modifier.fillMaxSize().padding(top = 60.dp, bottom = 148.dp)
            .pointerInput(pageRetouch) {
              if (pageRetouch != RetouchStyle.NONE) {
                detectTapGestures(
                  onPress = {
                    isHoldingOriginal = true
                    tryAwaitRelease()
                    isHoldingOriginal = false
                  }
                )
              }
            },
          contentAlignment = Alignment.Center,
        ) {
          Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = stringResource(R.string.cd_captured_photo_preview),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
      }
    }

    // Top bar: Close · Index/MP/Score · Clean Low-Score / Delete
    Column(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        CompactCircleButton(onClick = onClose, testTag = "close_album_button") {
          Icon(Icons.Rounded.Close, stringResource(R.string.action_back_to_camera), tint = CameraTextPrimary, modifier = Modifier.size(20.dp))
        }

        Row(
          modifier = Modifier.clip(CircleShape).background(CameraSurfaceElevated).border(0.6.dp, CameraGlassBorder, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text("${safeIndex + 1}/${photos.size} · $mpLabel", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
          Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextSecondary)
          Icon(Icons.Rounded.Star, null, tint = if (isLowScore) CameraTextSecondary else CameraAmber, modifier = Modifier.size(13.dp))
          Text("${activePhoto.aestheticScore}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = if (isBestPick) CameraSuccess else if (isLowScore) CameraTextSecondary else CameraAmber, modifier = Modifier.testTag("album_photo_score"))
          if (isBestPick) {
            Text(stringResource(R.string.album_best_pick), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = CameraSuccess, modifier = Modifier.testTag("album_best_pick_badge"))
          } else if (isLowScore) {
            Text(stringResource(R.string.album_low_score_tag), style = MaterialTheme.typography.labelSmall, color = CameraDanger)
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          if (lowScoreCount > 0) {
            CompactCircleButton(onClick = { confirmCleanWastes = !confirmCleanWastes }, isHighlighted = confirmCleanWastes, testTag = "clean_wastes_button") {
              Icon(Icons.Rounded.CleaningServices, stringResource(R.string.album_clean_wastes, lowScoreCount), tint = CameraAmber, modifier = Modifier.size(18.dp))
            }
          }
          CompactCircleButton(onClick = { onDeletePhoto(activePhoto.uri) }, testTag = "delete_photo_button") {
            Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.action_delete_photo), tint = CameraDanger, modifier = Modifier.size(20.dp))
          }
        }
      }

      AnimatedVisibility(visible = confirmCleanWastes && lowScoreCount > 0, enter = fadeIn(), exit = fadeOut()) {
        Row(
          modifier = Modifier.padding(top = 6.dp).clip(CircleShape).background(CameraSurfaceElevated.copy(alpha = 0.96f))
            .border(0.8.dp, CameraAmber.copy(alpha = 0.7f), CircleShape).padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("confirm_clean_wastes_bar"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(stringResource(R.string.album_clean_confirm, lowScoreCount), style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
          Box(
            modifier = Modifier.clip(CircleShape).background(CameraDanger)
              .clickable { confirmCleanWastes = false; onCleanLowScore() }
              .padding(horizontal = 10.dp, vertical = 4.dp)
              .testTag("confirm_clean_wastes_action"),
          ) {
            Text(stringResource(R.string.album_clean_confirm_action), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Color.White)
          }
        }
      }

      AnimatedVisibility(visible = selectedRetouch != RetouchStyle.NONE, enter = fadeIn(), exit = fadeOut()) {
        Row(
          modifier = Modifier.padding(top = 6.dp).clip(CircleShape).background(Color(0x99101216)).padding(horizontal = 10.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Icon(Icons.Rounded.Compare, null, tint = if (isHoldingOriginal) CameraAmber else CameraTextSecondary, modifier = Modifier.size(13.dp))
          Text(
            if (isHoldingOriginal) stringResource(R.string.album_comparing_original) else stringResource(R.string.album_hold_compare),
            style = MaterialTheme.typography.labelSmall,
            color = if (isHoldingOriginal) CameraAmber else CameraTextPrimary,
          )
        }
      }
    }

    // Bottom AI Retouch & Actions Deck
    Surface(
      color = CameraSurface.copy(alpha = 0.92f),
      modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().border(0.6.dp, CameraGlassBorder),
    ) {
      Column(
        modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("retouch_style_strip"),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Rounded.AutoFixHigh, null, tint = CameraAmber, modifier = Modifier.size(16.dp))
          RetouchStyle.entries.forEach { style ->
            val selected = selectedRetouch == style
            Box(
              modifier = Modifier.clip(CircleShape)
                .background(if (selected) CameraAmber else CameraSurfaceElevated)
                .border(0.6.dp, if (selected) CameraAmber else CameraGlassBorder, CircleShape)
                .clickable(enabled = !isBusy) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); selectedRetouch = style }
                .padding(horizontal = 12.dp, vertical = 7.dp)
                .testTag("retouch_chip_${style.name}"),
            ) {
              Text(
                stringResource(style.labelRes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) CameraBlack else CameraTextPrimary,
              )
            }
          }
        }

        val magnetTitle = stringResource(activePhoto.preset.nameRes)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (selectedRetouch != RetouchStyle.NONE) {
            Button(
              onClick = { onSaveRetouch(activePhoto.uri, selectedRetouch, activePhoto.preset) },
              enabled = !isBusy,
              shape = CircleShape,
              colors = ButtonDefaults.buttonColors(containerColor = CameraAmber, contentColor = CameraBlack),
              modifier = Modifier.weight(1f).height(44.dp).testTag("save_retouch_button"),
            ) {
              if (isBusy) CircularProgressIndicator(color = CameraBlack, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
              else {
                Icon(Icons.Rounded.SaveAlt, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.album_save_retouch), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
              }
            }
          }

          OutlinedButton(
            onClick = { onSavePolaroidMagnet(activePhoto.uri, magnetTitle, activePhoto.aestheticScore) },
            enabled = !isBusy,
            shape = CircleShape,
            modifier = Modifier.weight(1f).height(44.dp).testTag("save_magnet_button"),
          ) {
            Icon(Icons.Rounded.FilterFrames, null, tint = CameraAmber, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.album_save_magnet), style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary)
          }

          Button(
            onClick = { onOpenInSystemGallery(activePhoto.uri) },
            enabled = !isBusy,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
              containerColor = if (selectedRetouch == RetouchStyle.NONE) CameraAmber else CameraSurfaceElevated,
              contentColor = if (selectedRetouch == RetouchStyle.NONE) CameraBlack else CameraTextPrimary,
            ),
            modifier = Modifier.weight(1f).height(44.dp).testTag("open_system_gallery_button"),
          ) {
            Icon(Icons.Rounded.PhotoLibrary, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.action_open_system_gallery), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }
  }
}
