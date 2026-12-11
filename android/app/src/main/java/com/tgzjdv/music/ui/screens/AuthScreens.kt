package com.tgzjdv.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tgzjdv.music.data.ApiClient
import com.tgzjdv.music.session.AppSession
import com.tgzjdv.music.ui.components.glassPanel
import com.tgzjdv.music.ui.theme.AppPrimary
import kotlinx.coroutines.launch
import com.tgzjdv.music.ui.theme.appCardShape
import com.tgzjdv.music.ui.theme.AppPalette

/** 登录页 */
@Composable
fun LoginScreen(
    onDone: () -> Unit,
    onGoRegister: () -> Unit,
    onGoForgot: () -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AuthScaffold(subtitle = "你的私人音乐库") {
        AuthCardTitle("登录", "使用邮箱和密码继续")
        Spacer(Modifier.height(16.dp))

        AuthField(
            label = "邮箱",
            value = email,
            onValueChange = { email = it },
            keyboardType = KeyboardType.Email,
            leadingIcon = Icons.Rounded.Email,
        )
        Spacer(Modifier.height(12.dp))
        AuthField(
            label = "密码",
            value = password,
            onValueChange = { password = it },
            keyboardType = KeyboardType.Password,
            isPassword = true,
            leadingIcon = Icons.Rounded.Lock,
        )

        error?.let {
            Spacer(Modifier.height(12.dp))
            AuthNoticeBar(it, isError = true)
        }

        Spacer(Modifier.height(20.dp))
        AuthPrimaryButton(text = "登录", loadingText = "登录中…", loading = loading) {
            if (email.isBlank() || password.isBlank()) {
                error = "请填写邮箱和密码"
                return@AuthPrimaryButton
            }
            scope.launch {
                loading = true
                error = null
                runCatching { AppSession.login(email, password) }
                    .onSuccess { onDone() }
                    .onFailure { error = it.message }
                loading = false
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onGoRegister) {
                Text("注册新账号", color = AppPrimary, style = MaterialTheme.typography.labelLarge)
            }
            Text("·", color = AppPalette.muted, style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = onGoForgot) {
                Text("忘记密码？", color = AppPalette.muted, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** 注册页（邮箱验证码） */
@Composable
fun RegisterScreen(onDone: () -> Unit, onBack: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AuthScaffold(subtitle = "创建账号，开始收藏你的音乐") {
        AuthCardTitle("注册", "需要邮箱验证码完成注册")
        Spacer(Modifier.height(16.dp))

        AuthField(
            label = "邮箱",
            value = email,
            onValueChange = { email = it },
            keyboardType = KeyboardType.Email,
            leadingIcon = Icons.Rounded.Email,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                AuthField(
                    label = "验证码",
                    value = code,
                    onValueChange = { code = it },
                    keyboardType = KeyboardType.Number,
                )
            }
            Spacer(Modifier.width(8.dp))
            AuthCodeButton(text = "获取验证码", sending = sending) {
                if (email.isBlank()) {
                    error = "请先填写邮箱"
                    return@AuthCodeButton
                }
                scope.launch {
                    sending = true
                    error = null
                    info = null
                    runCatching { ApiClient.sendCode(email, "register") }
                        .onSuccess { info = "验证码已发送，请查收邮箱" }
                        .onFailure { error = it.message }
                    sending = false
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        AuthField(
            label = "用户名",
            value = username,
            onValueChange = { username = it },
            keyboardType = KeyboardType.Text,
            leadingIcon = Icons.Rounded.Person,
        )
        Spacer(Modifier.height(12.dp))
        AuthField(
            label = "密码（至少 6 位）",
            value = password,
            onValueChange = { password = it },
            keyboardType = KeyboardType.Password,
            isPassword = true,
            leadingIcon = Icons.Rounded.Lock,
        )

        info?.let {
            Spacer(Modifier.height(12.dp))
            AuthNoticeBar(it, isError = false)
        }
        error?.let {
            Spacer(Modifier.height(12.dp))
            AuthNoticeBar(it, isError = true)
        }

        Spacer(Modifier.height(20.dp))
        AuthPrimaryButton(text = "注册", loadingText = "注册中…", loading = loading) {
            if (email.isBlank() || code.isBlank() || username.isBlank() || password.isBlank()) {
                error = "请填写全部信息"
                return@AuthPrimaryButton
            }
            scope.launch {
                loading = true
                error = null
                runCatching { AppSession.register(email, username, password, code) }
                    .onSuccess { onDone() }
                    .onFailure { error = it.message }
                loading = false
            }
        }

        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("已有账号？去登录", color = AppPalette.muted, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** 忘记密码 */
@Composable
fun ForgotScreen(onDone: () -> Unit, onBack: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AuthScaffold(subtitle = "通过邮箱验证码重置密码") {
        AuthCardTitle("重置密码", "先获取验证码，再设置新密码")
        Spacer(Modifier.height(16.dp))

        AuthField(
            label = "注册邮箱",
            value = email,
            onValueChange = { email = it },
            keyboardType = KeyboardType.Email,
            leadingIcon = Icons.Rounded.Email,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                AuthField(
                    label = "验证码",
                    value = code,
                    onValueChange = { code = it },
                    keyboardType = KeyboardType.Number,
                )
            }
            Spacer(Modifier.width(8.dp))
            AuthCodeButton(text = "获取验证码", sending = sending) {
                if (email.isBlank()) {
                    error = "请先填写邮箱"
                    return@AuthCodeButton
                }
                scope.launch {
                    sending = true
                    error = null
                    info = null
                    runCatching { ApiClient.forgot(email) }
                        .onSuccess { info = "重置验证码已发送" }
                        .onFailure { error = it.message }
                    sending = false
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        AuthField(
            label = "新密码（至少 6 位）",
            value = newPassword,
            onValueChange = { newPassword = it },
            keyboardType = KeyboardType.Password,
            isPassword = true,
            leadingIcon = Icons.Rounded.Lock,
        )

        info?.let {
            Spacer(Modifier.height(12.dp))
            AuthNoticeBar(it, isError = false)
        }
        error?.let {
            Spacer(Modifier.height(12.dp))
            AuthNoticeBar(it, isError = true)
        }

        Spacer(Modifier.height(20.dp))
        AuthPrimaryButton(text = "重置密码", loadingText = "提交中…", loading = loading) {
            if (email.isBlank() || code.isBlank() || newPassword.isBlank()) {
                error = "请填写全部信息"
                return@AuthPrimaryButton
            }
            scope.launch {
                loading = true
                error = null
                runCatching { ApiClient.resetPassword(email, code, newPassword) }
                    .onSuccess { onDone() }
                    .onFailure { error = it.message }
                loading = false
            }
        }

        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("返回登录", color = AppPalette.muted, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// ============================================================
// 认证页共用外壳 / 控件
// ============================================================

/**
 * 认证页统一外壳：品牌区 + 液态玻璃表单卡片。
 *
 * 页面本身不加不透明背景 —— 这样 App 的自定义背景图能透出来；
 * 玻璃卡片在「液态玻璃」样式下真玻璃，在「经典」样式下退回 AppPalette.surface2 实心卡片。
 * 外层用 verticalScroll：360dp 小屏 + 键盘弹出时也不会顶掉按钮。
 */
@Composable
private fun AuthScaffold(
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrandHeader(subtitle)
        Spacer(Modifier.height(22.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassPanel(appCardShape(24.dp))
                .padding(20.dp),
            content = content,
        )
        // 卡片下方留白：小屏时也能滚到底，不会贴边
        Spacer(Modifier.height(24.dp))
    }
}

/** 品牌区：圆形主色图标 + 标题 + 副标题 */
@Composable
private fun BrandHeader(subtitle: String) {
    Box(
        modifier = Modifier
            .size(78.dp)
            .clip(CircleShape)
            .background(AppPrimary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(36.dp),
        )
    }
    Spacer(Modifier.height(14.dp))
    Text(
        text = "TGZJDV's Music",
        color = AppPalette.text,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.ExtraBold,
    )
    Spacer(Modifier.height(4.dp))
    Text(subtitle, color = AppPalette.muted, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun AuthCardTitle(title: String, hint: String) {
    Text(title, color = AppPalette.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(2.dp))
    Text(hint, color = AppPalette.muted, style = MaterialTheme.typography.bodySmall)
}

/** 输入框：带前置图标；密码框带显示/隐藏切换；聚焦边框用主色 */
@Composable
private fun AuthField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    isPassword: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (isPassword && !visible) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        leadingIcon = if (leadingIcon != null) {
            {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = AppPalette.muted,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            null
        },
        trailingIcon = if (isPassword) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (visible) "隐藏密码" else "显示密码",
                        tint = AppPalette.muted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AppPrimary,
            unfocusedBorderColor = AppPalette.surface3,
            focusedLabelColor = AppPrimary,
            unfocusedLabelColor = AppPalette.muted,
            cursorColor = AppPrimary,
            focusedTextColor = AppPalette.text,
            unfocusedTextColor = AppPalette.text,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** 主按钮：≥50dp 胶囊，loading 时转圈并禁用 */
@Composable
private fun AuthPrimaryButton(
    text: String,
    loadingText: String,
    loading: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = AppPrimary,
            disabledContainerColor = AppPrimary.copy(alpha = 0.55f),
            disabledContentColor = Color.White,
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(if (loading) loadingText else text, fontWeight = FontWeight.SemiBold)
    }
}

/** 「获取验证码」次级按钮：主色低透明底 + 主色文字 */
@Composable
private fun AuthCodeButton(
    text: String,
    sending: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = !sending,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = AppPrimary.copy(alpha = 0.16f),
            contentColor = AppPrimary,
            disabledContainerColor = AppPrimary.copy(alpha = 0.08f),
            disabledContentColor = AppPalette.muted,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(if (sending) "发送中…" else text, style = MaterialTheme.typography.labelMedium)
    }
}

/** 错误 / 提示条：浅色底圆角条，不再用裸红字 */
@Composable
private fun AuthNoticeBar(text: String, isError: Boolean) {
    val color = if (isError) MaterialTheme.colorScheme.error else AppPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isError) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = color, style = MaterialTheme.typography.bodySmall)
    }
}
