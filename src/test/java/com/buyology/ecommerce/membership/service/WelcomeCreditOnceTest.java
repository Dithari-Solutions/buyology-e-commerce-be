package com.buyology.ecommerce.membership.service;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.membership.domain.Wallet;
import com.buyology.ecommerce.membership.repository.B2bCountryRepository;
import com.buyology.ecommerce.membership.repository.WalletRepository;
import com.buyology.ecommerce.membership.repository.WalletTransactionRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Approving a B2B application again no longer adds another AED 5,000 of credit (FIX-51). */
class WelcomeCreditOnceTest {

    private final WalletRepository wallets = mock(WalletRepository.class);
    private final WalletTransactionRepository transactions = mock(WalletTransactionRepository.class);
    private final WalletService service = new WalletService(wallets, transactions, mock(CurrencyExchangeService.class),
            mock(B2bCountryRepository.class), mock(UserProfilesRepository.class));

    @Test
    void aWalletThatAlreadyHasItsCreditGetsNoSecondOne() {
        UUID user = UUID.randomUUID();
        Wallet wallet = new Wallet();
        wallet.setUserId(user);
        wallet.setCurrency("AED");
        wallet.setCreditLimit(new BigDecimal("5000.00"));
        when(wallets.findByUserIdForUpdate(user)).thenReturn(Optional.of(wallet));

        service.addInitialCredit(user, "admin", "AED", "AE");

        verify(wallets, never()).save(any());
        verifyNoInteractions(transactions);
    }
}
