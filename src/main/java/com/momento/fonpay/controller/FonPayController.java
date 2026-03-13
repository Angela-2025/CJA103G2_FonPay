package com.momento.fonpay.controller;

import com.momento.eventorder.model.EventOrderItemRepository;
import com.momento.eventorder.model.EventOrderItemVO;
import com.momento.eventorder.model.EventOrderRepository;
import com.momento.eventorder.model.EventOrderVO;
import com.momento.fonpay.service.FonPayService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.view.RedirectView;

import java.util.Map;
import java.util.UUID;

@Controller
@RequestMapping("/fonpay")
public class FonPayController {

    @Autowired
    private FonPayService fonPayService;

    @Autowired
    private EventOrderRepository eventOrderRepo;

    @Autowired
    private EventOrderItemRepository eventOrderItemRepo;

    @Value("${server.port:8080}")
    private String serverPort;

    @Value("${fonpay.callback.url}")
    private String callbackUrl;

    @Value("${fonpay.redirect.url}")
    private String redirectUrl;

    /**
     * 發起支付請求：前端建立好訂單後導向此處
     * >>核心功能---用戶付款導向 (將用戶從本站導向第三方支付網關)
     */

    @GetMapping("/pay")
    public RedirectView pay(@RequestParam Integer orderId) throws Exception {
        EventOrderVO order = eventOrderRepo.findById(orderId)
                .orElseThrow(() -> new RuntimeException("找不到訂單：" + orderId));

        // 呼叫 Service 向 FonPay 發起付款網址（LinePay）
        String paymentUrl = fonPayService.initiatePayment(
                order.getEventOrderId(),
                order.getPayable(),
                order.getEvent().getTitle(),
                callbackUrl,
                redirectUrl);
        return new RedirectView(paymentUrl);
    }

    /**
     * 發起藍新支付請求
     */
    @GetMapping("/pay-newebpay")
    public RedirectView payNewebPay(@RequestParam Integer orderId) throws Exception {
        EventOrderVO order = eventOrderRepo.findById(orderId)
                .orElseThrow(() -> new RuntimeException("找不到訂單：" + orderId));

        String paymentUrl = fonPayService.initiateNewebPayPayment(
                order.getEventOrderId(),
                order.getPayable(),
                order.getEvent().getTitle(),
                callbackUrl,
                redirectUrl);
        return new RedirectView(paymentUrl);
    }

    /**
     * FonPay 回撥 (Webhook Callback)：背景執行，處理金流狀態變更並核發 QR Code 憑證
     */
    @PostMapping("/callback")
    @ResponseBody
    public String callback(@RequestBody Map<String, String> params) {
        System.out.println("callback 收到：" + params); // 加 log查看

        String status = params.get("status");
        String paymentTransactionId = params.get("paymentTransactionId");

        // 格式：MOMENTO_XXX ,傳回格式為 [專題標章] + [訂單主鍵]

        if ("SUCCESS".equals(status)) {
            // 解析出原本的訂單 ID
            EventOrderVO order = eventOrderRepo.findByFonpayOrderNo(paymentTransactionId).orElse(null);

            if (order != null && order.getPayStatus() == 0) {
                // 1. 更新訂單：已付款
                order.setPayStatus(1);
                order.setFonpayOrderNo(params.get("paymentTransactionId"));

                // 2. QR Code生成：產生 UUID
                for (EventOrderItemVO item : order.getEventOrderItems()) {
                    item.setQrcode(UUID.randomUUID().toString());
                    item.setStatus(1); // 票券狀態改為已完成
                }

                eventOrderRepo.save(order);
                return "SUCCESS"; // 已接收通知,不需再傳
            }
        }
        return "FAILURE";
    }

    /**
     * 消費者付款完成之後的導向頁面
     */
    @GetMapping("/redirect")
    public String redirect(@RequestParam String status) {
        // 用戶重定向 (Client-side Redirect)：不涉及業務邏輯，僅提供視覺狀態反饋
        if ("SUCCESS".equals(status)) {
            return "redirect:/member/dashboard/panel-tickets";
        } else {
            return "redirect:/member/dashboard/panel-tickets?error=true";
        }
    }
}
