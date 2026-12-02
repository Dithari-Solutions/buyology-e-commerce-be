package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.infrastructure.filter.WebhookBodyLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A cap below a real callback would refuse a real payment, so its size is argued here.
 *
 * <p>The only stored Paymob payload in this repo is the trimmed sample in
 * {@link PaymobHmacValidatorTest}. {@link #FULL_CALLBACK} adds everything the code reads and
 * everything Paymob's transaction object is known to carry: the order with its shipping block, the
 * gateway's {@code data} and the payment key claims with billing data. It stays one line item,
 * because every intention here sends exactly one, so the size does not grow with the basket.
 */
class WebhookBodyCapTest {

    private static final int DEFAULT_CAP = 65_536;

    private static final String FULL_CALLBACK = """
            {"type":"TRANSACTION","hmac":"%s","issuer_bank":null,"transaction_processed_callback_responses":"",
             "obj":{"id":364384894,"pending":false,"amount_cents":123000,"success":true,"is_auth":false,
              "is_capture":false,"is_standalone_payment":true,"is_voided":false,"is_refunded":false,
              "is_3d_secure":true,"integration_id":5133859,"profile_id":1000843,"has_parent_transaction":false,
              "order":{"id":411153756,"created_at":"2026-11-03T10:47:18.435660","delivery_needed":false,
               "merchant":{"id":1000843,"created_at":"2025-01-01T00:00:00.000000","phones":["+971500000000"],
                "company_emails":["accounts@example.com"],"company_name":"Example Trading LLC","state":"Dubai",
                "country":"ARE","city":"Dubai","postal_code":"00000","street":"Sheikh Zayed Road"},
               "collector":null,"amount_cents":123000,
               "shipping_data":{"id":1,"first_name":"Firstname","last_name":"A rather long family name here",
                "street":"Apartment 1204, Tower 3, A Long Residential Community Name, Near The Metro Station",
                "building":"Tower 3","floor":"12","apartment":"1204","city":"Dubai","state":"Dubai",
                "country":"AE","email":"shopper.with.a.long.address@example.com","phone_number":"+971500000000",
                "postal_code":"00000","extra_description":"","shipping_method":"UNK","order_id":411153756,"order":411153756},
               "currency":"AED","is_payment_locked":false,"is_return":false,"is_cancel":false,"is_returned":false,
               "is_canceled":false,"merchant_order_id":"0a0b0c0d-0000-4000-8000-000000000001",
               "wallet_notification":null,"paid_amount_cents":123000,"notify_user_with_email":false,
               "items":[{"name":"Order 0a0b0c0d-0000-4000-8000-000000000001","description":"Payment for order",
                "amount_cents":123000,"quantity":1}],
               "order_url":"https://uae.paymob.com/standalone/?ref=i_LRR2xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx",
               "commission_fees":0,"delivery_fees_cents":0,"delivery_vat_cents":0,"payment_method":"tbc",
               "merchant_staff_tag":null,"api_source":"OTHER","data":{},"payment_status":"PAID"},
              "created_at":"2026-11-03T10:47:27.721414","transaction_processed_callback_responses":[],
              "currency":"AED","source_data":{"pan":"2346","type":"card","tenure":null,"sub_type":"MasterCard"},
              "api_source":"IFRAME","terminal_id":null,"merchant_commission":0,"accept_fees":0,"installment":null,
              "discount_details":[],"is_void":false,"is_refund":false,
              "data":{"gateway_integration_pk":5133859,"klass":"MigsPayment","created_at":"2026-11-03T06:47:27.000000",
               "amount":123000,"currency":"AED","migs_order":{"acceptPartialAmount":false,"amount":1230,
               "authenticationStatus":"AUTHENTICATION_SUCCESSFUL","chargeback":{"amount":0,"currency":"AED"},
               "creationTime":"2026-11-03T06:47:27.000Z","currency":"AED","id":"0a0b0c0d-0000-4000-8000-000000000001",
               "lastUpdatedTime":"2026-11-03T06:47:27.000Z","merchantAmount":1230,"merchantCategoryCode":"5732",
               "merchantCurrency":"AED","status":"CAPTURED","totalAuthorizedAmount":1230,"totalCapturedAmount":1230,
               "totalRefundedAmount":0},"merchant":"TESTMERCHANT00001","migs_result":"SUCCESS",
               "migs_transaction":{"acquirer":{"batch":20261103,"date":"1103","id":"ACQUIRER_ID","merchantId":"00000000",
               "settlementDate":"2026-11-03","timeZone":"+0400","transactionId":"123456789012345"},"amount":1230,
               "authenticationStatus":"AUTHENTICATION_SUCCESSFUL","authorizationCode":"123456","currency":"AED",
               "id":"364384894","receipt":"123456789012","source":"INTERNET","stan":"123456","terminal":"00000000",
               "type":"PAYMENT"},"txn_response_code":"APPROVED","acq_response_code":"00","message":"Approved",
               "merchant_txn_ref":"364384894","order_info":"0a0b0c0d-0000-4000-8000-000000000001",
               "receipt_no":"123456789012","transaction_no":"123456789012","batch_no":20261103,"authorize_id":"123456",
               "card_type":"MASTERCARD","card_num":"512345xxxxxx2346","secure_hash":"","avs_result_code":"",
               "avs_acq_response_code":"00","captured_amount":1230,"authorised_amount":1230,"refunded_amount":0,"acs_eci":"02"},
              "is_hidden":false,
              "payment_key_claims":{"extra":{"platform":"buyology","merchant_order_id":"0a0b0c0d-0000-4000-8000-000000000001",
               "redirection_url":"https://buyology.online/en/payment/callback?orderId=0a0b0c0d-0000-4000-8000-000000000001&app=mobile&scheme=buyology",
               "creation_extras":{"platform":"buyology","merchant_order_id":"0a0b0c0d-0000-4000-8000-000000000001"}},
               "user_id":1854248,"currency":"AED","order_id":411153756,"amount_cents":123000,
               "billing_data":{"apartment":"1204","street":"Apartment 1204, Tower 3, A Long Residential Community Name",
               "building":"Tower 3","city":"Dubai","country":"AE","floor":"12","state":"Dubai","first_name":"Firstname",
               "last_name":"A rather long family name here","email":"shopper.with.a.long.address@example.com",
               "phone_number":"+971500000000","postal_code":"00000","extra_description":"NA"},
               "redirect_url":"https://buyology.online/en/payment/callback?orderId=0a0b0c0d-0000-4000-8000-000000000001",
               "integration_id":5133859,"lock_order_when_paid":false,"next_payment_intention":"pi_live_xxxxxxxxxxxxxxxxxxxxxxxx",
               "single_payment_attempt":false},
              "error_occured":false,"is_live":true,"other_endpoint_reference":null,"refunded_amount_cents":0,
              "source_id":-1,"is_captured":false,"captured_amount":0,"merchant_staff_tag":null,
              "updated_at":"2026-11-03T10:47:27.721414","is_settled":false,"bill_balanced":false,"is_bill":false,
              "owner":1854248,"parent_transaction":null}}
            """.formatted("0".repeat(128));

    private static int size(String payload) {
        return payload.getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    void theCapLeavesARealMarginOverAFullCallback() {
        assertTrue(size(PaymobHmacValidatorTest.SAMPLE_PAYLOAD) < 1_000, "the sample is a trimmed callback");
        assertTrue(size(FULL_CALLBACK) < 8_192, "a full one is a few kilobytes: " + size(FULL_CALLBACK));
        assertTrue(DEFAULT_CAP >= 8 * size(FULL_CALLBACK),
                "at least 8x, so a longer address or a new Paymob field never costs a payment");
    }

    @Test
    void aFullCallbackPassesTheDefaultCap() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/payments/webhook");
        request.setContent(FULL_CALLBACK.getBytes(StandardCharsets.UTF_8));
        request.setContentType("application/json");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new WebhookBodyLimitFilter(DEFAULT_CAP).doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest());
    }
}
