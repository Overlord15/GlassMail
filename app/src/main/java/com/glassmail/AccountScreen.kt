package com.glassmail

import android.accounts.AccountManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val accent = Color(0xFF0A7AFF)

private class Preset(val label: String, val color: Color, val inHost: String, val outHost: String, val outPort: Int, val help: String) {
    fun servers(email: String) = Servers("imap", inHost, 993, true, outHost, outPort, outPort == 465, email)
}

private val presets = listOf(
    Preset("Google (Gmail)", Color(0xFFD93025), "imap.gmail.com", "smtp.gmail.com", 465, "https://myaccount.google.com/apppasswords"),
    Preset("Outlook / Hotmail / Live", Color(0xFF0F6CBD), "outlook.office365.com", "smtp-mail.outlook.com", 587, "https://account.live.com/password/reset"),
    Preset("Microsoft 365 (work or school)", Color(0xFFC2410C), "outlook.office365.com", "smtp.office365.com", 587, "https://passwordreset.microsoftonline.com"),
    Preset("Yahoo Mail", Color(0xFF6001D2), "imap.mail.yahoo.com", "smtp.mail.yahoo.com", 465, "https://login.yahoo.com/account/security"),
    Preset("iCloud Mail", Color(0xFF3A3A3C), "imap.mail.me.com", "smtp.mail.me.com", 587, "https://account.apple.com"),
    Preset("Zoho Mail", Color(0xFF248A3D), "imap.zoho.com", "smtp.zoho.com", 465, "https://accounts.zoho.com"),
    Preset("AOL Mail", Color(0xFF00838F), "imap.aol.com", "smtp.aol.com", 465, "https://login.aol.com/account/security"),
)

@Composable
private fun Action(label: String, enabled: Boolean = true, color: Color = accent, onClick: () -> Unit) =
    Box(Modifier.fillMaxWidth().glassFill(color.copy(alpha = if (enabled) 1f else 0.4f))
        .clickable(enabled = enabled, onClick = onClick).height(48.dp), Alignment.Center) {
        T(label, 16, FontWeight.SemiBold, Color.White)
    }

@Composable
private fun Field(value: String, label: String, keyboard: KeyboardType = KeyboardType.Uri, onChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(label, 13, color = Color.Gray)
        Input(value, label, onChange, Modifier.fillMaxWidth(), keyboard = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
            visual = if (keyboard == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None)
        HorizontalDivider()
    }
}

@Composable
fun AccountScreen(vm: MailViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val added by vm.added.collectAsStateWithLifecycle()
    val before = rememberSaveable { added }
    LaunchedEffect(added) { if (added > before) onDone() }

    var manual by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val preset = presets.firstOrNull { it.label == picked }
    var password by remember { mutableStateOf("") } // deliberately never saved
    var servers by remember { mutableStateOf<Servers?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let { name -> email = name; manual = true; servers = null }
    }
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    Page(top = { b -> GlassBtn(b, "close", onClick = onDone) }) {
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp, 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            T(preset?.label ?: "Add account", 30, FontWeight.Bold)
            if (!manual) {
                presets.forEach { p -> Action(p.label, color = p.color) { picked = p.label; manual = true } }
                Action("Choose from this device") { picker.launch(AccountManager.newChooseAccountIntent(null, null, null, null, null, null, null)) }
                Action("Other email address") { manual = true }
            } else {
                Field(email, "Email address", KeyboardType.Email) { email = it.trim(); servers = null }
                val s = servers
                if (s == null) {
                    Action(if (busy) "Looking up servers…" else "Continue", !busy && email.substringAfter('@', "").contains('.')) {
                        if (preset != null) servers = preset.servers(email)
                        else vm.discover(email) { servers = it }
                    }
                } else {
                    val provider = OAuth.providerFor(s)
                    if (provider != null && OAuth.configured(provider)) {
                        Action("Sign in with browser") { vm.browserSignIn(context, provider, email, s) }
                    }
                    if (s.guessed) T("These servers are a guess. Check them with your provider before signing in.", 14, color = Color(0xFFFF9500))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        listOf("imap" to 993, "pop3" to 995).forEach { (type, port) ->
                            T((if (s.protocol == type) "✓ " else "") + type.uppercase(), 15, FontWeight.SemiBold, accent,
                                Modifier.clickable {
                                    val host = if (type == "pop3") s.inHost.replaceFirst("imap.", "pop.") else s.inHost.replaceFirst(Regex("^pop3?\\."), "imap.")
                                    servers = s.copy(protocol = type, inHost = host, inPort = port, inSsl = true)
                                }.padding(vertical = 6.dp))
                        }
                    }
                    Field(s.inHost, "Incoming server") { servers = s.copy(inHost = it.trim()) }
                    Field(s.inPort.toString(), "Incoming port (${if (s.inSsl) "SSL" else "STARTTLS"})", KeyboardType.Number) { servers = s.copy(inPort = it.toIntOrNull() ?: 0, inSsl = it != "143" && it != "110") }
                    Field(s.outHost, "Outgoing (SMTP) server") { servers = s.copy(outHost = it.trim()) }
                    Field(s.outPort.toString(), "Outgoing port (${if (s.outSsl) "SSL" else "STARTTLS"})", KeyboardType.Number) { servers = s.copy(outPort = it.toIntOrNull() ?: 0, outSsl = it == "465") }
                    Field(s.username, "Username") { servers = s.copy(username = it.trim()) }
                    if (provider != "microsoft") {
                    Field(password, if (provider != null) "App password" else "Password", KeyboardType.Password) { password = it }
                    Action(if (busy) "Signing in…" else "Sign in", !busy && password.isNotEmpty()) {
                        vm.passwordSignIn(email, password.let { if (provider == "google") it.replace(" ", "") else it }, s)
                    }
                    } else if (!OAuth.configured("microsoft")) T("Add your Microsoft client ID in OAuth.kt to sign in.", 14, color = Color(0xFFFF9500))
                    val link = preset?.help ?: presets.firstOrNull { it.inHost == s.inHost }?.help
                    link?.let { url -> T("App password / password help", 15, color = accent, mod = Modifier.clickable { open(url) }) }
                    if (provider == "microsoft") T("Microsoft usually requires “Sign in with browser”; passwords are often refused.", 14, color = Color.Gray)
                    if (provider == "google") T("Forgot password?", 15, color = accent,
                        mod = Modifier.clickable { open("https://accounts.google.com/signin/recovery") })
                }
            }
            status?.let { T(it, 14, color = Color(0xFFFF3B30)) }
        }
    }
}
