package com.security.usermanagement.controller;

import com.security.usermanagement.config.UserDetailsImpl;
import com.security.usermanagement.dto.response.ApiResponse;
import com.security.usermanagement.dto.response.UserResponse;
import com.security.usermanagement.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<UserResponse>> getCurrentUser(
            @AuthenticationPrincipal UserDetailsImpl currentUser
    ) {
        UserResponse response = userService.getCurrentUser(currentUser.getEmail());
        return ResponseEntity.ok(ApiResponse.success("User profile retrieved", response));
    }

    @PutMapping("/me")
    public ResponseEntity<ApiResponse<UserResponse>> updateProfile(
            @AuthenticationPrincipal UserDetailsImpl currentUser,
            @RequestParam String firstName,
            @RequestParam String lastName
    ) {
        UserResponse response = userService.updateProfile(currentUser.getEmail(), firstName, lastName);
        return ResponseEntity.ok(ApiResponse.success("Profile updated successfully", response));
    }

    @GetMapping("/manager-data")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    public ResponseEntity<ApiResponse<String>> getManagerData() {
        return ResponseEntity.ok(ApiResponse.success("Manager data accessed", "Sensitive manager-level data"));
    }
}
