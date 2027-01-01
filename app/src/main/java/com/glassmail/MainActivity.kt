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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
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
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import android.content.Intent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.interaction.MutableInteractionSource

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
    private val vm: MailViewModel by viewModels()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let(vm::handleRedirect) // the browser returning from sign-in
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) intent.data?.let(vm::handleRedirect)
        Sync.schedule(this)
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Blue, background = Color.Black, surface = Color.Black)
            else lightColorScheme(primary = Blue, background = Color.White, surface = Color.White, onSurface = Color(0xFF0B0B0D))
            val view = LocalView.current
            // redraw everything on return, so no stale or blank frame stays until touched
            LifecycleResumeEffect(Unit) {
                view.post { view.rootView.invalidate() }
                onPauseOrDispose {}
            }
            MaterialTheme(colors) { Surface { App(vm) } }
        }
    }
}

@Composable
fun App(vm: MailViewModel = viewModel()) {
    val nav = rememberNavController()
    val mail by vm.mail.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val progress by Sync.progress.collectAsStateWithLifecycle()
    val signedIn = current != null
    fun write() = nav.navigate(if (signedIn) "compose" else "account")
    val owner = LocalLifecycleOwner.current
    val pulling by vm.pulling.collectAsStateWithLifecycle()
    LaunchedEffect(owner, current?.email) { // every 30 seconds while the app is on screen
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val email = current?.email
            var trigger = Trigger.Foreground
            try {
                while (true) { vm.refresh(trigger); trigger = Trigger.Poll; delay(30_000) }
            } finally {
                vm.pause(email)
            }
        }
    }
    var folder by rememberSaveable { mutableStateOf(Folder.Inbox) }
    var category by rememberSaveable { mutableStateOf(Category.Primary) }
    fun open(m: Mail) = nav.navigate(if (m.folder == Folder.Drafts) "compose?id=${m.id}" else "message/${m.id}")

    NavHost(nav, "inbox") {
        composable("inbox") {
            var unreadOnly by rememberSaveable { mutableStateOf(false) }
            var selected by rememberSaveable { mutableStateOf<Set<Int>?>(null) }
            val positions = rememberSaveableStateHolder()
            val shown = remember(mail, folder, category, unreadOnly) {
                mail.filter {
                    val inView = when {
                        folder != Folder.Inbox -> it.isIn(folder)
                        category == Category.Spam -> it.folder == Folder.Spam
                        else -> it.folder == Folder.Inbox && (category == Category.All || it.category == category)
                    }
                    inView && (!unreadOnly || it.unread)
                }
            }
            val ids = selected.orEmpty()
            val pull = remember { Pull() }
            val view = if (folder == Folder.Inbox && category == Category.Spam) Folder.Spam else folder
            fun finish(action: (Set<Int>) -> Unit) { if (ids.isNotEmpty()) { action(ids); selected = null } }
            var confirmRead by rememberSaveable { mutableStateOf(false) }
            var drawer by rememberSaveable { mutableStateOf(false) }
            var chipsPx by rememberSaveable { mutableIntStateOf(0) }
            val chipsHeight = with(LocalDensity.current) { chipsPx.toDp() }
            Page(overlay = { b ->
                if (signedIn) PullIndicator(b, pull, pulling)
                SideDrawer(b, drawer, { drawer = false }, chipsHeight,
                    if (!signedIn) listOf(MenuItem("Sign in / Add account", "user", Blue) { nav.navigate("account") })
                    else accounts.map { a -> MenuItem(a.email, "user", Blue, a.email == current?.email) { selected = null; vm.switchTo(a) } } +
                            MenuItem("Add account", "compose", Blue) { nav.navigate("account") } +
                            MenuItem("Select Messages", "select", Blue) { selected = emptySet() } +
                            MenuItem("Refresh", "envelope", Blue) { vm.refresh(Trigger.Manual, view) } +
                            MenuItem("Sign out", "close", Color(0xFFFF3B30)) { selected = null; vm.signOut() })
                if (confirmRead) ConfirmDialog(b, "Mark All As Read?", { confirmRead = false }) {
                    vm.readAll(shown.mapTo(HashSet()) { it.id })
                    confirmRead = false
                }
            }, top = { b ->
                GlassBtn(b, if (selected == null) "menu" else "close") { if (selected == null) drawer = true else selected = null }
                GlassBox(b, Modifier.weight(1f).padding(horizontal = 8.dp).height(52.dp), { nav.navigate("search") }) {
                    Row(Modifier.weight(1f), Arrangement.Center, Alignment.CenterVertically) {
                        Ico("search", Gray, 18.dp)
                        T("Search Mail", 15, color = Gray, mod = Modifier.padding(start = 8.dp))
                    }
                }
                GlassBtn(b, "readall") { confirmRead = true }
            }, bar = { b ->
                GlassBtn(b, "filter", 48.dp, if (unreadOnly) Blue else ink) {
                    unreadOnly = !unreadOnly
                    selected = selected?.let { emptySet() }
                }
                GlassBox(b, Modifier.weight(1f).padding(horizontal = 10.dp).height(48.dp),
                    if (selected == null) ({ write(); Unit }) else null) {
                    T(if (selected == null) "New Message" else "${ids.size} mail selected", 15, Semi)
                }
                if (selected == null) {
                    GlassBtn(b, "compose", 48.dp) { write() }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassBtn(b, "star", 48.dp, frost = 0.1f) {
                            finish { set -> vm.starAll(set, !mail.filter { it.id in set }.all { it.starred }) }
                        }
                        GlassBtn(b, "important", 48.dp, frost = 0.1f) {
                            finish { set -> vm.importantAll(set, !mail.filter { it.id in set }.all { it.important }) }
                        }
                        GlassBtn(b, "archive", 48.dp, frost = 0.1f) { finish { vm.moveAll(it, Folder.Archive) } }
                        GlassBtn(b, "readall", 48.dp, frost = 0.1f) { finish { vm.readAll(it) } }
                        GlassBtn(b, "trash", 48.dp, frost = 0.1f) { finish { vm.moveAll(it, Folder.Trash) } }
                    }
                }
            }) {
                Column(Modifier.onSizeChanged { chipsPx = it.height }) {
                    if (!signedIn) Unit
                    else Pills(folder, category,
                        onFolder = { folder = it; selected = selected?.let { emptySet() } },
                        onCategory = { folder = Folder.Inbox; category = it; selected = selected?.let { emptySet() } },
                    )
                }
                // a swipe to the right over the messages opens the menu; vertical scrolling is unaffected
                val list = Modifier.weight(1f).pointerInput(Unit) {
                    var dragged = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = { if (dragged > 60.dp.toPx()) drawer = true },
                    ) { _, amount -> dragged += amount }
                }
                val p = progress?.takeIf { it.account == current?.email && (it.big || mail.isEmpty()) }
                if (signedIn && p != null) Column(Modifier.padding(16.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (p.big && p.total > 0) {
                        T("${p.label}: ${p.done} of ${p.total} (${p.done * 100L / p.total}%), ${p.total - p.done} left", 13, color = Gray)
                        LinearProgressIndicator({ p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
                    } else {
                        T("Syncing…", 13, color = Gray)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                else status?.let { T(it, 13, color = Gray, mod = Modifier.padding(16.dp, 4.dp)) }
                if (!signedIn) Column(list.fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
                    Ico("envelope", Gray, 56.dp)
                    T("No account yet", 20, Bold, mod = Modifier.padding(top = 12.dp))
                    T("Add your email to see your messages.", 14, color = Gray, mod = Modifier.padding(8.dp))
                    Box(Modifier.padding(top = 8.dp).glassFill(Blue).clickable { nav.navigate("account") }.height(48.dp).padding(horizontal = 28.dp), Alignment.Center) {
                        T("Sign in / Add account", 16, Semi, Color.White)
                    }
                }
                else positions.SaveableStateProvider("$folder/$category/$unreadOnly") {
                    MailList(shown, selected, list, pull = pull, refreshing = pulling, onRefresh = { vm.refresh(Trigger.Manual, view) }) { m ->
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
            val full by produceState<String?>(null, m.id) { value = vm.body(m.id) }
            val html = remember(full) { full?.let(::isHtml) }
            val mirror = remember(m.id) { Mirror() }
            fun moveAndClose(to: Folder) { vm.move(m.id, to); nav.popBackStack() }
            Page(overlay = { b ->
                GlassMenu(b, menu, { menu = false }, Alignment.BottomStart, listOf(
                    MenuItem("Archive", "archive", Color(Folder.Archive.color)) { moveAndClose(Folder.Archive) },
                    MenuItem("Move to Inbox", "tray", Blue) { vm.move(m.id, Folder.Inbox) },
                    MenuItem("Snooze", "clock", Color(Folder.Snoozed.color)) { moveAndClose(Folder.Snoozed) },
                    MenuItem("Report spam", "spam", Color(Folder.Spam.color)) { moveAndClose(Folder.Spam) },
                    MenuItem(if (m.starred) "Unstar" else "Star", "star", Color(Folder.Starred.color)) { vm.star(m.id) },
                    MenuItem(if (m.important) "Not important" else "Mark important", "important", Color(Folder.Important.color)) { vm.important(m.id) },
                    MenuItem("Mark as unread", "envelope", Blue) { vm.unread(m.id); nav.popBackStack() },
                ))
            }, top = { b ->
                GlassBtn(b, "back") { nav.popBackStack() }
                GlassBox(b, Modifier.size(100.dp, 44.dp)) {
                    IconButton({ step(-1) }) { Ico("up") }
                    IconButton({ step(1) }) { Ico("down") }
                }
            }, bar = { b ->
                GlassBox(b, Modifier.size(220.dp, 48.dp)) {
                    IconButton({ moveAndClose(Folder.Trash) }) { Ico("trash") }
                    IconButton({ menu = true }) { Ico("archive") }
                    IconButton({ nav.navigate("compose?reply=${m.id}") }) { Ico("reply") }
                    IconButton({ nav.navigate("compose?fwd=${m.id}") }) { Ico("fwd") }
                }
                GlassBtn(b, "compose", 48.dp) { nav.navigate("compose") }
            }, under = html == false, capture = html == false, barSide = 32.dp, behind = { if (html == true) MirrorLayer(mirror, Modifier.matchParentSize()) }) {
                val barHeight = LocalBarHeight.current
                // HTML mail scrolls inside its own view, reaching under the floating buttons; text mail scrolls under the glass
                val frame = if (html == false) Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(top = 56.dp)
                else Modifier.fillMaxSize()
                Column(frame.padding(start = 20.dp, end = 20.dp, top = 12.dp).padding(bottom = if (html == true) 0.dp else barHeight + 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(m, Modifier)
                        T(m.from, 16, Semi, mod = Modifier.weight(1f).padding(start = 12.dp))
                        T(m.time, 13, color = Gray)
                    }
                    T(m.subject, 18, Bold)
                    val text = full
                    if (text == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (html == true) HtmlBody(text, Modifier.weight(1f), barHeight, mirror)
                    else PlainBody(text, ink)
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
            val deep by produceState(emptySet<Int>(), applied, mail.size) { value = if (applied.length < 2) emptySet() else vm.searchBodies(applied) }
            val hits = remember(mail, applied, filter, deep) {
                mail.filter {
                    ("${it.from} ${it.subject} ${it.text}".contains(applied, true) || it.id in deep) &&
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
                if (query.isNotBlank() || filter.isNotEmpty()) MailList(hits, null, Modifier.weight(1f), results, onOpen = ::open)
                else Column(Modifier.weight(1f).verticalScroll(suggestions).padding(16.dp).padding(bottom = LocalBarHeight.current),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("user", "Unread", Modifier.fillMaxWidth()) { filter = "Unread" }
                    Tile("star", "Starred", Modifier.fillMaxWidth()) { filter = "Starred" }
                    T("My Mailboxes", 15, Bold, mod = Modifier.padding(top = 12.dp))
                    Folder.entries.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { f -> Tile(f.icon, f.label, Modifier.weight(1f)) { folder = f; nav.popBackStack() } }
                        }
                    }
                }
            }
        }
        composable("account") { AccountScreen(vm) { nav.popBackStack("inbox", false) } }
        composable("compose?id={id}&reply={reply}&fwd={fwd}",
            listOf("id", "reply", "fwd").map { navArgument(it) { nullable = true } }) { entry ->
            fun find(key: String) = mail.firstOrNull { it.id == entry.arguments?.getString(key)?.toIntOrNull() }
            val id = entry.arguments?.getString("id")?.toIntOrNull()
            val draft = find("id"); val reply = find("reply"); val fwd = find("fwd")
            var to by rememberSaveable { mutableStateOf(draft?.to ?: reply?.address ?: "") }
            var subject by rememberSaveable { mutableStateOf(draft?.subject ?: reply?.let { "Re: ${it.subject}" } ?: fwd?.let { "Fwd: ${it.subject}" } ?: "") }
            var body by rememberSaveable { mutableStateOf("") }
            var loaded by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(draft?.id, fwd?.id) {
                val source = draft ?: fwd
                if (!loaded && source != null) {
                    body = plainText(vm.body(source.id))
                    loaded = true
                }
            }
            val context = LocalContext.current
            Page(top = { b ->
                GlassBtn(b, "close") { nav.popBackStack() }
                val ready = "$to$subject$body".isNotBlank()
                Box(Modifier.size(44.dp).glassFill(Blue.copy(alpha = if (ready) 1f else 0.45f)).clickable(enabled = ready) {
                    if (!signedIn) nav.navigate("account")
                    else vm.send(to, subject, body) {
                        id?.let { vm.move(it, Folder.Trash) }
                        Toast.makeText(context, "Sent", Toast.LENGTH_SHORT).show()
                        nav.popBackStack()
                    }
                }, Alignment.Center) { Ico("send", Color.White) }
            }, inset = 0.dp, topPad = 16.dp, bg = soft) {
                Column(Modifier.padding(top = 4.dp).fillMaxSize().clip(RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp))
                    .background(MaterialTheme.colorScheme.surface).imePadding()) {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp).size(36.dp, 5.dp).clip(CircleShape).background(Gray))
                    Box(Modifier.fillMaxWidth().height(44.dp), Alignment.Center) { T("New Message", 16, Bold) }
                    status?.let { T(it, 13, color = Color(0xFFFF3B30), mod = Modifier.padding(horizontal = 20.dp)) }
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
    overlay: @Composable BoxScope.(LayerBackdrop) -> Unit = {},
    under: Boolean = false, capture: Boolean = true, inset: Dp = 56.dp, topPad: Dp = 6.dp, barSide: Dp = 16.dp, behind: @Composable BoxScope.() -> Unit = {}, bg: Color = MaterialTheme.colorScheme.background,
    content: @Composable ColumnScope.() -> Unit,
) {
    val b = rememberLayerBackdrop()
    var barPx by rememberSaveable { mutableIntStateOf(0) }
    val barHeight = with(LocalDensity.current) { barPx.toDp() }
    Box(Modifier.fillMaxSize()) {
        // a WebView must stay out of the captured layer, or drawing the glass crashes the app
        if (!capture) Box(Modifier.matchParentSize().layerBackdrop(b).background(bg), content = behind)
        Column(Modifier.fillMaxSize().then(if (capture) Modifier.layerBackdrop(b).background(bg) else Modifier)
            .then(if (under) Modifier else Modifier.statusBarsPadding().padding(top = inset))) {
            CompositionLocalProvider(LocalBarHeight provides barHeight) { content() }
        }
        Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().padding(16.dp, topPad),
            Arrangement.SpaceBetween, Alignment.CenterVertically) { top(b) }
        Column(Modifier.align(Alignment.BottomCenter).onSizeChanged { barPx = it.height }.navigationBarsPadding().imePadding().fillMaxWidth()
            .padding(start = barSide, end = barSide, top = 8.dp, bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) { bar(b) }
        }
        CompositionLocalProvider(LocalBarHeight provides barHeight) { overlay(b) } // drawn last, outside the recorded layer, so menus can blur it
    }
}

@Composable
fun GlassBox(b: LayerBackdrop?, mod: Modifier, onClick: (() -> Unit)? = null, frost: Float? = null, content: @Composable RowScope.() -> Unit) {
    val glass = if (b == null) mod.glassFill(MaterialTheme.colorScheme.surface) else mod.liquidGlass(b, frost = frost)
    Row(glass.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        Arrangement.SpaceEvenly, Alignment.CenterVertically, content)
}

@Composable
fun GlassBtn(b: LayerBackdrop?, icon: String, size: Dp = 44.dp, tint: Color = ink, frost: Float? = null, onClick: () -> Unit) =
    GlassBox(b, Modifier.size(size), onClick, frost) { Ico(icon, tint) }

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

/** Centred glass popup with a red Cancel and a green Yes. */
@Composable
fun BoxScope.ConfirmDialog(b: LayerBackdrop, title: String, onCancel: () -> Unit, onYes: () -> Unit) {
    BackHandler(onBack = onCancel)
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.25f))
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCancel))
    Column(
        Modifier.align(Alignment.Center).padding(32.dp).width(300.dp).liquidGlass(b, corner = 30.dp, frost = 0.6f)
            .clickable(remember { MutableInteractionSource() }, indication = null) {} // taps inside must not dismiss
            .padding(20.dp),
        Arrangement.spacedBy(18.dp), Alignment.CenterHorizontally,
    ) {
        T(title, 18, Semi)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(Triple("Cancel", Color(0xFFFF3B30), onCancel), Triple("Yes", Color(0xFF34C759), onYes)).forEach { (label, color, action) ->
                Box(Modifier.weight(1f).liquidGlass(b, corner = 22.dp, color = color).clickable(onClick = action).height(44.dp), Alignment.Center) {
                    T(label, 16, Semi, color)
                }
            }
        }
    }
}

/** Glass menu that slides in from the left, between the chip rows and the bottom buttons. */
@Composable
fun BoxScope.SideDrawer(b: LayerBackdrop, open: Boolean, onDismiss: () -> Unit, chipsHeight: Dp, items: List<MenuItem>) {
    BackHandler(enabled = open, onBack = onDismiss)
    if (open) Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss))
    Box(
        Modifier.matchParentSize().statusBarsPadding().padding(top = 56.dp + chipsHeight, bottom = LocalBarHeight.current),
        Alignment.Center,
    ) {
        AnimatedVisibility(open, enter = slideInHorizontally { -it * 2 }, exit = slideOutHorizontally { -it * 2 }) {
            Column(
                Modifier.fillMaxWidth(0.72f).liquidGlass(b, corner = 28.dp, frost = 0.2f)
                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            ) {
                items.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = Gray.copy(alpha = 0.35f))
                    Row(Modifier.fillMaxWidth().clickable { onDismiss(); item.onClick() }.padding(horizontal = 18.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Ico(item.icon, item.color, 20.dp)
                        T(item.label, 15, if (item.checked) Semi else FontWeight.Normal, mod = Modifier.weight(1f).padding(start = 14.dp))
                        if (item.checked) T("✓", 15, Semi, Blue)
                    }
                }
            }
        }
    }
}

