package com.opsdeck.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opsdeck.app.model.QrMatrixEncoder

@Composable
fun QrCodeCanvas(
    data: String,
    modifier: Modifier = Modifier,
    size: Dp = 180.dp
) {
    // Real QR encoding (ZXing); the previous hash-derived pattern looked like a QR code but could not be scanned
    val grid = remember(data) { QrMatrixEncoder.encode(data) }

    Box(
        modifier = modifier
            .background(Color.White, shape = RoundedCornerShape(12.dp))
            // White padding doubles as the quiet zone scanners need around the code
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        if (grid == null) {
            Text(
                text = "QR code unavailable for this payload",
                color = Color.Black,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.size(size)
            )
        } else {
            Canvas(modifier = Modifier.size(size)) {
                val modules = grid.size
                val cellSize = this.size.width / modules
                for (r in 0 until modules) {
                    for (c in 0 until modules) {
                        if (grid[r][c]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(c * cellSize, r * cellSize),
                                // Slight overlap avoids hairline gaps between modules from sub-pixel rounding
                                size = Size(cellSize + 0.5f, cellSize + 0.5f)
                            )
                        }
                    }
                }
            }
        }
    }
}
