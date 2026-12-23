package com.weirdstore.giainen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Màu WEIRDSTORE
private val BG = Color(0xFF17100F)
private val PANEL = Color(0xFF2A1C1B)
private val ACCENT = Color(0xFFC8323C)
private val FG = Color(0xFFF4EBDD)
private val MUTED = Color(0xFFB9A99A)
private val OK = Color(0xFF5BBF6A)

class MainActivity : ComponentActivity() {

    /** File mở từ trình quản lý file ("Mở bằng Giải nén"). */
    private val incoming = mutableStateOf<File?>(null)
    private val incomingError = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent { App(this, incoming, incomingError) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val uri = i?.data ?: return
        if (i.action != Intent.ACTION_VIEW) return
        val f = resolvePath(this, uri)
        if (f != null && f.isFile) incoming.value = f
        else incomingError.value = "Không đọc được đường dẫn file này. Mở file từ màn hình chính của Giải nén."
    }

    fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

// ---------------------------------------------------------------- quyền + đường dẫn

fun hasAccess(ctx: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/** Bộ nhớ trong + thẻ nhớ / USB. */
fun storageRoots(ctx: Context): List<Pair<String, File>> {
    val sm = ctx.getSystemService(StorageManager::class.java)
    val out = ArrayList<Pair<String, File>>()
    if (Build.VERSION.SDK_INT >= 30) {
        sm.storageVolumes.forEach { v ->
            val d = v.directory ?: return@forEach
            out += (if (v.isPrimary) "Bộ nhớ máy" else (v.getDescription(ctx) ?: "Thẻ nhớ")) to d
        }
    } else {
        out += "Bộ nhớ máy" to Environment.getExternalStorageDirectory()
        ctx.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { f ->
            f.path.substringBefore("/Android/").let { out += "Thẻ nhớ" to File(it) }
        }
    }
    return out.distinctBy { it.second.path }
}

/** content:// -> đường dẫn thật (để giải nén cạnh file và xóa được). */
fun resolvePath(ctx: Context, uri: Uri): File? {
    if (uri.scheme == "file") return uri.path?.let { File(it) }
    runCatching {
        if (DocumentsContract.isDocumentUri(ctx, uri)) {
            val id = DocumentsContract.getDocumentId(uri)
            when {
                id.startsWith("raw:") -> return File(id.removePrefix("raw:"))
                uri.authority == "com.android.externalstorage.documents" -> {
                    val type = id.substringBefore(':'); val rel = id.substringAfter(':', "")
                    val base = if (type.equals("primary", true)) Environment.getExternalStorageDirectory().path
                    else "/storage/$type"
                    return File(base, rel)
                }
            }
        }
    }
    // Trình quản lý file hay gửi đường dẫn trong cột _data
    runCatching {
        @Suppress("DEPRECATION")
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { p -> File(p).takeIf { it.isFile }?.let { return it } }
        }
    }
    // Đường dẫn dạng /external_files/… hoặc /root/…
    uri.path?.let { p ->
        listOf("/external_files/", "/external/", "/root/").forEach { pre ->
            if (p.contains(pre)) {
                val rel = p.substringAfter(pre)
                val f = if (pre == "/root/") File("/" + rel) else File(Environment.getExternalStorageDirectory(), rel)
                if (f.isFile) return f
            }
        }
    }
    return null
}

// ---------------------------------------------------------------- giao diện

private sealed interface Screen {
    data object Browse : Screen
    data object Scan : Screen
    data class Open(val file: File) : Screen
}

@Composable
private fun App(act: MainActivity, incoming: MutableState<File?>, incomingError: MutableState<String?>) {
    val ctx = LocalContext.current
    var access by remember { mutableStateOf(hasAccess(ctx)) }
    // Quay lại app sau khi cấp quyền
    val lifecycle = act.lifecycle
    DisposableEffect(Unit) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) access = hasAccess(ctx)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    Box(Modifier.fillMaxSize().background(BG).systemBarsPadding()) {
        if (!access) PermissionScreen(act) else Main(act, incoming, incomingError)
    }
}

@Composable
private fun PermissionScreen(act: MainActivity) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.logo_full), null, Modifier.size(96.dp))
        Spacer(Modifier.height(16.dp))
        Text("Giải nén", color = FG, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text("Cần quyền \"Quản lý tất cả file\" để mở file nén, giải nén cạnh file và xóa file nén sau khi xong.\nApp không dùng mạng, không gửi gì ra ngoài.",
            color = MUTED, fontSize = 14.sp)
        Spacer(Modifier.height(20.dp))
        Btn("Cấp quyền", Modifier.focusRequester(fr), primary = true) {
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching {
                    act.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${act.packageName}")))
                }.onFailure { act.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            } else {
                act.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            }
        }
    }
}

