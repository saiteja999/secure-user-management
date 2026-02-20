package com.security.usermanagement.controller;

import com.security.usermanagement.audit.Auditable;
import com.security.usermanagement.dto.response.ApiResponse;
import com.security.usermanagement.dto.response.UserResponse;
import com.security.usermanagement.entity.AuditLog;
import com.security.usermanagement.repository.AuditLogRepository;
import com.security.usermanagement.service.AdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;
    private final AuditLogRepository auditLogRepository;

    @GetMapping("/users")
    public ResponseEntity<ApiResponse<Page<UserResponse>>> getAllUsers(
            @PageableDefault(size = 20) Pageable pageable
    ) {
        Page<UserResponse> users = adminService.getAllUsers(pageable);
        return ResponseEntity.ok(ApiResponse.success("Users retrieved", users));
    }

    @GetMapping("/users/{id}")
    public ResponseEntity<ApiResponse<UserResponse>> getUserById(@PathVariable Long id) {
        UserResponse user = adminService.getUserById(id);
        return ResponseEntity.ok(ApiResponse.success("User retrieved", user));
    }

    @PostMapping("/users/{userId}/roles/{roleName}")
    @PreAuthorize("hasAuthority('CREATE_USERS')")
    @Auditable(action = "ASSIGN_ROLE")
    public ResponseEntity<ApiResponse<UserResponse>> assignRole(
            @PathVariable Long userId,
            @PathVariable String roleName
    ) {
        UserResponse user = adminService.assignRole(userId, roleName);
        return ResponseEntity.ok(ApiResponse.success("Role assigned successfully", user));
    }

    @DeleteMapping("/users/{userId}/roles/{roleName}")
    @PreAuthorize("hasAuthority('DELETE_USERS')")
    @Auditable(action = "REMOVE_ROLE")
    public ResponseEntity<ApiResponse<UserResponse>> removeRole(
            @PathVariable Long userId,
            @PathVariable String roleName
    ) {
        UserResponse user = adminService.removeRole(userId, roleName);
        return ResponseEntity.ok(ApiResponse.success("Role removed successfully", user));
    }

    @PatchMapping("/users/{userId}/toggle-enabled")
    public ResponseEntity<ApiResponse<Void>> toggleUserEnabled(@PathVariable Long userId) {
        adminService.toggleUserEnabled(userId);
        return ResponseEntity.ok(ApiResponse.success("User status toggled"));
    }

    @PatchMapping("/users/{userId}/toggle-lock")
    public ResponseEntity<ApiResponse<Void>> toggleUserLock(@PathVariable Long userId) {
        adminService.toggleUserLock(userId);
        return ResponseEntity.ok(ApiResponse.success("User lock status toggled"));
    }

    @DeleteMapping("/users/{userId}")
    @PreAuthorize("hasAuthority('DELETE_USERS')")
    @Auditable(action = "DELETE_USER")
    public ResponseEntity<ApiResponse<Void>> deleteUser(@PathVariable Long userId) {
        adminService.deleteUser(userId);
        return ResponseEntity.ok(ApiResponse.success("User deleted successfully"));
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('READ_USERS')")
    public ResponseEntity<ApiResponse<Page<AuditLog>>> getAuditLogs(
            @PageableDefault(size = 50) Pageable pageable
    ) {
        Page<AuditLog> logs = auditLogRepository.findAllByOrderByTimestampDesc(pageable);
        return ResponseEntity.ok(ApiResponse.success("Audit logs retrieved", logs));
    }
}
