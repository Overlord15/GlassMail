package com.glassmail

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.*
import androidx.navigation.navArgument

private val Blue = Color(0xFF0A7AFF)
private val Inter = FontFamily(
    Font(R.font.sf_regular),
    Font(R.font.sf_medium, FontWeight.Medium),
    Font(R.font.sf_semibold, FontWeight.SemiBold),
    Font(R.font.sf_bold, FontWeight.Bold),
)
private val Gray = Color(0xFF8A8A8E)
private val Bold = FontWeight.Bold
private val Semi = FontWeight.SemiBold
private val ink: Color @Composable get() = MaterialTheme.colorScheme.onSurface
private val soft: Color @Composable get() = if (isSystemInDarkTheme()) Color(0xFF2C2C2E) else Color(0xFFEFEFF2)

/** Measured height of the floating bottom controls, including system insets. */
private val LocalBarHeight = compositionLocalOf { 0.dp }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Blue, background = Color.Black, surface = Color.Black)
            else lightColorScheme(primary = Blue, background = Color.White, surface = Color.White, onSurface = Color(0xFF0B0B0D))
            MaterialTheme(colors) { Surface { App() } }
        }
    }
}

@Composable
fun App(vm: MailViewModel = viewModel()) {
    val nav = rememberNavController()
    val mail by vm.mail.collectAsStateWithLifecycle()
    var folder by rememberSaveable { mutableStateOf(Folder.Inbox) }
    var category by rememberSaveable { mutableStateOf(Category.Primary) }
    fun open(m: Mail) = nav.navigate(if (m.folder == Folder.Drafts) "compose?id=${m.id}" else "message/${m.id}")

    NavHost(nav, "inbox") {
        composable("inbox") {
            var unreadOnly by rememberSaveable { mutableStateOf(false) }
            var selected by rememberSaveable { mutableStateOf<Set<Int>?>(null) }
            val positions = rememberSaveableStateHolder()
            var boxes by remember { mutableStateOf(false) }
            var more by remember { mutableStateOf(false) }
            val shown = remember(mail, folder, category, unreadOnly) {
                mail.filter { it.folder == folder && (folder == Folder.Drafts || it.category == category) && (!unreadOnly || it.unread) }
            }
            fun moveSelected(to: Folder) { selected?.let { vm.moveAll(it, to) }; selected = null }
            Page(top = { b ->
                Box {
                    GlassBtn(b, "back") { boxes = true }
                    DropdownMenu(boxes, { boxes = false }) {
                        Folder.entries.forEach { f -> Item(f.name) { folder = f; selected = null; boxes = false } }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    GlassBox(b, Modifier.height(44.dp), { selected = if (selected == null) emptySet() else null }) {
                        T(if (selected == null) "Select" else "Done", 15, mod = Modifier.padding(horizontal = 14.dp))
                    }
                    Box {
                        GlassBtn(b, "more") { more = true }
                        DropdownMenu(more, { more = false }) { Item("Mark all as read") { vm.readAll(shown.mapTo(HashSet()) { it.id }); more = false } }
                    }
                }
            }, bar = { b ->
                if (selected == null) {
                    GlassBtn(b, "filter", 48.dp, if (unreadOnly) Blue else ink) { unreadOnly = !unreadOnly }
                    GlassBox(b, Modifier.weight(1f).padding(horizontal = 10.dp).height(48.dp), { nav.navigate("compose") }) { T("New Message", 15, Semi) }
                    GlassBtn(b, "compose", 48.dp) { nav.navigate("compose") }
                } else {
                    GlassBtn(b, "trash", 48.dp) { moveSelected(Folder.Trash) }
                    T("${selected?.size} selected", 15, Semi)
                    GlassBtn(b, "folder", 48.dp) { moveSelected(Folder.Archive) }
                }
            }) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    T(folder.name, 34, Bold)
                    val unread = remember(mail, folder) { mail.count { it.folder == folder && it.unread } }
                    T("$unread Unread", 15, color = Gray)
                }
                Pills(category) { category = it; selected = selected?.let { emptySet() } }
                val list = Modifier.weight(1f)
                positions.SaveableStateProvider("$folder/$category/$unreadOnly") {
                    MailList(shown, selected, list) { m ->
                        val s = selected
                        if (s == null) open(m) else selected = if (m.id in s) s - m.id else s + m.id
                    }
                }
            }
        }
        composable("message/{id}") { entry ->
            val m = mail.firstOrNull { it.id == entry.arguments?.getString("id")?.toInt() } ?: return@composable
            var menu by remember { mutableStateOf(false) }
            val siblings = remember(mail, m.folder) { mail.filter { it.folder == m.folder } }
            fun step(by: Int) {
                siblings.getOrNull(siblings.indexOf(m) + by)?.let { nav.navigate("message/${it.id}") { popUpTo("inbox") } }
            }
            LaunchedEffect(m.id) { vm.read(m.id) }
            Page(top = { b ->
                GlassBtn(b, "back") { nav.popBackStack() }
                GlassBox(b, Modifier.size(100.dp, 44.dp)) {
                    IconButton({ step(-1) }) { Ico("up") }
                    IconButton({ step(1) }) { Ico("down") }
                }
            }, bar = { b ->
                GlassBox(b, Modifier.size(180.dp, 48.dp)) {
                    IconButton({ vm.move(m.id, Folder.Trash); nav.popBackStack() }) { Ico("trash") }
                    Box {
                        IconButton({ menu = true }) { Ico("folder") }
                        DropdownMenu(menu, { menu = false }) {
                            Item("Archive") { vm.move(m.id, Folder.Archive); menu = false; nav.popBackStack() }
                            Item("Move to Inbox") { vm.move(m.id, Folder.Inbox); menu = false }
                            Item(if (m.starred) "Unstar" else "Star") { vm.star(m.id); menu = false }
                        }
                    }
                    IconButton({ nav.navigate("compose?reply=${m.id}") }) { Ico("reply") }
                }
                GlassBtn(b, "compose", 48.dp) { nav.navigate("compose") }
            }, above = { b ->
                listOf("Reply" to "reply", "Forward" to "fwd").forEach { (label, arg) ->
                    GlassBox(b, Modifier.height(44.dp), { nav.navigate("compose?$arg=${m.id}") }) {
                        T(label, 14, Semi, mod = Modifier.padding(horizontal = 22.dp))
                    }
                }
            }, under = true) {
                val barHeight = LocalBarHeight.current
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(top = 56.dp).padding(20.dp, 12.dp).padding(bottom = barHeight),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(m, Modifier)
                        T(m.from, 16, Semi, mod = Modifier.weight(1f).padding(start = 12.dp))
                        T(m.time, 13, color = Gray)
                    }
                    T(m.subject, 18, Bold)
                    T(m.body, 16)
                }
            }
        }
        composable("search") {
            var query by rememberSaveable { mutableStateOf("") }
            var filter by rememberSaveable { mutableStateOf("") }
            var applied by remember { mutableStateOf(query) }
            LaunchedEffect(query) {
                if (query.isNotEmpty()) delay(200)
                applied = query
            }
            val hits = remember(mail, applied, filter) {
                mail.filter {
                    "${it.from} ${it.subject} ${it.body}".contains(applied, true) &&
                            (filter != "Unread" || it.unread) && (filter != "Starred" || it.starred)
                }
            }
            val results = rememberLazyListState()
            val suggestions = rememberScrollState()
            Page(bar = { b ->
                GlassBox(b, Modifier.weight(1f).padding(end = 16.dp).height(64.dp)) {
                    Tab("mail", "Mail", false) { nav.popBackStack() }
                    Tab("star", "Starred", filter == "Starred") { filter = "Starred" }
                    Tab("search", "Search", filter != "Starred") { filter = "" }
                }
                GlassBtn(b, "compose", 60.dp) { nav.navigate("compose") }
            }, inset = 8.dp) {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    T("Smart Search", 30, Bold)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(soft).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Ico("search", Gray, 18.dp)
                        Input(query, "Search", { query = it }, Modifier.weight(1f).padding(start = 8.dp))
                    }
                }
                if (query.isNotBlank() || filter.isNotEmpty()) MailList(hits, null, Modifier.weight(1f), results, ::open)
                else Column(Modifier.weight(1f).verticalScroll(suggestions).padding(16.dp).padding(bottom = LocalBarHeight.current),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("user", "Unread", Modifier.fillMaxWidth()) { filter = "Unread" }
                    Tile("star", "Starred", Modifier.fillMaxWidth()) { filter = "Starred" }
                    T("My Mailboxes", 15, Bold, mod = Modifier.padding(top = 12.dp))
                    Folder.entries.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { f -> Tile("folder", f.name, Modifier.weight(1f)) { folder = f; nav.popBackStack() } }
                        }
                    }
                }
            }
        }
        composable("compose?id={id}&reply={reply}&fwd={fwd}",
            listOf("id", "reply", "fwd").map { navArgument(it) { nullable = true } }) { entry ->
            fun find(key: String) = mail.firstOrNull { it.id == entry.arguments?.getString(key)?.toIntOrNull() }
            val id = entry.arguments?.getString("id")?.toIntOrNull()
            val draft = find("id"); val reply = find("reply"); val fwd = find("fwd")
            var to by rememberSaveable { mutableStateOf(draft?.to ?: reply?.from ?: "") }
            var subject by rememberSaveable { mutableStateOf(draft?.subject ?: reply?.let { "Re: ${it.subject}" } ?: fwd?.let { "Fwd: ${it.subject}" } ?: "") }
            var body by rememberSaveable { mutableStateOf(draft?.body ?: fwd?.body ?: "") }
            val context = LocalContext.current
            Page(top = { b ->
                GlassBtn(b, "close") { nav.popBackStack() }
                val ready = "$to$subject$body".isNotBlank()
                Box(Modifier.size(44.dp).glassFill(Blue.copy(alpha = if (ready) 1f else 0.45f)).clickable(enabled = ready) {
                    vm.saveDraft(id, to, subject, body)
                    Toast.makeText(context, "Sending needs an account. Saved to Drafts.", Toast.LENGTH_LONG).show()
                    nav.popBackStack()
                }, Alignment.Center) { Ico("send", Color.White) }
            }, inset = 0.dp, topPad = 16.dp, bg = soft) {
                Column(Modifier.padding(top = 4.dp).fillMaxSize().clip(RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp))
                    .background(MaterialTheme.colorScheme.surface).imePadding()) {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp).size(36.dp, 5.dp).clip(CircleShape).background(Gray))
                    Box(Modifier.fillMaxWidth().height(44.dp), Alignment.Center) { T("New Message", 16, Bold) }
                    Column(Modifier.padding(20.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Input(to, "To:", { to = it }, Modifier.fillMaxWidth())
                        HorizontalDivider()
                        Input(subject, "Subject:", { subject = it }, Modifier.fillMaxWidth())
                        HorizontalDivider()
                        Input(body, "Message", { body = it }, Modifier.fillMaxWidth().weight(1f), false)
                    }
                }
            }
        }
    }
}

