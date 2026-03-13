package com.momento.fonpay.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.momento.eventorder.model.EventOrderRepository;
import com.momento.eventorder.model.EventOrderVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

@Service
public class FonPayService {

    @Value("${fonpay.linepay.key}")
    private String linePayKey;

    @Value("${fonpay.linepay.secret}")
    private String linePaySecret;

    @Value("${fonpay.newebpay.key}")
    private String newebPayKey;

    @Value("${fonpay.newebpay.secret}")
    private String newebPaySecret;

    @Value("${fonpay.merchant.code}")
    private String merchantCode;

    @Value("${fonpay.api.host}")
    private String apiHost;

    @Autowired
    private EventOrderRepository eventOrderRepo;

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 建立 FonPay 交易，回傳 FonPay 的付款頁面 URL
     */
    public String initiatePayment(Integer eventOrderId, Integer amount, String itemName,
            String callbackUrl, String redirectUrl) throws Exception {

        // 步驟 1：產生 X-Time 與 X-Hash
        String xTime = generateXTime();
        String xHash = generateXHash(xTime);

        // 步驟 2：設定 Header
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        // 規格書 5.3.1
        headers.set("key", linePayKey);
        headers.set("secret", linePaySecret);
        headers.set("merchantCode", merchantCode);
        headers.set("User-Agent", "MOMENTO_SYSTEM"); // 規格書要求超過 10 字元
        headers.set("X-time", xTime);
        headers.set("X-hash", xHash);
        headers.set("X-ignore", "true");

        // 步驟 3：設定 Body
        Map<String, Object> request = new HashMap<>();
        request.put("paymentNo", "MOM" + eventOrderId); // 唯一訂單號
        request.put("totalPrice", amount);
        request.put("paymentDueDate", LocalDateTime.now().plusHours(1)
                .format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
        request.put("itemName", itemName);
        request.put("callbackUrl", callbackUrl);
        request.put("redirectUrl", redirectUrl);

        Map<String, Object> basic = new HashMap<>();
        basic.put("appVersion", "0.9");
        basic.put("appName", "SYSTEM-API-MOMENTO");
        basic.put("lang", "zh_TW");
        basic.put("latitude", 24.777678);
        basic.put("longitude", 121.043175);
        basic.put("os", "WEB");
        basic.put("deviceId", "MOMENTO_SERVER");

        Map<String, Object> body = new HashMap<>();
        body.put("request", request);
        body.put("basic", basic);

        // 步驟 4：發送 Request
        String url = apiHost + "/api/payment/paymentCreateOrder";
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);
        ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);

        // 步驟 5：解析回傳
        JsonNode root = objectMapper.readTree(response.getBody());
        if (root.path("response").path("errorCode").asInt() == 0) {
            JsonNode resultNode = root.path("result");

            // 依規格書，paymentUrl 和 paymentTransactionId 直接在 result 裡面
            String paymentUrl = resultNode.path("payment").path("paymentUrl").asText();
            String paymentTransactionId = resultNode.path("payment").path("paymentTransactionId").asText();


            // 記錄交易序號，這在未來做「主動查詢」或「退款」時非常重要
            EventOrderVO order = eventOrderRepo.findById(eventOrderId)
                    .orElseThrow(() -> new RuntimeException("找不到訂單：" + eventOrderId));
            order.setFonpayOrderNo(paymentTransactionId);
            eventOrderRepo.save(order);

            return paymentUrl;

        } else {
            throw new RuntimeException("FonPay 建立交易失敗：" + root.path("response").path("msg").asText());
        }
    }

    /**
     * 建立 FonPay 交易（藍新 NewebPay），回傳 FonPay 的付款頁面 URL
     */
    public String initiateNewebPayPayment(Integer eventOrderId, Integer amount, String itemName,
            String callbackUrl, String redirectUrl) throws Exception {

        String xTime = generateXTime();
        // 藍新使用 newebPayKey 計算 Hash
        String combined = newebPayKey + "|" + merchantCode + "|" + xTime;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(combined.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hexString = new StringBuilder();
        for (byte b : hash) {
            String hex = Integer.toHexString(0xff & b);
            if (hex.length() == 1) hexString.append('0');
            hexString.append(hex);
        }
        String xHash = hexString.toString();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("key", newebPayKey);
        headers.set("secret", newebPaySecret);
        headers.set("merchantCode", merchantCode);
        headers.set("User-Agent", "MOMENTO_SYSTEM");
        headers.set("X-time", xTime);
        headers.set("X-hash", xHash);
        headers.set("X-ignore", "true");

        Map<String, Object> request = new HashMap<>();
        request.put("paymentNo", "MOMENTO_NWP_" + eventOrderId);
        request.put("totalPrice", amount);
        request.put("paymentDueDate", LocalDateTime.now().plusHours(1)
                .format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
        request.put("itemName", itemName);
        request.put("callbackUrl", callbackUrl);
        request.put("redirectUrl", redirectUrl);

        Map<String, Object> basic = new HashMap<>();
        basic.put("appVersion", "0.9");
        basic.put("appName", "SYSTEM-API-MOMENTO");
        basic.put("lang", "zh_TW");
        basic.put("latitude", 24.777678);
        basic.put("longitude", 121.043175);
        basic.put("os", "WEB");
        basic.put("deviceId", "MOMENTO_SERVER");

        Map<String, Object> body = new HashMap<>();
        body.put("request", request);
        body.put("basic", basic);

        String url = apiHost + "/api/payment/paymentCreateOrder";
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);
        ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);

        JsonNode root = objectMapper.readTree(response.getBody());
        if (root.path("response").path("errorCode").asInt() == 0) {
            JsonNode resultNode = root.path("result");
            String paymentUrl = resultNode.path("paymentUrl").asText();
            String paymentTransactionId = resultNode.path("paymentTransactionId").asText();

            if (paymentUrl.isEmpty() && resultNode.has("payment")) {
                JsonNode payment = resultNode.path("payment");
                paymentUrl = payment.path("paymentUrl").asText();
                paymentTransactionId = payment.path("paymentTransactionId").asText();
            }

            EventOrderVO order = eventOrderRepo.findById(eventOrderId)
                    .orElseThrow(() -> new RuntimeException("找不到訂單：" + eventOrderId));
            order.setFonpayOrderNo(paymentTransactionId);
            eventOrderRepo.save(order);

            return paymentUrl;
        } else {
            throw new RuntimeException("FonPay NewebPay 建立交易失敗：" + root.path("response").path("msg").asText());
        }
    }

    // 第一步：產生時間戳
    public String generateXTime() {
        return java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
    }

    // 第二步：把時間戳丟進去算 Hash
    public String generateXHash(String xTime) throws Exception {
        // 1. 組合待加密字串：金鑰|電商代號|X-Time
        String combined = linePayKey + "|" + merchantCode + "|" + xTime;
        // 2. 使用 SHA-256 產生 Hash
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(combined.getBytes(StandardCharsets.UTF_8));
        // 3. 轉成 16進制字串
        StringBuilder hexString = new StringBuilder();
        for (byte b : hash) {
            String hex = Integer.toHexString(0xff & b);
            if (hex.length() == 1) {
                hexString.append('0');
            }
            hexString.append(hex);
        }
        return hexString.toString();
    }
}
