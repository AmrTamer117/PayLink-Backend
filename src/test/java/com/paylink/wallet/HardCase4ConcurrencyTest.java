package com.paylink.wallet;

import com.paylink.common.exception.InsufficientFundsException;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.wallet.dto.CardTopUpRequest;
import com.paylink.wallet.dto.TopUpResponse;
import com.paylink.wallet.dto.WalletBalanceDto;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
class HardCase4ConcurrencyTest {

    private static final int REPETITIONS = 100;
    private static final long ITERATION_TIMEOUT_SECONDS = 10L;
    private static final BigDecimal STARTING_AVAILABLE = new BigDecimal("400.00");
    private static final BigDecimal HOLD_AMOUNT = new BigDecimal("352.50");
    private static final BigDecimal EXPECTED_REMAINING_AVAILABLE = new BigDecimal("47.50");
    private static final BigDecimal EXPECTED_HELD = new BigDecimal("352.50");
    private static final String DEMO_CARD_NUMBER = "4111111111111111";

    @Autowired
    private WalletService walletService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void concurrentHoldFunds_OneHundredRepetitions_ExactlyOneSucceedsAndLedgerMatchesBalances() throws Exception {
        int runPrefix = ThreadLocalRandom.current().nextInt(100000, 900000);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            for (int rep = 0; rep < REPETITIONS; rep++) {
                String phone = String.format("015%06d%02d", runPrefix, rep);
                String email = "hc4_" + runPrefix + "_" + rep + "@paylink.test";

                Customer customer = walletService.createCustomerAccount(
                        "HardCase4 User " + rep,
                        phone,
                        email,
                        "$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC",
                        PreferredLanguage.EN
                );
                TopUpResponse funded = walletService.topUpByCard(
                        customer.getId(),
                        new CardTopUpRequest(STARTING_AVAILABLE, DEMO_CARD_NUMBER, false)
                );
                Long walletId = funded.walletId();

                assertThat(funded.availableBalance()).isEqualByComparingTo(STARTING_AVAILABLE);
                assertThat(funded.heldBalance()).isEqualByComparingTo(BigDecimal.ZERO);

                CountDownLatch readyLatch = new CountDownLatch(2);
                CountDownLatch startLatch = new CountDownLatch(1);

                Callable<Outcome> workerA = createHoldWorker(
                        walletId, customer.getId(), "Hard Case #4 rep " + rep + " worker A",
                        readyLatch, startLatch
                );
                Callable<Outcome> workerB = createHoldWorker(
                        walletId, customer.getId(), "Hard Case #4 rep " + rep + " worker B",
                        readyLatch, startLatch
                );

                Future<Outcome> futureA = executor.submit(workerA);
                Future<Outcome> futureB = executor.submit(workerB);

                assertThat(readyLatch.await(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                        .as("Repetition %d: both worker threads must reach the start gate", rep)
                        .isTrue();
                startLatch.countDown();

                Outcome outcomeA = futureA.get(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                Outcome outcomeB = futureB.get(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                List<Outcome> outcomes = List.of(outcomeA, outcomeB);
                List<Throwable> unexpectedErrors = new ArrayList<>();
                int successes = 0;
                int insufficientFundsCount = 0;

                for (Outcome outcome : outcomes) {
                    if (outcome.succeeded()) {
                        successes++;
                    } else if (outcome.error() instanceof InsufficientFundsException) {
                        insufficientFundsCount++;
                    } else {
                        unexpectedErrors.add(outcome.error());
                    }
                }

                assertThat(unexpectedErrors)
                        .as("Repetition %d: no unexpected exceptions allowed", rep)
                        .isEmpty();
                assertThat(successes)
                        .as("Repetition %d: exactly one concurrent holdFunds call must succeed", rep)
                        .isEqualTo(1);
                assertThat(insufficientFundsCount)
                        .as("Repetition %d: exactly one concurrent holdFunds call must throw InsufficientFundsException",
                                rep)
                        .isEqualTo(1);

                WalletBalanceDto balance = walletService.getBalance(walletId);
                assertThat(balance.availableBalance())
                        .as("Repetition %d: available balance must be 47.50", rep)
                        .isEqualByComparingTo(EXPECTED_REMAINING_AVAILABLE)
                        .isGreaterThanOrEqualTo(BigDecimal.ZERO);
                assertThat(balance.heldBalance())
                        .as("Repetition %d: held balance must be 352.50", rep)
                        .isEqualByComparingTo(EXPECTED_HELD)
                        .isGreaterThanOrEqualTo(BigDecimal.ZERO);

                BigDecimal ledgerAvailableSum = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                                + "WHERE wallet_id = ? AND balance_type = 'AVAILABLE'",
                        BigDecimal.class,
                        walletId
                );
                BigDecimal ledgerHeldSum = jdbcTemplate.queryForObject(
                        "SELECT COALESCE(SUM(amount), 0.00) FROM ledger_entry "
                                + "WHERE wallet_id = ? AND balance_type = 'HELD'",
                        BigDecimal.class,
                        walletId
                );

                assertThat(ledgerAvailableSum.subtract(balance.availableBalance()))
                        .as("Repetition %d: available ledger SUM must match WalletService balance by 0.00", rep)
                        .isEqualByComparingTo(BigDecimal.ZERO);
                assertThat(ledgerHeldSum.subtract(balance.heldBalance()))
                        .as("Repetition %d: held ledger SUM must match WalletService balance by 0.00", rep)
                        .isEqualByComparingTo(BigDecimal.ZERO);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private Callable<Outcome> createHoldWorker(
            Long walletId,
            Long userId,
            String reason,
            CountDownLatch readyLatch,
            CountDownLatch startLatch
    ) {
        return () -> {
            readyLatch.countDown();
            if (!startLatch.await(ITERATION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                return Outcome.failure(new IllegalStateException("Timed out waiting on startLatch"));
            }
            try {
                walletService.holdFunds(walletId, null, userId, HOLD_AMOUNT, reason);
                return Outcome.success();
            } catch (Throwable ex) {
                return Outcome.failure(ex);
            }
        };
    }

    private record Outcome(boolean succeeded, Throwable error) {

        static Outcome success() {
            return new Outcome(true, null);
        }

        static Outcome failure(Throwable error) {
            return new Outcome(false, error);
        }
    }
}