/** Glass controls are siblings of the recorded content, never children of it. */
@Composable
fun Page(
    top: @Composable RowScope.(LayerBackdrop?) -> Unit = {}, bar: @Composable RowScope.(LayerBackdrop?) -> Unit = {},
    above: @Composable RowScope.(LayerBackdrop?) -> Unit = {},
    under: Boolean = false, inset: Dp = 56.dp, topPad: Dp = 6.dp, bg: Color = MaterialTheme.colorScheme.background,
    content: @Composable ColumnScope.() -> Unit,
) {
    val b = rememberLayerBackdrop()
    var barPx by rememberSaveable { mutableIntStateOf(0) }
    val barHeight = with(LocalDensity.current) { barPx.toDp() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().layerBackdrop(b).background(bg)
            .then(if (under) Modifier else Modifier.statusBarsPadding().padding(top = inset))) {
            CompositionLocalProvider(LocalBarHeight provides barHeight) { content() }
        }
        Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().padding(16.dp, topPad),
            Arrangement.SpaceBetween) { top(if (under) b else null) } // live glass only when content scrolls behind
        Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { barPx = it.height }.navigationBarsPadding().imePadding().fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { above(b) }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { bar(b) }
        }
    }
}

@Composable
fun GlassBox(b: LayerBackdrop?, mod: Modifier, onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val glass = if (b == null) mod.glassFill(MaterialTheme.colorScheme.surface) else mod.liquidGlass(b)
    Row(glass.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        Arrangement.SpaceEvenly, Alignment.CenterVertically, content)
}

