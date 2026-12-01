package com.buscard.backend.security;

import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.repo.UserRepository;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates the three operator accounts in an empty database, before the web server accepts requests. */
@Component
public class UserSeeder implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(UserSeeder.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final Environment env;
    private final Clock clock;

    public UserSeeder(UserRepository users, PasswordEncoder passwordEncoder, Environment env, Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.env = env;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void afterSingletonsInstantiated() {
        if (users.count() > 0) {
            return;
        }
        seed("admin", Role.ADMIN, "BUSCARD_ADMIN_PASSWORD");
        seed("kiosk", Role.KIOSK, "BUSCARD_KIOSK_PASSWORD");
        seed("terminal", Role.TERMINAL, "BUSCARD_TERMINAL_PASSWORD");
    }

    private void seed(String username, Role role, String variable) {
        String password = env.getProperty(variable);
        if (password == null || password.isBlank()) {
            log.warn("Tai khoan '{}' dang dung mat khau demo mac dinh; hay dat bien moi truong {}.", username, variable);
            password = username + "123";
        }
        users.save(new UserEntity(username, passwordEncoder.encode(password), role, clock.instant()));
    }
}
