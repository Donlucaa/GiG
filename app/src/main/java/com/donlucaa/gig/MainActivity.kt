package com.donlucaa.gig

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

const val TV_IP = "192.168.188.140"
const val TV_MAC = "68:FC:CA:85:90:08"

private val Bg = Color(0xFF07090D)
private val Panel = Color(0xFF0D1119)
private val Accent = Color(0xFF6EE7F9)
private val Muted = Color(0xFF8A93A6)
private val KeyTint = Color(0xFFC9D1E0)

object TvRemote {

    // Samsung nutzt ein selbstsigniertes Zertifikat. Das ist nur für dein Heimnetz gedacht.
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    private val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
    }

    private val client = OkHttpClient.Builder()
        .sslSocketFactory(sslContext.socketFactory, trustAll)
        .hostnameVerifier { _, _ -> true }
        .connectTimeout(3, TimeUnit.SECONDS)
        .build()

    // Einschalten: Magic Packet an die MAC-Adresse (Wake-on-LAN)
    fun wakeOnLan(mac: String) {
        val macBytes = mac.split(":").map { it.toInt(16).toByte() }
        val packet = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { macBytes[it % 6] }
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName("255.255.255.255"), 9))
        }
    }

    // Prüft über die API, ob der Fernseher läuft
    fun checkPower(onResult: (Boolean) -> Unit) {
        val request = Request.Builder().url("http://$TV_IP:8001/api/v2/").build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = onResult(false)
            override fun onResponse(call: Call, response: Response) {
                val body = response.use { it.body?.string().orEmpty() }
                onResult(body.contains("\"PowerState\":\"on\""))
            }
        })
    }

    // Taste senden, z. B. "KEY_POWER", "KEY_UP", "KEY_ENTER"
    fun sendKey(context: Context, key: String, onDone: (Boolean) -> Unit) {
        val prefs = context.getSharedPreferences("tv", Context.MODE_PRIVATE)
        val name = URLEncoder.encode(Base64.encodeToString("TVRemote".toByteArray(), Base64.NO_WRAP), "UTF-8")
        val token = prefs.getString("token", null)
        val url = "wss://$TV_IP:8002/api/v2/channels/samsung.remote.control?name=$name" +
                (token?.let { "&token=$it" } ?: "")

        var finished = false
        fun finish(ok: Boolean) {
            if (!finished) {
                finished = true
                onDone(ok)
            }
        }

        client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                // Erst nach der Freigabe am Fernseher kommt "ms.channel.connect"
                if (!text.contains("ms.channel.connect")) return
                Regex("\"token\"\\s*:\\s*\"(\\d+)\"").find(text)?.let {
                    prefs.edit().putString("token", it.groupValues[1]).apply()
                }
                webSocket.send(command(key))
                webSocket.close(1000, null)
                finish(true)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = finish(false)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish(false)
        })
    }

    private fun command(key: String) =
        """{"method":"ms.remote.control","params":{"Cmd":"Click","DataOfCmd":"$key","Option":"false","TypeOfRemote":"SendRemoteKey"}}"""
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Panel)) {
                RemoteScreen()
            }
        }
    }
}

@Composable
fun RemoteScreen() {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var tvOn by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Verbinde …") }

    fun press(key: String) = TvRemote.sendKey(context, key) { ok ->
        handler.post { status = if (ok) "Gesendet" else "Keine Verbindung" }
    }

    fun togglePower() {
        if (tvOn) {
            TvRemote.sendKey(context, "KEY_POWER") { ok ->
                handler.post {
                    if (ok) {
                        tvOn = false
                        status = "Aus"
                    } else {
                        status = "Keine Verbindung"
                    }
                }
            }
        } else {
            status = "Wird eingeschaltet …"
            Thread { TvRemote.wakeOnLan(TV_MAC) }.start()
            handler.postDelayed({
                TvRemote.checkPower { on ->
                    handler.post {
                        tvOn = on
                        status = if (on) "An · im WLAN" else "Keine Antwort"
                    }
                }
            }, 6000)
        }
    }

    LaunchedEffect(Unit) {
        TvRemote.checkPower { on ->
            handler.post {
                tvOn = on
                status = if (on) "An · im WLAN" else "Aus"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg)
            .padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 24.dp)
    ) {
        Text("Wohnzimmer", color = Muted, fontSize = 13.sp)
        Text("Samsung TV", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Accent))
            Spacer(Modifier.width(8.dp))
            Text(status, color = Muted, fontSize = 13.sp)
        }

        Spacer(Modifier.weight(1f))

        // Power-Knopf mit Leuchten
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(168.dp)
                .shadow(32.dp, CircleShape, ambientColor = Accent, spotColor = Accent)
                .clip(CircleShape)
                .background(Color(0xFF141A26))
                .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape)
                .clickable { togglePower() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.PowerSettingsNew,
                contentDescription = "Fernseher ein- oder ausschalten",
                tint = if (tvOn) Accent else Muted,
                modifier = Modifier.size(56.dp)
            )
        }

        Spacer(Modifier.height(36.dp))

        // Steuerkreuz mit OK
        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(200.dp)
                .clip(CircleShape)
                .background(Panel)
                .border(1.dp, Color.White.copy(alpha = 0.07f), CircleShape),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            KeyButton(Icons.Filled.KeyboardArrowUp, "Hoch") { press("KEY_UP") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                KeyButton(Icons.Filled.KeyboardArrowLeft, "Links") { press("KEY_LEFT") }
                OkButton { press("KEY_ENTER") }
                KeyButton(Icons.Filled.KeyboardArrowRight, "Rechts") { press("KEY_RIGHT") }
            }
            KeyButton(Icons.Filled.KeyboardArrowDown, "Runter") { press("KEY_DOWN") }
        }

        Spacer(Modifier.height(20.dp))

        // Schnelltasten
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            UtilityButton("Zurück", Icons.Filled.ArrowBack) { press("KEY_RETURN") }
            UtilityButton("Home", Icons.Filled.Home) { press("KEY_HOME") }
            UtilityButton("Menü", Icons.Filled.Menu) { press("KEY_MENU") }
            UtilityButton("Stumm", Icons.Filled.VolumeOff) { press("KEY_MUTE") }
        }
    }
}

@Composable
fun KeyButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = description, tint = KeyTint, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun OkButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .background(Color(0xFF161C28))
            .border(1.dp, Color.White.copy(alpha = 0.1f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text("OK", color = Accent, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
fun UtilityButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(width = 56.dp, height = 52.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Panel)
                .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(18.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = KeyTint, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Muted, fontSize = 11.sp)
    }
}
