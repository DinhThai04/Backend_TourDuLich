package com.example.payment_service.service;

import com.example.payment_service.config.VnPayConfig;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderVnPaySignatureTest {

    private static final VnPayConfig CONFIG = new VnPayConfig(
            "TEST_VNPAY_HASH_SECRET_1234567890",
            "TESTTMN1",
            "http://localhost:5173/payment/vnpay/callback",
            "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html");

    @Test
    void vnpay210ExcludesSecureHashTypeFromSignedQuery() {
        Map<String, String> signedFields = new HashMap<>();
        signedFields.put("vnp_Amount", "205000000");
        signedFields.put("vnp_OrderInfo", "Thanh toán tour Đà Lạt #6");
        signedFields.put("vnp_ResponseCode", "00");
        signedFields.put("vnp_TmnCode", CONFIG.tmnCode());
        signedFields.put("vnp_TransactionStatus", "00");
        signedFields.put("vnp_TxnRef", "2775ead73cd44175a5c453b6af3a2cb5");

        String signature = VnPayConfig.hmacSHA512(CONFIG.secretKey(), VnPaySignature.canonicalQuery(signedFields));

        Map<String, String> callback = new HashMap<>(signedFields);
        callback.put("vnp_SecureHashType", "HMACSHA512");
        callback.put("vnp_SecureHash", signature);

        assertThatCode(() -> VnPaySignature.verify(CONFIG, callback)).doesNotThrowAnyException();

        // Tampering with amount must fail with RspCode 97
        callback.put("vnp_Amount", "100");
        assertThatThrownBy(() -> VnPaySignature.verify(CONFIG, callback))
                .isInstanceOf(VnPayRejection.class)
                .hasMessageContaining("Chữ ký VNPay không hợp lệ");
    }
}
