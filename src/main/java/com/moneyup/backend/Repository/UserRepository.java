package com.moneyup.backend.Repository;

import com.moneyup.backend.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    /** The session principal is the user id. Anything else (a session from before that) matches nobody. */
    default Optional<User> findByPrincipal(String principal) {
        try {
            return findById(UUID.fromString(principal));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    boolean existsByEmail(String email);
    boolean existsByUsername(String username);
}
