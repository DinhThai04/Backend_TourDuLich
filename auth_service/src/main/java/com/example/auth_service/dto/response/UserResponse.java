package com.example.auth_service.dto.response;


import lombok.*;
import lombok.experimental.FieldDefaults;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@FieldDefaults(level = AccessLevel.PRIVATE)
public class UserResponse {
    String id;
    String username;
    String email;
    String avatar;
    String phone;
    String address;
    java.time.LocalDate dateOfBirth;
    RoleResponse role;
    boolean managementAllowed;
    boolean mustChangePassword;
    com.example.auth_service.entity.UserStatus status;
   


}
