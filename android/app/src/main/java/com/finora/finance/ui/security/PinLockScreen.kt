package com.finora.finance.ui.security

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finora.finance.core.designsystem.FinoraTheme

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun PinLockScreen(
    biometricEnabled: Boolean,
    biometricAvailable: Boolean,
    hasPinConfigured: Boolean,
    isVerifying: Boolean = false,
    errorNonce: Int = 0,
    lockoutRemainingSec: Int,
    errorMessage: String?,
    onSubmitPin: (String) -> Unit,
    onRequestBiometric: () -> Unit,
    onRecoverKeystoreWithNewPin: (String, (Result<Unit>) -> Unit) -> Unit = { _, cb -> cb(Result.failure(IllegalStateException("Pemulihan tidak tersedia."))) },
    modifier: Modifier = Modifier
) {
    var pinInput by remember { mutableStateOf("") }
    var biometricPromptTriggered by remember { mutableStateOf(false) }
    var showRecoveryDialog by remember { mutableStateOf(false) }
    var recoveryPinDraft by remember { mutableStateOf("") }
    var recoveryPinConfirm by remember { mutableStateOf("") }
    var recoveryAcknowledged by remember { mutableStateOf(false) }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var recoveryBusy by remember { mutableStateOf(false) }

    LaunchedEffect(errorNonce) {
        if (errorNonce > 0) {
            pinInput = ""
        }
    }

    LaunchedEffect(biometricEnabled, biometricAvailable) {
        if (biometricEnabled && biometricAvailable && !biometricPromptTriggered) {
            biometricPromptTriggered = true
            onRequestBiometric()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("pin_lock_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(FinoraTheme.colors.secondary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Terkunci",
                    tint = FinoraTheme.colors.secondary,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "FINORA Terkunci",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Masukkan PIN (4–8 digit) untuk membuka catatan keuangan Anda",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(20.dp))

            // Visual PIN progress dots (up to 8 digits)
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val displaySlots = maxOf(6, pinInput.length).coerceAtMost(8)
                for (i in 0 until displaySlots) {
                    val filled = i < pinInput.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(
                                if (filled) FinoraTheme.colors.secondary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .border(
                                1.dp,
                                if (filled) FinoraTheme.colors.secondary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                CircleShape
                            )
                    )
                }
            }

            if (!hasPinConfigured) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "PIN tidak ditemukan di Keystore perangkat. Gunakan biometrik atau pulihkan kunci dengan mengatur PIN baru.",
                    style = MaterialTheme.typography.labelMedium,
                    color = FinoraTheme.colors.warning,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("pin_mismatch_notice")
                )
            }

            if (lockoutRemainingSec > 0) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Terlalu banyak percobaan salah. Tunggu $lockoutRemainingSec detik.",
                    style = MaterialTheme.typography.labelMedium,
                    color = FinoraTheme.colors.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("pin_error_text")
                )
            } else if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = FinoraTheme.colors.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("pin_error_text")
                )
            }

            Spacer(Modifier.height(24.dp))

            val keypadRows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
            Column(
                modifier = Modifier.widthIn(max = 300.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                keypadRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { digit ->
                            OutlinedButton(
                                onClick = {
                                    if (!isVerifying && pinInput.length < 8 && lockoutRemainingSec == 0) {
                                        pinInput += digit
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 52.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(digit, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { if (!isVerifying) pinInput = "" },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Bersih", fontSize = 13.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            if (!isVerifying && pinInput.length < 8 && lockoutRemainingSec == 0) {
                                pinInput += "0"
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("0", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            if (!isVerifying && pinInput.isNotEmpty()) {
                                pinInput = pinInput.dropLast(1)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Hapus digit")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = { onSubmitPin(pinInput) },
                enabled = hasPinConfigured && !isVerifying && pinInput.length in 4..8 && lockoutRemainingSec == 0,
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("pin_submit_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FinoraTheme.colors.primary,
                    contentColor = FinoraTheme.colors.onPrimary
                )
            ) {
                Text(if (isVerifying) "Memverifikasi..." else "Buka Kunci", fontWeight = FontWeight.SemiBold)
            }

            if (biometricEnabled && biometricAvailable) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onRequestBiometric,
                    enabled = !isVerifying,
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("pin_biometric_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Gunakan Biometrik")
                }
            }

            if (!hasPinConfigured) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        recoveryPinDraft = ""
                        recoveryPinConfirm = ""
                        recoveryAcknowledged = false
                        recoveryError = null
                        recoveryBusy = false
                        showRecoveryDialog = true
                    },
                    enabled = !isVerifying && !recoveryBusy,
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("pin_recovery_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Pulihkan Kunci & Atur PIN Baru")
                }
            }
        }
    }

    if (showRecoveryDialog) {
        AlertDialog(
            onDismissRequest = { if (!recoveryBusy) showRecoveryDialog = false },
            title = { Text("Pemulihan Kunci Keystore") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Data keuangan di Room dan cadangan terenkripsi tetap dipertahankan. Tetapkan PIN baru (4–8 digit) untuk memulihkan akses secara aman.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = recoveryAcknowledged,
                            enabled = !recoveryBusy,
                            onCheckedChange = { recoveryAcknowledged = it },
                            modifier = Modifier.testTag("pin_recovery_confirm_checkbox")
                        )
                        Text(
                            "Saya mengerti Keystore lokal hilang dan ingin menetapkan PIN baru.",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    OutlinedTextField(
                        value = recoveryPinDraft,
                        enabled = !recoveryBusy,
                        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) recoveryPinDraft = it },
                        label = { Text("PIN Baru (4–8 digit)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("pin_recovery_input")
                    )
                    OutlinedTextField(
                        value = recoveryPinConfirm,
                        enabled = !recoveryBusy,
                        onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) recoveryPinConfirm = it },
                        label = { Text("Ulangi PIN Baru") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.testTag("pin_recovery_confirm_input")
                    )
                    if (!recoveryError.isNullOrBlank()) {
                        Text(
                            text = recoveryError!!,
                            color = FinoraTheme.colors.error,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.testTag("pin_recovery_error")
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !recoveryBusy,
                    onClick = {
                        if (recoveryBusy) return@Button
                        when {
                            !recoveryAcknowledged -> recoveryError = "Centang konfirmasi pemulihan terlebih dahulu."
                            recoveryPinDraft.length !in 4..8 -> recoveryError = "PIN baru harus 4–8 digit angka."
                            recoveryPinDraft != recoveryPinConfirm -> recoveryError = "Konfirmasi PIN tidak cocok."
                            else -> {
                                recoveryError = null
                                recoveryBusy = true
                                val handled = AtomicBoolean(false)
                                onRecoverKeystoreWithNewPin(recoveryPinDraft) { res ->
                                    if (!handled.compareAndSet(false, true)) return@onRecoverKeystoreWithNewPin
                                    recoveryBusy = false
                                    if (res.isSuccess) {
                                        showRecoveryDialog = false
                                    } else {
                                        recoveryError = res.exceptionOrNull()?.message ?: "Gagal memulihkan PIN."
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("pin_recovery_submit_button")
                ) {
                    if (recoveryBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(16.dp)
                                .testTag("pin_recovery_progress"),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Menyimpan...")
                    } else {
                        Text("Simpan PIN Baru")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !recoveryBusy,
                    onClick = { showRecoveryDialog = false }
                ) {
                    Text("Batal")
                }
            }
        )
    }
}
