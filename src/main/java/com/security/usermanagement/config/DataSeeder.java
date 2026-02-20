package com.security.usermanagement.config;

import com.security.usermanagement.entity.Permission;
import com.security.usermanagement.entity.Role;
import com.security.usermanagement.entity.User;
import com.security.usermanagement.enums.AuthProvider;
import com.security.usermanagement.enums.RoleName;
import com.security.usermanagement.repository.PermissionRepository;
import com.security.usermanagement.repository.RoleRepository;
import com.security.usermanagement.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

@Component
@RequiredArgsConstructor
public class DataSeeder implements CommandLineRunner {

    private static final Logger logger = LoggerFactory.getLogger(DataSeeder.class);

    private final RoleRepository roleRepository;
    private final PermissionRepository permissionRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional
    public void run(String... args) {
        if (roleRepository.count() > 0) {
            logger.info("Database already seeded. Skipping.");
            return;
        }

        logger.info("Seeding database with roles, permissions, and admin user...");

        Permission readUsers = createPermission("READ_USERS", "Can read user data");
        Permission createUsers = createPermission("CREATE_USERS", "Can create users");
        Permission updateUsers = createPermission("UPDATE_USERS", "Can update users");
        Permission deleteUsers = createPermission("DELETE_USERS", "Can delete users");

        Role userRole = createRole(RoleName.ROLE_USER, "Standard user", Set.of(readUsers));
        Role managerRole = createRole(RoleName.ROLE_MANAGER, "Manager", Set.of(readUsers, createUsers, updateUsers));
        Role adminRole = createRole(RoleName.ROLE_ADMIN, "Administrator", Set.of(readUsers, createUsers, updateUsers, deleteUsers));

        if (!userRepository.existsByEmail("admin@example.com")) {
            User admin = User.builder()
                    .firstName("Admin")
                    .lastName("User")
                    .email("admin@example.com")
                    .password(passwordEncoder.encode("Admin@123"))
                    .provider(AuthProvider.LOCAL)
                    .roles(Set.of(adminRole))
                    .build();
            userRepository.save(admin);
            logger.info("Admin user created: admin@example.com / Admin@123");
        }

        logger.info("Database seeding completed.");
    }

    private Permission createPermission(String name, String description) {
        return permissionRepository.findByName(name)
                .orElseGet(() -> permissionRepository.save(
                        Permission.builder().name(name).description(description).build()
                ));
    }

    private Role createRole(RoleName name, String description, Set<Permission> permissions) {
        return roleRepository.findByName(name)
                .orElseGet(() -> roleRepository.save(
                        Role.builder().name(name).description(description).permissions(permissions).build()
                ));
    }
}
