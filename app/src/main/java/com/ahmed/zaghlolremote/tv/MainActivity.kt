package com.ahmed.zaghlolremote.tv

import android.graphics.Bitmap
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.zaghlolremote.tv.ui.ZaghlolRemoteTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        RemoteService.start(this)
        setContent {
            ZaghlolRemoteTheme {
                RemoteScreen()
            }
        }
    }
}

private fun qrBitmap(text: String, size: Int = 480): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
private fun RemoteScreen() {
    val bridgeState by RemoteService.bridgeState.collectAsState()
    val pairingError by RemoteService.pairingError.collectAsState()
    val serverRunning by RemoteService.serverRunning.collectAsState()
    val serverUrl by RemoteService.serverUrl.collectAsState()
    val scroll = rememberScrollState()

    var pin by remember { mutableStateOf("") }
    var pinMessage by remember { mutableStateOf("") }
    var pinBusy by remember { mutableStateOf(false) }

    val (statusText, statusColor) = when (bridgeState) {
        is BridgeState.Ready -> "متصل بالشاشة ✓ — الريموت جاهز" to Color(0xFF22C55E)
        is BridgeState.PairingAwaitingPin -> "اكتب كود الاقتران اللي ظاهر على الشاشة" to Color(0xFFF59E0B)
        is BridgeState.NeedsPairing -> "جارٍ بدء الاقتران مع الشاشة…" to Color(0xFFF59E0B)
        is BridgeState.Connecting -> "جارٍ الاتصال بخدمة الريموت…" to Color(0xFFF59E0B)
        is BridgeState.Error -> "تعذر الاتصال — ${(bridgeState as BridgeState.Error).message}" to Color(0xFFEF4444)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E1A))
            .verticalScroll(scroll)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("ريموت زغلول", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            "افتح الرابط من أي موبايل على نفس الواي فاي",
            fontSize = 20.sp, color = Color(0xFF9AA0B5)
        )
        Spacer(Modifier.height(20.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .background(statusColor, RoundedCornerShape(8.dp))
            )
            Spacer(Modifier.width(10.dp))
            Text(statusText, fontSize = 22.sp, color = statusColor)
        }
        Spacer(Modifier.height(20.dp))

        if (bridgeState is BridgeState.PairingAwaitingPin) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF151A2E), RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "ظهر كود من 6 حروف على الشاشة — اكتبه هنا أو من موبايلك على نفس الرابط:",
                    fontSize = 19.sp, color = Color.White
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 6) pin = it.uppercase() },
                    label = { Text("كود الاقتران") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedLabelColor = Color(0xFF9AA0B5),
                        unfocusedLabelColor = Color(0xFF9AA0B5),
                        focusedContainerColor = Color(0xFF0B0E1A),
                        unfocusedContainerColor = Color(0xFF0B0E1A)
                    ),
                    modifier = Modifier.fillMaxWidth(0.6f)
                )
                Button(
                    onClick = {
                        pinBusy = true
                        pinMessage = ""
                        RemoteService.instance?.submitPin(pin) { ok, msg ->
                            pinBusy = false
                            pinMessage = msg
                            if (ok) pin = ""
                        } ?: run { pinBusy = false; pinMessage = "الخدمة مش شغالة" }
                    },
                    enabled = !pinBusy && pin.length == 6,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE50914))
                ) {
                    Text(if (pinBusy) "جارٍ التأكيد…" else "تأكيد الكود", fontSize = 20.sp, modifier = Modifier.padding(8.dp))
                }
                if (pinMessage.isNotEmpty()) {
                    Text(pinMessage, fontSize = 18.sp, color = Color(0xFFF59E0B))
                }
                if (!pairingError.isNullOrEmpty()) {
                    Text(pairingError!!, fontSize = 18.sp, color = Color(0xFFEF4444))
                }
            }
            Spacer(Modifier.height(20.dp))
        }

        if (serverRunning && serverUrl.isNotEmpty()) {
            val bitmap = remember(serverUrl) { qrBitmap(serverUrl) }
            Box(
                modifier = Modifier
                    .background(Color.White, RoundedCornerShape(16.dp))
                    .padding(16.dp)
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "QR code",
                    modifier = Modifier.size(280.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(serverUrl, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                "امسح الكود بالموبايل أو اكتب الرابط في المتصفح",
                fontSize = 18.sp, color = Color(0xFF9AA0B5)
            )
        } else {
            Text("جارٍ تشغيل خادم الريموت…", fontSize = 22.sp, color = Color(0xFFF59E0B))
        }

        Spacer(Modifier.height(24.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { RemoteService.requestRetry() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE50914))
            ) {
                Text("إعادة المحاولة", fontSize = 20.sp, modifier = Modifier.padding(8.dp))
            }
            Button(
                onClick = { RemoteService.instance?.resetPairing() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF232947))
            ) {
                Text("إعادة الاقتران", fontSize = 20.sp, modifier = Modifier.padding(8.dp))
            }
        }

        Spacer(Modifier.height(24.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF151A2E), RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("الإعداد لمرة واحدة:", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("1. نزّل التطبيق على الشاشة وافتحه.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("2. هيظهر كود اقتران من 6 حروف على الشاشة.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("3. اكتب الكود هنا على الشاشة، أو من موبايلك على رابط الريموت.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("4. خلاص — الاقتران بيتحفظ، ومش هتحتاجه تاني. لا كمبيوتر ولا أوامر ADB ولا وضع مطوّر.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
        }
    }
}