@Composable
private fun Main(act: MainActivity, incoming: MutableState<File?>, incomingError: MutableState<String?>) {
    val ctx = LocalContext.current
    val roots = remember { storageRoots(ctx) }
    var dir by remember { mutableStateOf<File?>(null) }   // null = danh sách bộ nhớ
    var screen by remember { mutableStateOf<Screen>(Screen.Browse) }
    var toast by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }   // đang giải nén: B không thoát màn

    LaunchedEffect(incoming.value) {
        incoming.value?.let { screen = Screen.Open(it); incoming.value = null }
    }
    LaunchedEffect(incomingError.value) { incomingError.value?.let { toast = it; incomingError.value = null } }

    fun back(): Boolean = if (busy) true else when (val s = screen) {
        is Screen.Open -> { screen = Screen.Browse; true }
        Screen.Scan -> { screen = Screen.Browse; true }
        Screen.Browse -> {
            val d = dir
            if (d == null) false
            else { dir = if (roots.any { it.second == d }) null else d.parentFile; true }
        }
    }
    BackHandler(enabled = screen != Screen.Browse || dir != null) { back() }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)
            .onPreviewKeyEvent { e ->
                // Nút B tay cầm = quay lại
                if (e.type == KeyEventType.KeyUp && e.key == Key.ButtonB) back() || run { act.finish(); true } else false
            }
    ) {
        Header(
            when (val s = screen) {
                is Screen.Open -> s.file.name
                Screen.Scan -> "Tìm file nén trong máy"
                Screen.Browse -> dir?.path ?: "Chọn bộ nhớ"
            }
        )
        Spacer(Modifier.height(8.dp))
        toast?.let {
            Text(it, color = FG, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(PANEL).clickable { toast = null }.padding(10.dp))
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.weight(1f)) {
            when (val s = screen) {
                Screen.Browse -> Browser(roots, dir, onDir = { dir = it }, onOpen = { screen = Screen.Open(it) },
                    onScan = { screen = Screen.Scan })
                Screen.Scan -> ScanList(roots, onOpen = { screen = Screen.Open(it) })
                is Screen.Open -> ArchiveScreen(act, s.file, onBusy = { busy = it },
                    onDone = { folder, msg ->
                        toast = msg
                        if (folder != null) dir = folder
                        screen = Screen.Browse
                    },
                    onBack = { screen = Screen.Browse })
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("A chọn  •  B quay lại  •  .zip  .rar (cả RAR5, nhiều phần)  .7z", color = MUTED, fontSize = 11.sp)
    }
}

@Composable
private fun Header(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.logo_full), null, Modifier.size(34.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("GIẢI NÉN", color = ACCENT, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            Text(title, color = FG, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------- duyệt thư mục

@Composable
private fun Browser(roots: List<Pair<String, File>>, dir: File?, onDir: (File?) -> Unit, onOpen: (File) -> Unit, onScan: () -> Unit) {
    val items by produceState<List<File>?>(null, dir) {
        value = if (dir == null) null else withContext(Dispatchers.IO) {
            (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") && (it.isDirectory || it.isArchive()) }
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        }
    }
    val fr = remember { FocusRequester() }
    LaunchedEffect(dir, items) { repeat(20) { if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect; kotlinx.coroutines.delay(50) } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (dir == null) {
            item { Row1("Tìm file nén trong máy", "Quét bộ nhớ, liệt kê mọi .zip / .rar / .7z", icon = "🔎", modifier = Modifier.focusRequester(fr), onClick = onScan) }
            items(roots) { (label, f) -> Row1(label, f.path, icon = "💾") { onDir(f) } }
        } else {
            val list = items
            item { Row1(".. (lên trên)", dir.parent ?: "", icon = "⬆", modifier = Modifier.focusRequester(fr)) {
                onDir(if (roots.any { it.second == dir }) null else dir.parentFile)
            } }
            when {
                list == null -> item { Text("Đang đọc…", color = MUTED, modifier = Modifier.padding(12.dp)) }
                list.isEmpty() -> item { Text("Không có thư mục hay file nén nào ở đây.", color = MUTED, modifier = Modifier.padding(12.dp)) }
                else -> items(list, key = { it.path }) { f ->
                    if (f.isDirectory) Row1(f.name, "Thư mục", icon = "📁") { onDir(f) }
                    else Row1(f.name, fmtSize(f.length()), icon = "🗜", accent = true) { onOpen(f) }
                }
            }
        }
    }
}

@Composable
private fun ScanList(roots: List<Pair<String, File>>, onOpen: (File) -> Unit) {
    var found by remember { mutableStateOf<List<File>?>(null) }
    LaunchedEffect(Unit) {
        found = withContext(Dispatchers.IO) {
            val out = ArrayList<File>()
            fun walk(d: File, depth: Int) {
                if (depth > 6 || out.size > 2000) return
                val kids = d.listFiles() ?: return
                for (k in kids) {
                    if (k.name.startsWith(".")) continue
                    if (k.isDirectory) {
                        if (depth == 1 && k.name == "Android") continue   // bỏ Android/data, obb
                        walk(k, depth + 1)
                    } else if (k.isArchive()) out += k
                }
            }
            roots.forEach { walk(it.second, 1) }
            out.sortedByDescending { it.lastModified() }
        }
    }
    val fr = remember { FocusRequester() }
    LaunchedEffect(found) { repeat(20) { if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect; kotlinx.coroutines.delay(50) } }
    val list = found
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            list == null -> item { Text("Đang quét bộ nhớ…", color = MUTED, modifier = Modifier.padding(12.dp)) }
            list.isEmpty() -> item { Text("Không tìm thấy file nén nào.", color = MUTED, modifier = Modifier.padding(12.dp)) }
            else -> itemsIndexed(list, key = { _, f -> f.path }) { i, f ->
                Row1(f.name, "${fmtSize(f.length())}  •  ${f.parent}", icon = "🗜", accent = true,
                    modifier = if (i == 0) Modifier.focusRequester(fr) else Modifier) { onOpen(f) }
            }
        }
    }
}

// ---------------------------------------------------------------- mở + giải nén

private sealed interface Phase {
    data object Loading : Phase
    data class Ready(val entries: List<Entry>, val volumes: Int) : Phase
    data class NeedPassword(val wrong: Boolean) : Phase
    data class Running(val done: Long, val total: Long, val current: String) : Phase
    data class Failed(val msg: String) : Phase
}

@Composable
private fun ArchiveScreen(act: MainActivity, file: File, onBusy: (Boolean) -> Unit, onDone: (File?, String) -> Unit, onBack: () -> Unit) {
    val prefs = remember { act.getSharedPreferences("giainen", Context.MODE_PRIVATE) }
    var deleteAfter by remember { mutableStateOf(prefs.getBoolean("xoa_sau", true)) }
    var subfolder by remember { mutableStateOf(prefs.getBoolean("thu_muc_rieng", true)) }
    var password by remember { mutableStateOf<String?>(null) }
    var phase by remember { mutableStateOf<Phase>(Phase.Loading) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cancel by remember { mutableStateOf(false) }

    LaunchedEffect(file, password) {
        phase = Phase.Loading
        phase = withContext(Dispatchers.IO) {
            try {
                ArchiveSession(file, password).use { s -> Phase.Ready(s.entries(), s.volumes.size) }
            } catch (e: WrongPassword) {
                Phase.NeedPassword(password != null)
            } catch (e: Throwable) {
                Phase.Failed("Không mở được file: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        val p = phase
        if (p is Phase.Ready && password == null && p.entries.any { it.encrypted }) phase = Phase.NeedPassword(false)
    }

    fun start() {
        prefs.edit().putBoolean("xoa_sau", deleteAfter).putBoolean("thu_muc_rieng", subfolder).apply()
        cancel = false
        act.keepScreenOn(true)
        onBusy(true)
        job = act.lifecycleScope.launch {
            phase = Phase.Running(0, 1, "")
            var last = 0L
            val r = withContext(Dispatchers.IO) {
                extractArchive(file, file.parentFile!!, subfolder, deleteAfter, password, { cancel }) { d, t, c ->
                    val now = System.currentTimeMillis()
                    if (now - last > 120) { last = now; phase = Phase.Running(d, t, c) }
                }
            }
            act.keepScreenOn(false)
            onBusy(false)
            when {
                r.ok -> onDone(r.dest, buildString {
                    append("Đã giải nén ${r.files} file (${fmtSize(r.bytes)}) vào ${r.dest?.name ?: "thư mục"}.")
                    if (r.deleted.isNotEmpty()) append(" Đã xóa ${r.deleted.size} file nén.")
                    else if (deleteAfter) append(" Chưa xóa được file nén.")
                })
                r.needPassword -> phase = Phase.NeedPassword(password != null)
                else -> phase = Phase.Failed((r.error ?: "Lỗi") + "\nFile nén vẫn giữ nguyên, chưa xóa.")
            }
        }
    }

    BackHandler(enabled = phase is Phase.Running) { cancel = true }

    val fr = remember { FocusRequester() }
    LaunchedEffect(phase::class) { repeat(20) { if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect; kotlinx.coroutines.delay(50) } }

    when (val p = phase) {
        Phase.Loading -> Text("Đang đọc file nén…", color = MUTED, modifier = Modifier.padding(12.dp))
        is Phase.Failed -> Column {
            Text(p.msg, color = FG, fontSize = 15.sp, modifier = Modifier.padding(12.dp))
            Btn("Quay lại", Modifier.focusRequester(fr)) { onBack() }
        }
        is Phase.NeedPassword -> PasswordBox(p.wrong, fr, onOk = { password = it }, onCancel = onBack)
        is Phase.Running -> Column(Modifier.fillMaxWidth().padding(8.dp)) {
            val frac = (p.done.toFloat() / p.total.coerceAtLeast(1)).coerceIn(0f, 1f)
            Text("Đang giải nén… ${(frac * 100).toInt()}%", color = FG, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                color = ACCENT, trackColor = PANEL)
            Spacer(Modifier.height(8.dp))
            Text("${fmtSize(p.done)} / ${fmtSize(p.total)}  •  ${p.current}", color = MUTED, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            Btn(if (cancel) "Đang hủy…" else "Hủy", Modifier.focusRequester(fr)) { cancel = true }
        }
        is Phase.Ready -> {
            val files = p.entries.filter { !it.isDir }
            val total = files.sumOf { it.size }
            val base = archiveBaseName(file)
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Text("${files.size} file  •  ${fmtSize(file.length())} → ${fmtSize(total)}" +
                        (if (p.volumes > 1) "  •  ${p.volumes} phần" else ""), color = MUTED, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Toggle("Giải nén vào thư mục riêng", if (subfolder) "→ ${file.parentFile?.name}/$base/" else "→ thẳng vào ${file.parentFile?.name}/",
                        subfolder, Modifier.focusRequester(fr)) { subfolder = !subfolder }
                    Spacer(Modifier.height(6.dp))
                    Toggle("Xóa file nén sau khi giải nén", if (deleteAfter) "Xong là xóa sạch (cả các phần .part2…)" else "Giữ lại file nén",
                        deleteAfter) { deleteAfter = !deleteAfter }
                    Spacer(Modifier.height(14.dp))
                    Btn("Giải nén", primary = true) { start() }
                    Spacer(Modifier.height(6.dp))
                    Btn("Quay lại") { onBack() }
                }
                Spacer(Modifier.width(12.dp))
                LazyColumn(
                    Modifier.weight(1.2f).fillMaxHeight().clip(RoundedCornerShape(10.dp)).background(PANEL).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(p.entries.take(500)) { e ->
                        Row {
                            Text((if (e.isDir) "📁 " else "") + e.path, color = if (e.isDir) MUTED else FG, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (!e.isDir) Text(fmtSize(e.size), color = MUTED, fontSize = 11.sp)
                        }
                    }
                    if (p.entries.size > 500) item { Text("… và ${p.entries.size - 500} mục nữa", color = MUTED, fontSize = 12.sp) }
                }
            }
        }
    }
}

@Composable
private fun PasswordBox(wrong: Boolean, fr: FocusRequester, onOk: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Column(Modifier.padding(8.dp)) {
        Text(if (wrong) "Sai mật khẩu, nhập lại:" else "File này có mật khẩu:", color = FG, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = text, onValueChange = { text = it }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().focusRequester(fr)
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Mở", primary = true) { if (text.isNotEmpty()) onOk(text) }
            Btn("Hủy") { onCancel() }
        }
    }
}

// ---------------------------------------------------------------- ô dùng chung (tay cầm: viền sáng khi đang chọn)

@Composable
private fun Row1(title: String, sub: String, icon: String, accent: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (focused) ACCENT.copy(alpha = 0.28f) else PANEL)
            .border(if (focused) 2.dp else 1.dp, if (focused) ACCENT else Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, fontSize = 20.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (accent) FG else FG, fontSize = 15.sp, fontWeight = if (accent) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, color = MUTED, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Btn(label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Text(
        label, color = if (primary) Color.White else FG, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold,
        modifier = modifier.clip(RoundedCornerShape(50))
            .background(if (primary) ACCENT else PANEL)
            .border(if (focused) 3.dp else 1.dp, if (focused) FG else Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 26.dp, vertical = 10.dp)
    )
}

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (focused) ACCENT.copy(alpha = 0.28f) else PANEL)
            .border(if (focused) 2.dp else 1.dp, if (focused) ACCENT else Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = FG, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = MUTED, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.size(width = 44.dp, height = 24.dp).clip(RoundedCornerShape(50)).background(if (on) OK else Color(0xFF55463F)),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
        ) { Box(Modifier.padding(3.dp).size(18.dp).clip(RoundedCornerShape(50)).background(Color.White)) }
    }
}
