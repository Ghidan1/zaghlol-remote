package com.ahmed.zaghlolremote

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ahmed.zaghlolremote.ui.ButtonBorder
import com.ahmed.zaghlolremote.ui.ConnectedGreen
import com.ahmed.zaghlolremote.ui.DisconnectedRed
import com.ahmed.zaghlolremote.ui.DpadSurface
import com.ahmed.zaghlolremote.ui.TealAccent
import com.ahmed.zaghlolremote.ui.TealDarkText
import com.ahmed.zaghlolremote.ui.ZaghlolRemoteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ZaghlolRemoteTheme {
                // Arabic-first UI: force RTL layout regardless of system locale.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val vm: RemoteViewModel = viewModel()
                    val screen by vm.screen.collectAsStateWithLifecycle()
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        when (val s = screen) {
                            is Screen.Discovery -> DiscoveryScreen(vm)
                            is Screen.Pairing -> PairingScreen(vm, s.tv)
                            is Screen.Remote -> RemoteScreen(vm, s.tv)
                            is Screen.Diagnostics -> DiagnosticsScreen(vm)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusLine(message: String?, onDismiss: () -> Unit) {
    if (message != null) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            fontSize = 14.sp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onDismiss() }
                .padding(vertical = 6.dp)
        )
    }
}