class MenuItem(val label: String, val icon: String, val color: Color, val checked: Boolean = false, val onClick: () -> Unit)

/** Glass replacement for Material's DropdownMenu. It lives in the page, not a popup window, so it can sample the content. */
@Composable
fun BoxScope.GlassMenu(b: LayerBackdrop, open: Boolean, onDismiss: () -> Unit, at: Alignment, items: List<MenuItem>) {
    if (!open) return
    BackHandler(onBack = onDismiss)
    Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss))
    val atTop = at == Alignment.TopStart || at == Alignment.TopEnd
    Column(
        Modifier.align(at).statusBarsPadding().navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = if (atTop) 56.dp else 16.dp, bottom = if (atTop) 16.dp else 80.dp)
            .width(240.dp).liquidGlass(b, corner = 26.dp, frost = 0.6f)
            .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
    ) {
        items.forEach { item ->
            Row(Modifier.fillMaxWidth().clickable { onDismiss(); item.onClick() }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Ico(item.icon, item.color, 20.dp)
                T(item.label, 15, if (item.checked) Semi else FontWeight.Normal, mod = Modifier.weight(1f).padding(start = 14.dp))
                if (item.checked) T("✓", 15, Semi, Blue)
            }
        }
    }
}

@Composable
fun Input(value: String, hint: String, onChange: (String) -> Unit, mod: Modifier, single: Boolean = true,
          keyboard: KeyboardOptions = KeyboardOptions.Default, visual: VisualTransformation = VisualTransformation.None) =
    BasicTextField(value, onChange, mod, singleLine = single, keyboardOptions = keyboard, visualTransformation = visual, textStyle = TextStyle(color = ink, fontSize = 15.sp, fontFamily = Inter),
        cursorBrush = SolidColor(Blue), decorationBox = { inner -> Box { if (value.isEmpty()) T(hint, 15, color = Gray); inner() } })

