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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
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
    val adbStatus by RemoteService.adbStatus.collectAsState()
    val serverRunning by RemoteService.serverRunning.collectAsState()
    val serverUrl by RemoteService.serverUrl.collectAsState()
    val scroll = rememberScrollState()

    val statusText = when (adbStatus) {
        AdbStatus.CONNECTED -> "متصل بـ ADB ✓ — الريموت جاهز"
        AdbStatus.NOT_LISTENING -> "غير متصل — المنفذ 5555 مغلق (شغّل adb tcpip 5555 من الكمبيوتر)"
        AdbStatus.AUTH_PENDING -> "بانتظار الموافقة — وافق على «السماح بتصحيح USB» على الشاشة"
        AdbStatus.ERROR -> "تعذر الاتصال بـ ADB"
    }
    val statusColor = when (adbStatus) {
        AdbStatus.CONNECTED -> Color(0xFF22C55E)
        AdbStatus.AUTH_PENDING -> Color(0xFFF59E0B)
        else -> Color(0xFFEF4444)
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

        Button(
            onClick = { RemoteService.requestRetry() },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE50914))
        ) {
            Text("إعادة المحاولة", fontSize = 20.sp, modifier = Modifier.padding(8.dp))
        }

        Spacer(Modifier.height(24.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF151A2E), RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("الإعداد لمرة واحدة (أندرويد 10):", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("1. الإعدادات ← تفضيلات الجهاز ← حول ← اضغط «النسخة» 7 مرات لتفعيل خيارات المطوّر.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("2. خيارات المطوّر ← فعّل «تصحيح USB».", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("3. من كمبيوتر على نفس الواي فاي: adb connect <IP-الشاشة>:5555 ثم adb tcpip 5555", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("4. وافق على «السماح بتصحيح USB» على الشاشة وعلّم «السماح دائمًا».", fontSize = 18.sp, color = Color(0xFFC8CDDD))
            Text("5. لو الشاشة اتقفلت تمامًا واتفتحت تاني، كرر الخطوة 3 مرة واحدة.", fontSize = 18.sp, color = Color(0xFFC8CDDD))
        }
    }
}
