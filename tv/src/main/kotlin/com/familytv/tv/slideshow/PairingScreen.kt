package com.familytv.tv.slideshow

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.familytv.shared.PairingLink
import com.familytv.tv.BuildConfig
import com.familytv.tv.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.floor
import kotlin.math.roundToInt

/** Shown until the admin pairs the TV: the QR to scan with the phone app, and how. */
@Composable
fun PairingScreen(link: PairingLink, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(72.dp)) {
            Column(Modifier.width(520.dp)) {
                Text(stringResource(R.string.pairing_title), style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(32.dp))
                Text(stringResource(R.string.pairing_steps), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(24.dp))
                Text(
                    stringResource(R.string.pairing_why),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.8f),
                )
                Spacer(Modifier.height(48.dp))
                Text(
                    stringResource(R.string.pairing_skip),
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White.copy(alpha = 0.6f),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.pairing_refresh, PairingLink.CODE_REFRESH_MINUTES) +
                        "  ·  " + stringResource(R.string.version_label, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.5f),
                )
            }
            QrCode(link.toString(), Modifier.size(340.dp))
        }
    }
}

/** Black modules on white, with a white margin so phones find it easily. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { qrMatrix(text) }
    Box(
        modifier
            .background(Color.White, RoundedCornerShape(16.dp))
            .padding(24.dp),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Whole pixels per module: fractional sizes leave thin grey seams between modules.
            val module = floor(size.minDimension / matrix.width)
            val start = ((size.minDimension - module * matrix.width) / 2f).roundToInt().toFloat()
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    if (matrix[x, y]) {
                        drawRect(
                            Color.Black,
                            Offset(start + x * module, start + y * module),
                            Size(module, module),
                        )
                    }
                }
            }
        }
    }
}

private fun qrMatrix(text: String): BitMatrix = QRCodeWriter().encode(
    text,
    BarcodeFormat.QR_CODE,
    0,
    0,
    mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
)
