package com.moneyup.backend.service;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import org.jspecify.annotations.NonNull;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Collections;

@Service
public class MoneyUpUserDetailsService implements UserDetailsService {
    private final UserRepository userRepository;

    public MoneyUpUserDetailsService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public @NonNull UserDetails loadUserByUsername(@NonNull String username) throws UsernameNotFoundException {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("User not found with username: " + username));
        return new org.springframework.security.core.userdetails.User(
                user.getId().toString(), // the principal: stays the same through a rename
                user.getPasswordHash(),
                Collections.emptyList()
                );
    }
}
