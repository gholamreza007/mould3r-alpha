package com.mould3r.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF8CB8FF),
                secondary = Color(0xFF9ADBC8),
                background = Color(0xFF101318),
                surface = Color(0xFF191E25)
            )) {
                Mould3rHome()
            }
        }
    }
}

@Composable
private fun Mould3rHome() {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("MOULD3R", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("Mould design studio", fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("0.1 DEV", color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
            }

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .background(Color(0xFF080B10), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier.size(76.dp)
                            .background(Color(0xFF1B2A3B), RoundedCornerShape(22.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("3D", color = MaterialTheme.colorScheme.primary,
                            fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("3D workspace", fontSize = 19.sp, fontWeight = FontWeight.Medium)
                    Text("Geometry viewport is being ported",
                        color = Color(0xFF9AA6B5), fontSize = 13.sp)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PROJECT", color = MaterialTheme.colorScheme.secondary,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                StatusRow("Native geometry engine", "Integration in progress")
                StatusRow("STEP / STL import", "Not connected yet")
                StatusRow("Mould tools", "Porting phase")
            }
            Text("This is an early Android shell. No CAD operations are enabled yet.",
                color = Color(0xFF7F8B99), fontSize = 11.sp)
        }
    }
}

@Composable
private fun StatusRow(title: String, status: String) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, modifier = Modifier.weight(1f), fontSize = 13.sp)
        Text(status, color = Color(0xFF9AA6B5), fontSize = 11.sp)
    }
}
