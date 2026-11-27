package com.tgzjdv.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.tgzjdv.music.ui.theme.AppMuted
import com.tgzjdv.music.ui.theme.AppPrimary
import com.tgzjdv.music.ui.theme.AppSurface2
import com.tgzjdv.music.ui.theme.AppText

/**
 * 共用二次确认对话框（删除歌曲 / 退出登录等破坏性操作）。
 *
 * 为什么不用 Material3 的 AlertDialog：它的容器色取自主题 surfaceContainer，
 * 与 App 的深色卡片体系对不上；这里用 [Dialog] + 自绘深色圆角卡片，
 * 并且**故意不用 glassPanel** —— Dialog 是独立 window，跨 window 采样玻璃层会画错/崩。
 *
 * @param destructive 确认按钮是否用错误色（删除类操作为 true）
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确认",
    dismissText: String = "取消",
    destructive: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(24.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(AppSurface2, shape)
                .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
                .padding(20.dp),
        ) {
            Text(
                text = title,
                color = AppText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                color = AppMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(dismissText, color = AppMuted, style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.width(6.dp))
                Button(
                    onClick = onConfirm,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (destructive) MaterialTheme.colorScheme.error else AppPrimary,
                    ),
                ) {
                    Text(confirmText, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
