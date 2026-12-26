package dev.phonemcp.link

/**
 * Recognises buttons that send, pay, buy or delete, by their label. A safety net, not a guarantee: a button without
 * a label, in a language not listed here, or drawn by a game isn't recognised.
 */
object RiskyButton {
    /** Longer texts are content, such as a message that happens to say "send". */
    private const val MAX = 40

    /** Whole words. */
    private val words = setOf(
        "send", "post", "publish", "tweet", "submit", "buy", "purchase", "pay", "order", "checkout", "subscribe", "donate", "tip", "bid", "transfer",
        "withdraw", "confirm", "delete", "remove", "erase", "uninstall", "discard", "unfriend", "deactivate",
        // Spanish, Portuguese, French, German, Italian
        "enviar", "publicar", "comprar", "pagar", "pedir", "transferir", "confirmar", "eliminar", "borrar", "excluir", "apagar",
        "envoyer", "publier", "acheter", "payer", "commander", "confirmer", "supprimer", "effacer",
        "senden", "posten", "kaufen", "bezahlen", "bestellen", "bestätigen", "löschen", "entfernen", "überweisen",
        "invia", "pubblica", "acquista", "compra", "paga", "ordina", "conferma", "elimina",
        // Indonesian, Vietnamese, Russian
        "kirim", "beli", "bayar", "pesan", "konfirmasi", "hapus", "gửi", "mua", "xóa", "xoá",
        "отправить", "опубликовать", "купить", "оплатить", "заказать", "подтвердить", "удалить",
    )

    private val phrases = listOf("check out", "place order", "đăng bài", "thanh toán", "xác nhận", "chuyển tiền")

    /** Languages written without spaces between words (Lao, Thai, Chinese, Japanese, Korean endings). */
    private val pieces = listOf(
        "ສົ່ງ", "ຊື້", "ຈ່າຍ", "ຊຳລະ", "ໂອນ", "ຢືນຢັນ", "ລຶບ", "ລົບ",
        "ส่ง", "ซื้อ", "จ่าย", "ชำระ", "โอน", "ยืนยัน", "ลบ",
        "发送", "發送", "传送", "傳送", "购买", "購買", "支付", "付款", "下单", "转账", "确认", "確認", "删除", "刪除", "发布",
        "送信", "購入", "支払", "注文", "削除", "投稿", "보내기", "전송", "구매", "결제", "주문", "확인", "삭제",
    )

    /** [label] as the UI tree gives it: text, description or id, joined with " | ". Returns the part that looks risky. */
    fun find(label: String): String? = label.split(" | ").map { it.trim() }.firstOrNull { part ->
        if (part.isEmpty() || part.length > MAX) return@firstOrNull false
        // Ids such as send_button and btnSend.
        val plain = part.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").replace('_', ' ').lowercase()
        plain.split(Regex("[^\\p{L}\\p{M}]+")).any { it in words } || phrases.any { it in plain } || pieces.any { it in plain }
    }
}
