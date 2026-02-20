package com.security.usermanagement.service;

import com.security.usermanagement.dto.response.UserResponse;
import com.security.usermanagement.entity.User;
import com.security.usermanagement.exception.ResourceNotFoundException;
import com.security.usermanagement.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;

    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));
        return UserResponse.fromEntity(user);
    }

    @Transactional
    public UserResponse updateProfile(String email, String firstName, String lastName) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));

        user.setFirstName(firstName);
        user.setLastName(lastName);
        user = userRepository.save(user);

        return UserResponse.fromEntity(user);
    }
}
