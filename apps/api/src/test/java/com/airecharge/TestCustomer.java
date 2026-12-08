package com.airecharge;

import com.airecharge.entity.User;
import com.airecharge.repository.UserRepository;
import java.util.UUID;

public final class TestCustomer {
    private TestCustomer() {}

    public static User save(UserRepository users) {
        User user = new User();
        user.setUsername("fixture-" + UUID.randomUUID());
        user.setEmail(user.getUsername() + "@example.invalid");
        user.setPasswordHash("unused-test-fixture");
        return users.saveAndFlush(user);
    }
}
