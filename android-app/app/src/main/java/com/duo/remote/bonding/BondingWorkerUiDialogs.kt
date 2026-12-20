package com.duo.remote.bonding

import android.app.AlertDialog
import android.content.Context

/**
 * UI helpers for Android Bonding Worker:
 * 1. First-time 4G/5G carrier data fee warning dialog.
 * 2. Cellular Data Cap selector (500 MB / 1 GB / 2 GB / 5 GB / Unlimited).
 * 3. Self-Test model-specific diagnostic alert.
 */
object BondingWorkerUiDialogs {

    fun showCellularCostWarningIfNeeded(
        context: Context,
        capStore: CellularDataCapStore,
        onAccepted: () -> Unit,
        onDeclined: (() -> Unit)? = null
    ) {
        if (capStore.carrierCostWarningAccepted) {
            onAccepted()
            return
        }
        val capLabel = if (capStore.capMb > 0) "${capStore.capMb} MB" else "Không giới hạn"
        AlertDialog.Builder(context)
            .setTitle("Cảnh báo cước dữ liệu 4G/5G")
            .setMessage(
                "Chế độ Worker Gộp mạng sẽ sử dụng dữ liệu di động 4G/5G của thiết bị này để tăng tốc độ cho máy Host.\n\n" +
                    "• Có thể phát sinh cước data di động theo gói cước nhà mạng của bạn.\n" +
                    "• Giới hạn dung lượng hiện tại: $capLabel (tự dừng khi chạm trần).\n" +
                    "• Bảo vệ nhiệt độ sẽ tự hạ trần đóng góp xuống 50–60% nếu máy nóng."
            )
            .setPositiveButton("Tôi hiểu, bật Worker") { _, _ ->
                capStore.carrierCostWarningAccepted = true
                onAccepted()
            }
            .setNegativeButton("Hủy") { _, _ ->
                onDeclined?.invoke()
            }
            .show()
    }

    fun showCellularDataCapDialog(
        context: Context,
        capStore: CellularDataCapStore,
        onUpdated: (Long) -> Unit
    ) {
        val options = arrayOf("500 MB", "1 GB (Mặc định)", "2 GB", "5 GB", "10 GB", "Không giới hạn")
        val valuesMb = longArrayOf(500L, 1024L, 2048L, 5120L, 10240L, 0L)
        val currentIdx = valuesMb.indexOfFirst { it == capStore.capMb }.let { if (it >= 0) it else 1 }

        AlertDialog.Builder(context)
            .setTitle("Giới hạn dung lượng 4G/5G (Cellular Data Cap)")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                val chosen = valuesMb[which]
                capStore.capMb = chosen
                onUpdated(chosen)
                dialog.dismiss()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    fun showSelfTestResultDialog(context: Context, result: DualNicSelfTestResult) {
        val title = if (result.ok) {
            "Self-Test Wi-Fi + 4G/5G: ĐẠT (${result.model})"
        } else {
            "Self-Test Wi-Fi + 4G/5G: KHÔNG ĐẠT (${result.model})"
        }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage("${result.reason}\n\nVai trò đề xuất: ${result.suggestedRole}")
            .setPositiveButton("Đóng", null)
            .show()
    }
}