@Composable
fun Pills(folder: Folder, category: Category, onFolder: (Folder) -> Unit, onCategory: (Category) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 10.dp), Arrangement.spacedBy(8.dp)) {
        @Composable
        fun chip(label: String, icon: String, color: Color, on: Boolean, onClick: () -> Unit) =
            Row(Modifier.glassFill(if (on) color else soft).clickable(onClick = onClick)
                .height(34.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                Ico(icon, if (on) Color.White else color, 16.dp); T(label, 13, Semi, if (on) Color.White else ink)
            }
        Category.entries.forEach { c -> chip(c.name, c.icon, Color(c.color), folder == Folder.Inbox && c == category) { onCategory(c) } }
        listOf(Folder.Starred, Folder.Snoozed, Folder.Important, Folder.Sent, Folder.Scheduled, Folder.Drafts, Folder.Archive, Folder.Trash).forEach { f ->
            chip(if (f == Folder.Archive) "Archive" else f.label, f.icon, Color(f.color), f == folder) { onFolder(f) }
        }
    }

@Composable
fun Avatar(m: Mail, mod: Modifier, checked: Boolean = false) {
    val brush = remember(m.avatar, checked) {
        val c = if (checked) Blue else Color(m.avatar)
        Brush.verticalGradient(listOf(lerp(c, Color.White, 0.32f), lerp(c, Color.Black, 0.1f)))
    }
    val initials = remember(m.from) { m.from.split(" ").take(2).joinToString("") { it.take(1).uppercase() } }
    val context = LocalContext.current
    // only rows on screen are composed, so pictures load as they come into view
    val picture by key(m.address) {
        produceState(Avatars.cached(m.address)) {
            // never fetch anything on behalf of spam: it would tell the sender the address is live
            value = if (m.folder == Folder.Spam) null else Avatars.load(context.applicationContext, m.address)
        }
    }
    val image = picture?.takeUnless { checked }
    Box(mod.size(42.dp).clip(CircleShape).background(if (image == null) brush else SolidColor(Color.White)), Alignment.Center) {
        if (image == null) T(if (checked) "✓" else initials, 16, Semi, Color.White)
        else Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun MailList(
    list: List<Mail>, selected: Set<Int>?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    pull: Pull? = null, refreshing: Boolean = false, onRefresh: () -> Unit = {},
    onOpen: (Mail) -> Unit,
) {
    // if the list is resting at the top, new mail comes into view; otherwise the position is kept
    val newest = list.firstOrNull()?.id
    remember(newest) {
        Snapshot.withoutReadObservation {
            if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 && !state.isScrollInProgress) state.requestScrollToItem(0)
        }
        newest
    }
    val area = if (pull == null) Modifier else Modifier.pullGesture(pull, state, refreshing, onRefresh)
    val moved = if (pull == null) Modifier else Modifier.graphicsLayer { translationY = pull.offset }
    Box(modifier.fillMaxWidth().then(area)) {
        LazyColumn(Modifier.fillMaxSize().then(moved), state, contentPadding = PaddingValues(bottom = LocalBarHeight.current)) {
            if (list.isEmpty()) item { T("Nothing here", 15, color = Gray, mod = Modifier.padding(16.dp)) }
            items(list, key = { it.id }, contentType = { "mail" }) { m ->
                MailRow(m, selected?.contains(m.id) == true) { onOpen(m) }
            }
        }
    }
}

@Composable
private fun MailRow(m: Mail, checked: Boolean, onClick: () -> Unit) {
    val preview = remember(m.body) { m.text.take(200).replace("\n", " ") }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(end = 16.dp)) {
        Box(Modifier.width(70.dp)) {
            if (m.unread) Box(Modifier.offset(4.dp, 28.dp).size(8.dp).clip(CircleShape).background(Blue))
            Avatar(m, Modifier.offset(16.dp, 11.dp), checked)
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
    HorizontalDivider(Modifier.padding(start = 70.dp), thickness = 0.5.dp)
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