package com.paylink.payment.service;

import com.paylink.biller.repository.BillerRepository;
import com.paylink.biller.repository.BillerServiceRepository;
import com.paylink.biller.service.CatalogService;
import com.paylink.common.event.DomainEventPublisher;
import com.paylink.common.model.BillerResult;
import com.paylink.common.service.ConfigurationService;
import com.paylink.fee.service.FeeService;
import com.paylink.integration.service.BillerGatewayService;
import com.paylink.payment.dto.BillInquiryResponse;
import com.paylink.payment.dto.CreateInquiryRequest;
import com.paylink.payment.dto.CreatePaymentRequest;
import com.paylink.payment.dto.PagedPaymentResponse;
import com.paylink.payment.dto.PaymentResponse;
import com.paylink.payment.dto.SupportPaymentDetailResponse;
import com.paylink.payment.repository.BillInquiryRepository;
import com.paylink.payment.repository.IdempotencyRecordRepository;
import com.paylink.payment.repository.PaymentRepository;
import com.paylink.payment.repository.PaymentTransitionRepository;
import com.paylink.wallet.service.WalletService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

@Service
public class PaymentService {

    private final BillInquiryRepository billInquiryRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentTransitionRepository paymentTransitionRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;
    private final PaymentTransitionService paymentTransitionService;
    private final CatalogService catalogService;
    private final BillerRepository billerRepository;
    private final BillerServiceRepository billerServiceRepository;
    private final FeeService feeService;
    private final WalletService walletService;
    private final BillerGatewayService billerGatewayService;
    private final ConfigurationService configurationService;
    private final DomainEventPublisher domainEventPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    @Autowired
    public PaymentService(
            BillInquiryRepository billInquiryRepository,
            PaymentRepository paymentRepository,
            PaymentTransitionRepository paymentTransitionRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            PaymentTransitionService paymentTransitionService,
            CatalogService catalogService,
            BillerRepository billerRepository,
            BillerServiceRepository billerServiceRepository,
            FeeService feeService,
            WalletService walletService,
            BillerGatewayService billerGatewayService,
            ConfigurationService configurationService,
            DomainEventPublisher domainEventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider
    ) {
        this(
                billInquiryRepository,
                paymentRepository,
                paymentTransitionRepository,
                idempotencyRecordRepository,
                paymentTransitionService,
                catalogService,
                billerRepository,
                billerServiceRepository,
                feeService,
                walletService,
                billerGatewayService,
                configurationService,
                domainEventPublisher,
                objectMapper,
                clock,
                transactionManagerProvider != null ? transactionManagerProvider.getIfAvailable() : null
        );
    }

    public PaymentService(
            BillInquiryRepository billInquiryRepository,
            PaymentRepository paymentRepository,
            PaymentTransitionRepository paymentTransitionRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            PaymentTransitionService paymentTransitionService,
            CatalogService catalogService,
            BillerRepository billerRepository,
            BillerServiceRepository billerServiceRepository,
            FeeService feeService,
            WalletService walletService,
            BillerGatewayService billerGatewayService,
            ConfigurationService configurationService,
            DomainEventPublisher domainEventPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.billInquiryRepository = billInquiryRepository;
        this.paymentRepository = paymentRepository;
        this.paymentTransitionRepository = paymentTransitionRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.paymentTransitionService = paymentTransitionService;
        this.catalogService = catalogService;
        this.billerRepository = billerRepository;
        this.billerServiceRepository = billerServiceRepository;
        this.feeService = feeService;
        this.walletService = walletService;
        this.billerGatewayService = billerGatewayService;
        this.configurationService = configurationService;
        this.domainEventPublisher = domainEventPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.transactionManager = transactionManager;
    }

    public BillInquiryResponse createInquiry(Long customerId, CreateInquiryRequest request) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public BillInquiryResponse getInquiry(Long customerId, Long inquiryId) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public PaymentResponse pay(Long customerId, String idempotencyKey, CreatePaymentRequest request) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public PagedPaymentResponse getCustomerPayments(Long customerId, int page, int size) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public SupportPaymentDetailResponse getSupportPaymentDetails(String reference) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public PaymentResponse resolveFromCallbackOrRecon(
            String paymentRef,
            BillerResult result,
            String reason
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public PaymentResponse resolveFromCallbackOrRecon(
            String paymentRef,
            BillerResult result,
            String reason,
            String billerReference,
            String sanitizedRawResponse
    ) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public List<PaymentResponse> findPaymentsForDate(Long billerId, LocalDate date) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
