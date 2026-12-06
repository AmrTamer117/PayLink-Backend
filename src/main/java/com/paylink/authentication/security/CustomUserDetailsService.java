package com.paylink.authentication.security;

import com.paylink.wallet.repository.AccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CustomUserDetailsService implements UserDetailsService {

    private final AccountRepository accountRepository;

    @Override
    public UserDetails loadUserByUsername(String phoneNumber) throws UsernameNotFoundException {
        return accountRepository.findByPhoneNumber(phoneNumber)
                .map(CustomUserDetails::new)
                .orElseThrow(() -> new UsernameNotFoundException("No account with phone number " + phoneNumber));
    }
}
