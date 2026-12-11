package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSurface
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary

@Composable
fun CompactCircleButton(
  onClick: () -> Unit,
  enabled: Boolean = true,
  isHighlighted: Boolean = false,
  testTag: String,
  content: @Composable () -> Unit,
) {
  IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).testTag(testTag)) {
    Box(
      modifier = Modifier.size(38.dp).clip(CircleShape)
        .background(if (isHighlighted) CameraAmber.copy(alpha = 0.22f) else Color(0x88101216))
        .border(if (isHighlighted) 1.dp else 0.6.dp, if (isHighlighted) CameraAmber else CameraGlassBorder, CircleShape),
      contentAlignment = Alignment.Center,
    ) { content() }
  }
}

@Composable
fun CameraPermissionGate(showSettings: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
  Box(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp), contentAlignment = Alignment.Center) {
    Surface(shape = RoundedCornerShape(24.dp), color = CameraSurface, modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().border(0.75.dp, CameraGlassBorder, RoundedCornerShape(24.dp))) {
      Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.size(64.dp).clip(CircleShape).background(CameraAmber.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
          Icon(Icons.Rounded.PhotoCamera, null, tint = CameraAmber, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.permission_camera_title), style = MaterialTheme.typography.titleMedium, color = CameraTextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.permission_camera_rationale), style = MaterialTheme.typography.bodyMedium, color = CameraTextSecondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(22.dp))
        Button(onClick = onRequest, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = CameraAmber, contentColor = CameraBlack), modifier = Modifier.fillMaxWidth().height(48.dp).testTag("grant_camera_permission_button")) {
          Text(stringResource(R.string.action_grant_camera_permission), style = MaterialTheme.typography.titleMedium)
        }
        if (showSettings) {
          Spacer(Modifier.height(10.dp))
          OutlinedButton(onClick = onOpenSettings, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(48.dp).testTag("open_settings_button")) {
            Text(stringResource(R.string.action_open_settings), color = CameraTextPrimary)
          }
        }
      }
    }
  }
}

fun openAppSettings(context: Context) {
  context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
    data = Uri.fromParts("package", context.packageName, null); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  })
}

fun openSystemGallery(context: Context, uri: Uri?) {
  if (uri != null && runCatching {
      context.startActivity(Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "image/jpeg"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK) })
    }.isSuccess) return
  if (runCatching {
      context.startActivity(Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_APP_GALLERY); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }.isSuccess) return
  runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
  }
}