@Composable
fun GlassBtn(b: LayerBackdrop?, icon: String, size: Dp = 44.dp, tint: Color = ink, onClick: () -> Unit) =
    GlassBox(b, Modifier.size(size), onClick) { Ico(icon, tint) }

@Composable
fun Ico(name: String, tint: Color = ink, size: Dp = 22.dp) {
    val vector = remember(name) {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 56f, viewportHeight = 56f)
            .addPath(addPathNodes(PATHS.getValue(name)), fill = SolidColor(Color.Black)).build()
    }
    Icon(vector, name, Modifier.size(size), tint)
}

@Composable
fun T(text: String, size: Int, weight: FontWeight = FontWeight.Normal, color: Color = ink, mod: Modifier = Modifier, lines: Int = Int.MAX_VALUE) =
    Text(text, modifier = mod, color = color, fontSize = size.sp, fontWeight = weight, fontFamily = Inter, letterSpacing = 0.sp,
        lineHeight = (size * 1.3f).sp, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Item(label: String, onClick: () -> Unit) = DropdownMenuItem(text = { Text(label, fontFamily = Inter) }, onClick = onClick)

@Composable
fun Input(value: String, hint: String, onChange: (String) -> Unit, mod: Modifier, single: Boolean = true) =
    BasicTextField(value, onChange, mod, singleLine = single, textStyle = TextStyle(color = ink, fontSize = 15.sp, fontFamily = Inter),
        cursorBrush = SolidColor(Blue), decorationBox = { inner -> Box { if (value.isEmpty()) T(hint, 15, color = Gray); inner() } })

@Composable
fun Pills(selected: Category, onSelect: (Category) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
        Category.entries.forEach { c ->
            val fg = if (c == selected) Color.White else ink
            val icon = when (c) { Category.Primary -> "user"; Category.Transactions -> "folder"; Category.Updates -> "mail" }
            Row(Modifier.glassFill(if (c == selected) Blue else soft).clickable { onSelect(c) }
                .height(34.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                Ico(icon, fg, 16.dp); T(c.name, 13, Semi, fg)
            }
        }
    }

@Composable
fun Avatar(m: Mail, mod: Modifier, checked: Boolean = false) {
    val brush = remember(m.avatar, checked) {
        val c = if (checked) Blue else Color(m.avatar)
        Brush.verticalGradient(listOf(lerp(c, Color.White, 0.32f), lerp(c, Color.Black, 0.1f)))
    }
    val initials = remember(m.from) { m.from.split(" ").take(2).joinToString("") { it.take(1).uppercase() } }
    Box(mod.size(42.dp).clip(CircleShape).background(brush), Alignment.Center) {
        T(if (checked) "✓" else initials, 16, Semi, Color.White)
    }
}

@Composable
fun MailList(
    list: List<Mail>, selected: Set<Int>?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    onOpen: (Mail) -> Unit,
) {
    LazyColumn(modifier.fillMaxWidth(), state, contentPadding = PaddingValues(bottom = LocalBarHeight.current)) {
        if (list.isEmpty()) item { T("Nothing here", 15, color = Gray, mod = Modifier.padding(16.dp)) }
        items(list, key = { it.id }, contentType = { "mail" }) { m ->
            MailRow(m, selected?.contains(m.id) == true) { onOpen(m) }
        }
    }
}

@Composable
private fun MailRow(m: Mail, checked: Boolean, onClick: () -> Unit) {
    val preview = remember(m.body) { m.body.take(200).replace("\n", " ") }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(end = 16.dp)) {
        Box(Modifier.width(76.dp)) {
            if (m.unread) Box(Modifier.offset(7.dp, 27.dp).size(9.dp).clip(CircleShape).background(Blue))
            Avatar(m, Modifier.offset(22.dp, 11.dp), checked)
        }
        Column(Modifier.heightIn(min = 64.dp).padding(vertical = 9.dp)) {
            Row {
                T(m.from, 15, Bold, mod = Modifier.weight(1f), lines = 1)
                T("${if (m.starred) "★ " else ""}${m.time}  ›", 13, color = Gray)
            }
            T(m.subject, 14, lines = 1)
            T(preview, 13, color = Gray, lines = 2)
        }
    }
    HorizontalDivider(Modifier.padding(start = 76.dp), thickness = 0.5.dp)
}

@Composable
fun Tab(icon: String, label: String, active: Boolean, onClick: () -> Unit) =
    Column(Modifier.clip(CircleShape).background(if (active) Color(0x14000000) else Color.Transparent)
        .clickable(onClick = onClick).padding(18.dp, 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Ico(icon, if (active) Blue else ink, 24.dp); T(label, 11, Semi, if (active) Blue else ink)
    }

@Composable
fun Tile(icon: String, label: String, mod: Modifier, onClick: () -> Unit) =
    Row(mod.glassFill(soft, 14.dp).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Ico(icon, Blue); T(label, 15, mod = Modifier.padding(start = 10.dp))
    }