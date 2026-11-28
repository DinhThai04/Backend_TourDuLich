package com.example.auth_service.controller;

import com.example.auth_service.entity.Permission;
import com.example.auth_service.entity.Role;
import com.example.auth_service.entity.User;
import com.example.auth_service.entity.UserStatus;
import com.example.auth_service.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "FILE_INTERNAL_KEY=test-file-key",
        "PAYMENT_INTERNAL_KEY=test-payment-key",
        "TOUR_INTERNAL_KEY=test-tour-key",
        "BOOKING_INTERNAL_KEY=test-booking-key",
        "INVOICE_INTERNAL_KEY=test-invoice-key",
        "NOTIFICATION_INTERNAL_KEY=test-notification-key",
        "CATALOG_INTERNAL_KEY=test-catalog-key"
})
@AutoConfigureMockMvc
class TourGuideManagementTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PermissionRepository permissions;
    @Autowired TourGuideProfileRepository profiles;
    @Autowired GuideUnavailabilityRepository unavailabilities;
    @Autowired UserAccountEventRepository accountEvents;
    @Autowired PasswordEncoder passwordEncoder;

    private User operatorReadOnly;
    private User operatorManage;
    private User customer;

    @BeforeEach
    void setUp() {
        unavailabilities.deleteAll();
        profiles.deleteAll();
        accountEvents.deleteAll();
        users.deleteAll();
        roles.deleteAll();
        permissions.deleteAll();

        Permission guidesRead = permissions.save(new Permission("GUIDES_READ", "Xem HDV", "/api/v1/auth/users/tour-guides", "GET", "OPERATIONS"));
        Permission guidesManage = permissions.save(new Permission("GUIDES_MANAGE", "Quản lý HDV", "/api/v1/auth/users/tour-guides", "POST", "OPERATIONS"));
        Permission guideOperate = permissions.save(new Permission("TOUR_GUIDE_OPERATE", "Vận hành HDV", "/api/v1/booking/operations/departures/assigned", "GET", "OPERATIONS"));

        Role guideRole = new Role();
        guideRole.setName("Hướng dẫn viên");
        guideRole.setActive(true);
        guideRole.setPermissions(new ArrayList<>(List.of(guideOperate)));
        roles.save(guideRole);

        Role readOnlyRole = new Role();
        readOnlyRole.setName("Điều hành xem");
        readOnlyRole.setActive(true);
        readOnlyRole.setPermissions(new ArrayList<>(List.of(guidesRead)));
        readOnlyRole = roles.save(readOnlyRole);

        Role dispatcherRole = new Role();
        dispatcherRole.setName("Điều hành viên");
        dispatcherRole.setActive(true);
        dispatcherRole.setPermissions(new ArrayList<>(List.of(guidesRead, guidesManage)));
        dispatcherRole = roles.save(dispatcherRole);

        Role customerRole = new Role();
        customerRole.setName("Khách Hàng");
        customerRole.setActive(true);
        customerRole.setPermissions(new ArrayList<>());
        customerRole = roles.save(customerRole);

        operatorReadOnly = users.save(User.builder()
                .username("ops_read").email("ops.read@sgu.test")
                .password(passwordEncoder.encode("Password123!"))
                .role(readOnlyRole).status(UserStatus.ACTIVE).provider("LOCAL").build());

        operatorManage = users.save(User.builder()
                .username("ops_manage").email("ops.manage@sgu.test")
                .password(passwordEncoder.encode("Password123!"))
                .role(dispatcherRole).status(UserStatus.ACTIVE).provider("LOCAL").build());

        customer = users.save(User.builder()
                .username("cust_one").email("cust@sgu.test")
                .password(passwordEncoder.encode("Password123!"))
                .role(customerRole).status(UserStatus.ACTIVE).provider("LOCAL").build());
    }

    @Test
    void rbacAllowsGuidesReadWithoutSuperAdminAndBlocksUnauthorizedMutations() throws Exception {
        mvc.perform(get("/users/tour-guides").with(jwt().jwt(j -> j.subject(customer.getId().toString()))))
                .andExpect(status().isForbidden());

        mvc.perform(get("/users/tour-guides").with(jwt().jwt(j -> j.subject(operatorReadOnly.getId().toString()))))
                .andExpect(status().isOk());

        mvc.perform(post("/users/tour-guides")
                        .with(jwt().jwt(j -> j.subject(operatorReadOnly.getId().toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"hdv1","email":"hdv1@sgu.test","password":"Password123!","fullName":"Nguyễn Văn A"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void fullGuideLifecycleFiltersSelfEditSessionRevocationAndInternalApis() throws Exception {
        // 1. Create guide via GUIDES_MANAGE -> creates user with Hướng dẫn viên role + mustChangePassword=true + profile
        String createBody = """
                {
                  "username": "hdv_minh",
                  "email": "minh.hdv@sgu.test",
                  "password": "TempPassword123!",
                  "guideCode": "HDV-0001",
                  "fullName": "Trần Văn Minh",
                  "licenseNo": "179012345",
                  "licenseType": "QUOC_TE",
                  "licenseExpiry": "2027-06-30",
                  "languages": ["vi", "en"],
                  "specialties": "Miền Trung, Di sản",
                  "publicPhone": "0909123456",
                  "avatarUrl": "https://res.cloudinary.com/demo/image/upload/minh.jpg",
                  "emergencyContact": "0909000111",
                  "availabilityStatus": "ACTIVE",
                  "notes": "Kinh nghiệm 5 năm"
                }
                """;
        String createdJson = mvc.perform(post("/users/tour-guides")
                        .with(jwt().jwt(j -> j.subject(operatorManage.getId().toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.guideCode").value("HDV-0001"))
                .andExpect(jsonPath("$.result.licenseType").value("QUOC_TE"))
                .andExpect(jsonPath("$.result.availabilityStatus").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();
        long guideId = objectMapper.readTree(createdJson).path("result").path("id").asLong();

        User savedUser = users.findWithAccessById(guideId).orElseThrow();
        assertTrue(savedUser.isMustChangePassword());
        assertEquals("Hướng dẫn viên", savedUser.getRole().getName());

        // 2. Guide self-edit (/me): only publicPhone, avatarUrl, languages editable; license fields remain untouched
        mvc.perform(put("/users/tour-guides/me")
                        .with(jwt().jwt(j -> j.subject(Long.toString(guideId))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "publicPhone": "0911222333",
                                  "avatarUrl": "https://res.cloudinary.com/demo/image/upload/new.jpg",
                                  "languages": ["vi", "en", "ja"],
                                  "licenseNo": "FORGED",
                                  "licenseType": "NOI_DIA",
                                  "availabilityStatus": "INACTIVE"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.publicPhone").value("0911222333"))
                .andExpect(jsonPath("$.result.languages[2]").value("ja"))
                .andExpect(jsonPath("$.result.licenseNo").value("179012345"))
                .andExpect(jsonPath("$.result.licenseType").value("QUOC_TE"))
                .andExpect(jsonPath("$.result.availabilityStatus").value("ACTIVE"));

        // 3. Unavailability CRUD (guide self) + free date range filter
        String unavailJson = mvc.perform(post("/users/tour-guides/me/unavailability")
                        .with(jwt().jwt(j -> j.subject(Long.toString(guideId))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"startAt":"2026-12-10T00:00:00","endAt":"2026-12-15T23:59:59","reason":"Nghỉ phép năm"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.status").value("APPROVED"))
                .andReturn().getResponse().getContentAsString();
        long unavailId = objectMapper.readTree(unavailJson).path("result").path("id").asLong();

        // Filter by language=ja -> matches
        mvc.perform(get("/users/tour-guides")
                        .param("language", "ja")
                        .with(jwt().jwt(j -> j.subject(operatorReadOnly.getId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1));

        // Filter by overlapping freeFrom/freeTo -> excluded
        mvc.perform(get("/users/tour-guides")
                        .param("freeFrom", "2026-12-12T08:00:00")
                        .param("freeTo", "2026-12-14T18:00:00")
                        .with(jwt().jwt(j -> j.subject(operatorReadOnly.getId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));

        // 4. Internal status endpoint with trip dates: overlap=true, licenseValid=true (2027-06-30 >= 2026-12-14)
        mvc.perform(get("/internal/auth/users/" + guideId + "/status")
                        .header("X-Internal-Auth-Key", "test-internal-key")
                        .param("startAt", "2026-12-12T08:00:00")
                        .param("endAt", "2026-12-14T18:00:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tourGuide").value(true))
                .andExpect(jsonPath("$.availabilityStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.licenseValid").value(true))
                .andExpect(jsonPath("$.hasUnavailabilityOverlap").value(true));

        // Trip after license expiry -> licenseValid=false, overlap=false
        mvc.perform(get("/internal/auth/users/" + guideId + "/status")
                        .header("X-Internal-Auth-Key", "test-internal-key")
                        .param("startAt", "2027-07-01T08:00:00")
                        .param("endAt", "2027-07-05T18:00:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licenseValid").value(false))
                .andExpect(jsonPath("$.hasUnavailabilityOverlap").value(false));

        // 5. Internal batch endpoint: strict non-PII (no email/password) & max 100 IDs
        String batchResponse = mvc.perform(post("/internal/auth/tour-guides/batch")
                        .header("X-Internal-Auth-Key", "test-internal-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[" + guideId + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].userId").value(guideId))
                .andExpect(jsonPath("$[0].guideCode").value("HDV-0001"))
                .andExpect(jsonPath("$[0].fullName").value("Trần Văn Minh"))
                .andExpect(jsonPath("$[0].publicPhone").value("0911222333"))
                .andExpect(jsonPath("$[0].licenseNo").value("179012345"))
                .andReturn().getResponse().getContentAsString();
        JsonNode item = objectMapper.readTree(batchResponse).get(0);
        assertFalse(item.has("email"));
        assertFalse(item.has("password"));

        // Reject > 100 IDs
        List<Long> tooMany = LongStream.rangeClosed(1, 101).boxed().toList();
        mvc.perform(post("/internal/auth/tour-guides/batch")
                        .header("X-Internal-Auth-Key", "test-internal-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":" + objectMapper.writeValueAsString(tooMany) + "}"))
                .andExpect(status().isBadRequest());

        // 6. Delete unavailability
        mvc.perform(delete("/users/tour-guides/me/unavailability/" + unavailId)
                        .with(jwt().jwt(j -> j.subject(Long.toString(guideId)))))
                .andExpect(status().isOk());

        // 7. Setting ON_LEAVE / INACTIVE revokes session via user_account_event (sessionEpoch increments)
        long epochBefore = accountEvents.sessionEpoch(guideId);
        mvc.perform(patch("/users/tour-guides/" + guideId + "/status")
                        .with(jwt().jwt(j -> j.subject(operatorManage.getId().toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"availabilityStatus":"INACTIVE","reason":"Tạm ngưng công tác"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.availabilityStatus").value("INACTIVE"));
        long epochAfter = accountEvents.sessionEpoch(guideId);
        assertTrue(epochAfter > epochBefore, "Setting guide INACTIVE must increment sessionEpoch");
    }
}
