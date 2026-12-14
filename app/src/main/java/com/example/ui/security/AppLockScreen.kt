package com.example.ui.security

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.example.security.SecurityManager

private val LockBg = Color(0xFF040208)
private val LockCardBg = Color(0xFF130F1C)
private val LockGold = Color(0xFFFFB300)
private val LockAmber = Color(0xFFFFD54F)
private val LockOrange = Color(0xFFFF9100)
private val LockError = Color(0xFFFF5252)

/**
 * Full-screen Rafel Dark + Amber/Gold PIN & Biometric App Lock overlay.
 * Verifies against salted SHA-256 hash stored in [SecurityManager].
 */
@Composable
fun AppLockScreen(
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var enteredPin by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val biometricEnabled = remember {
        SecurityManager.isBiometricEnabled(context) && SecurityManager.canUseBiometric(context)
    }

    fun triggerBiometric() {
        val activity = context as? FragmentActivity
        if (activity != null) {
            SecurityManager.promptBiometricUnlock(
                activity = activity,
                onSuccess = { onUnlocked() },
                onError = { msg -> errorMsg = msg }
            )
        }
    }

    LaunchedEffect(biometricEnabled) {
        if (biometricEnabled) {
            triggerBiometric()
        }
    }

    fun appendDigit(digit: String) {
        if (enteredPin.length >= 8) return
        errorMsg = null
        val updated = enteredPin + digit
        enteredPin = updated
        if (updated.length >= 4 && SecurityManager.verifyPin(context, updated)) {
            SecurityManager.unlockSession()
            onUnlocked()
        } else if (updated.length == 8) {
            errorMsg = "Incorrect PIN. Try again."
            enteredPin = ""
        }
    }

    fun verifyCurrentPin() {
        if (enteredPin.length < 4) {
            errorMsg = "Enter at least 4 digits."
            return
        }
        if (SecurityManager.verifyPin(context, enteredPin)) {
            SecurityManager.unlockSession()
            onUnlocked()
        } else {
            errorMsg = "Incorrect PIN. Try again."
            enteredPin = ""
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(LockBg, Color(0xFF0B0714), LockBg)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("app_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(LockGold.copy(alpha = 0.14f))
                    .border(1.5.dp, LockGold.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Rafel Locked",
                    tint = LockAmber,
                    modifier = Modifier.size(32.dp)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "RAFEL LOCKED",
                    color = LockGold,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Enter your PIN to continue",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // PIN dots display
            Row(
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .testTag("app_lock_pin_display"),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val dotCount = maxOf(4, enteredPin.length)
                for (i in 0 until dotCount) {
                    val filled = i < enteredPin.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(if (filled) LockAmber else Color.Transparent)
                            .border(
                                width = 1.5.dp,
                                color = if (filled) LockGold else Color.White.copy(alpha = 0.35f),
                                shape = CircleShape
                            )
                    )
                }
            }

            AnimatedVisibility(visible = !errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg.orEmpty(),
                    color = LockError,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }

            // Numeric Keypad
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { rowDigits ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        rowDigits.forEach { digit ->
                            PinKeyButton(
                                label = digit,
                                onClick = { appendDigit(digit) },
                                modifier = Modifier.testTag("pin_key_$digit")
                            )
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (biometricEnabled) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(LockGold.copy(alpha = 0.16f))
                                .border(1.dp, LockGold.copy(alpha = 0.45f), CircleShape)
                                .clickable { triggerBiometric() }
                                .testTag("app_lock_biometric_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fingerprint,
                                contentDescription = "Unlock with Biometrics",
                                tint = LockAmber,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.size(68.dp))
                    }

                    PinKeyButton(
                        label = "0",
                        onClick = { appendDigit("0") },
                        modifier = Modifier.testTag("pin_key_0")
                    )

                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(LockCardBg)
                            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                            .clickable {
                                if (enteredPin.isNotEmpty()) {
                                    enteredPin = enteredPin.dropLast(1)
                                    errorMsg = null
                                }
                            }
                            .testTag("pin_key_backspace"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = "Delete Digit",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            if (enteredPin.length >= 4) {
                Button(
                    onClick = { verifyCurrentPin() },
                    colors = ButtonDefaults.buttonColors(containerColor = LockGold, contentColor = Color.Black),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(48.dp)
                        .testTag("app_lock_unlock_button")
                ) {
                    Text("Unlock", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun PinKeyButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = LockCardBg,
        border = BorderStroke(1.dp, LockGold.copy(alpha = 0.25f)),
        modifier = modifier.size(68.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