@Composable
private fun DiscoveryScreen(vm: RemoteViewModel) {
    val discovered by vm.discoveredTvs.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val paired by vm.pairedTvs.collectAsStateWithLifecycle()
    val status by vm.statusMessage.collectAsStateWithLifecycle()
    var manualIp by remember { mutableStateOf("") }
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(20.dp)
    ) {
        Text("زغلول ريموت", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(
            "ريموت شاشتك من موبايلك — من غير أي تطبيق على الشاشة",
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Spacer(Modifier.height(16.dp))

        if (scanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Text("بدوّر على الشاشات في الواي فاي…", fontSize = 14.sp)
        } else {
            Text("تم البحث", fontSize = 14.sp, color = MaterialTheme.colorScheme.secondary)
        }
        StatusLine(status) { vm.dismissStatus() }
        Spacer(Modifier.height(12.dp))

        Text("الشاشات اللي لقيتها", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        if (discovered.isEmpty() && !scanning) {
            Text(
                "مفيش شاشات ظاهرة — اتأكد إن الموبايل والشاشة على نفس الواي فاي، وإن خدمة الريموت شغالة على الشاشة.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        discovered.forEach { tv ->
            val isPaired = paired.any {
                it.certKey == RemoteViewModel.certKeyForService(tv.name) || it.host == tv.host
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { vm.connectTo(vm.targetFromDiscovered(tv)) },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tv.name, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(tv.host, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
                    }
                    if (isPaired) {
                        Text("مقترنة ✓", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        val discoveredHosts = discovered.map { it.host }.toSet()
        val knownNotFound = paired.filter { it.host !in discoveredHosts }
        if (knownNotFound.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("شاشات مقترنة قبل كده", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            knownNotFound.forEach { tv ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable {
                            vm.connectTo(TvTarget(tv.name, tv.host, 6466, tv.certKey))
                        },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tv.name, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(tv.host, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
                        }
                        Text("مقترنة ✓", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text("أو اكتب IP الشاشة بنفسك", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = manualIp,
                onValueChange = { manualIp = it },
                label = { Text("مثال: 192.168.1.50") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { vm.connectManualIp(manualIp) }) { Text("اتصال") }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { vm.refreshDiscovery() }) { Text("دوّر تاني") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { vm.openDiagnostics() }) { Text("سجل التشخيص") }
        Spacer(Modifier.height(12.dp))
        Text(
            "لو الريموت مش شغال، افتح سجل التشخيص وابعت لنا نسخة منه — بيوضح بالظبط الجلسة بتموت فين.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "لازم الموبايل والشاشة يكونوا على نفس شبكة الواي فاي. أول مرة هتحتاج تكتب كود الاقتران اللي هيظهر على الشاشة، وبعدها الاتصال بيكون تلقائي.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}

/**
 * Diagnostics log screen: the full session timeline (newest first) with a
 * share button. When the remote misbehaves, this log shows exactly where
 * the session died — TLS handshake, configure exchange, pings sent and
 * answered, send failures, read-loop exits, reconnect attempts.
 */
@Composable
private fun DiagnosticsScreen(vm: RemoteViewModel) {
    val lines by vm.diagLines.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        Text("سجل التشخيص", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "كل اللي حصل بين التطبيق والشاشة — الاقتران، الجلسة، الـ ping، والأخطاء. الأحدث فوق.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.secondary
        )
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "سجل تشخيص زغلول ريموت")
                    putExtra(Intent.EXTRA_TEXT, vm.shareDiagText())
                }
                context.startActivity(Intent.createChooser(shareIntent, "مشاركة سجل التشخيص"))
            }) { Text("مشاركة السجل") }
            OutlinedButton(onClick = { vm.clearDiag() }) { Text("مسح السجل") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { vm.closeDiagnostics() }) { Text("رجوع") }
        }
        Spacer(Modifier.height(12.dp))
        if (lines.isEmpty()) {
            Text(
                "السجل فاضي — اعمل اتصال بالشاشة الأول وهتظهر الأحداث هنا.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.secondary
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(lines.asReversed()) { line ->
                    Text(
                        text = line,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingScreen(vm: RemoteViewModel, tv: TvTarget) {
    val pinError by vm.pinError.collectAsStateWithLifecycle()
    val pairingError by vm.pairingError.collectAsStateWithLifecycle()
    val awaitingPin by vm.pairingAwaitingPin.collectAsStateWithLifecycle()
    var pin by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // The whole point of this screen: the user must see WHERE the code
    // goes. Focus the PIN field and pop the keyboard as soon as the
    // screen opens, so the field is unmistakable.
    LaunchedEffect(tv) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("الاتصال بالشاشة", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(tv.name, fontSize = 18.sp)
        Text(tv.host, fontSize = 14.sp, color = MaterialTheme.colorScheme.secondary)
        Spacer(Modifier.height(24.dp))

        // Live connection status — never leave the user guessing.
        when {
            pairingError != null -> {
                Text(pairingError!!, color = MaterialTheme.colorScheme.error, fontSize = 15.sp)
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { vm.retryPairing() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("حاول تاني", fontSize = 17.sp) }
            }
            awaitingPin -> {
                Text("الكود ظهر على الشاشة — اكتبه هنا:", fontSize = 16.sp)
            }
            else -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text(
                    "جارٍ الاتصال بالشاشة… الكود هيظهر على الشاشة خلال ثواني.",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = pin,
            onValueChange = { v ->
                pin = v.filter { c -> c.isDigit() || c in 'a'..'f' || c in 'A'..'F' }.take(6)
            },
            label = { Text("كود الاقتران (6 حروف/أرقام)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
        )
        if (pinError != null) {
            Spacer(Modifier.height(8.dp))
            Text(pinError!!, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { vm.submitPin(pin) },
            enabled = pin.length == 6 && awaitingPin,
            modifier = Modifier.fillMaxWidth()
        ) { Text("اقتران", fontSize = 17.sp) }
        if (!awaitingPin && pairingError == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "مستني الكود يظهر على الشاشة…",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { vm.retryPairing() }) { Text("الكود مش ظاهر؟ حاول تاني") }
        TextButton(onClick = { vm.disconnect() }) { Text("إلغاء") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteScreen(vm: RemoteViewModel, tv: TvTarget) {
    val status by vm.statusMessage.collectAsStateWithLifecycle()
    val connected by vm.connected.collectAsStateWithLifecycle()
    val customApps by vm.customApps.collectAsStateWithLifecycle()
    val apps = RemoteViewModel.CURATED_APPS +
        customApps.map { AppShortcut(it.label, it.packageName, true) }
    var text by remember { mutableStateOf("") }
    var addLabel by remember { mutableStateOf("") }
    var addPackage by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Live connection dot: green ONLY while the session is really
            // alive. v2.0.2 showed a permanent "متصل" even after the
            // session had died — the buttons then did nothing.
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(if (connected) ConnectedGreen else DisconnectedRed, CircleShape)
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(tv.name, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (connected) "متصل" else "غير متصل",
                    fontSize = 13.sp,
                    color = if (connected) ConnectedGreen else DisconnectedRed
                )
            }
            if (!connected) {
                TextButton(onClick = { vm.reconnect() }) { Text("إعادة الاتصال") }
            }
            TextButton(onClick = { vm.disconnect() }) { Text("قطع الاتصال") }
        }
        if (!connected) {
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "انقطع الاتصال بالشاشة — الأزرار مش هتشتغل لحد ما يرجع.",
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { vm.reconnect() }) { Text("إعادة الاتصال") }
                }
            }
        }
        StatusLine(status) { vm.dismissStatus() }
        Spacer(Modifier.height(12.dp))

        // D-pad — dark slate discs, white chevrons, subtle border.
        Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            RemoteKeyButton("▲", "DPAD_UP", vm)
        }
        Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            RemoteKeyButton("◀", "DPAD_LEFT", vm)
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { vm.sendKey("DPAD_CENTER") },
                modifier = Modifier.size(76.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TealAccent,
                    contentColor = TealDarkText
                )
            ) { Text("OK", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(8.dp))
            RemoteKeyButton("▶", "DPAD_RIGHT", vm)
        }
        Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            RemoteKeyButton("▼", "DPAD_DOWN", vm)
        }
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            OutlinedButton(onClick = { vm.sendKey("BACK") }) { Text("رجوع") }
            OutlinedButton(onClick = { vm.sendKey("HOME") }) { Text("الرئيسية") }
            OutlinedButton(onClick = { vm.sendKey("MENU") }) { Text("القائمة") }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            OutlinedButton(onClick = { vm.sendKey("MEDIA_PLAY_PAUSE") }) { Text("تشغيل / إيقاف") }
            OutlinedButton(onClick = { vm.sendKey("POWER") }) { Text("باور") }
        }
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { vm.sendKey("VOLUME_DOWN") }) { Text("− صوت", fontSize = 17.sp) }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { vm.sendKey("VOLUME_UP") }) { Text("صوت +", fontSize = 17.sp) }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = { vm.sendKey("VOLUME_MUTE") }) { Text("كتم") }
        }
        Spacer(Modifier.height(20.dp))

        // Text input
        Text("كتابة على الشاشة", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("اكتب هنا…") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { if (vm.sendText(text)) text = "" }) { Text("إرسال") }
        }
        Text(
            "الكتابة بتروح لحقل النص المفتوح على الشاشة (بحث مثلًا).",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(20.dp))

        // App launcher
        Text("تشغيل تطبيق", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            apps.forEach { app ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { vm.launchApp(app.packageName) }) {
                        Text(app.label)
                    }
                    if (app.custom) {
                        TextButton(onClick = { vm.removeCustomApp(app.packageName) }) {
                            Text("✕")
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = addLabel,
            onValueChange = { addLabel = it },
            label = { Text("اسم التطبيق") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = addPackage,
                onValueChange = { addPackage = it },
                label = { Text("اسم الحزمة — مثال: com.example.app") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                if (vm.addCustomApp(addLabel, addPackage)) {
                    addLabel = ""
                    addPackage = ""
                    addError = null
                } else {
                    addError = "اكتب اسم واسم حزمة صحيح (فيه نقطة)."
                }
            }) { Text("إضافة") }
        }
        if (addError != null) {
            Spacer(Modifier.height(6.dp))
            Text(addError!!, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
        TextButton(onClick = { vm.forgetTv(tv) }) {
            Text("نسيان الشاشة وإعادة الاقتران من جديد", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun RemoteKeyButton(label: String, keyName: String, vm: RemoteViewModel) {
    Button(
        onClick = { vm.sendKey(keyName) },
        modifier = Modifier.size(76.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = DpadSurface,
            contentColor = Color.White
        ),
        border = BorderStroke(1.dp, ButtonBorder)
    ) {
        Text(label, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}
