package com.bql.feedback.controller;

import com.bql.feedback.dto.AccountManagementResponseDto;
import com.bql.feedback.dto.CreateStaffAccountRequestDto;
import com.bql.feedback.dto.CustomerResponseDto;
import com.bql.feedback.dto.ResetPasswordRequestDto;
import com.bql.feedback.dto.UpdateAccountRequestDto;
import com.bql.feedback.dto.UpdateCustomerProfileRequestDto;
import com.bql.feedback.exception.BusinessException;
import com.bql.feedback.exception.NotFoundException;
import com.bql.feedback.model.AccountStatus;
import com.bql.feedback.model.Customer;
import com.bql.feedback.model.Department;
import com.bql.feedback.model.Role;
import com.bql.feedback.model.Staff;
import com.bql.feedback.model.UserAccount;
import com.bql.feedback.repository.CustomerRepository;
import com.bql.feedback.repository.StaffRepository;
import com.bql.feedback.repository.UserAccountRepository;
import com.bql.feedback.security.LoginAttemptService;
import com.bql.feedback.security.SecurityUtils;
import com.bql.feedback.service.AccountManagementService;
import com.bql.feedback.service.CustomerService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/accounts")
@PreAuthorize("hasRole('CS_MANAGER')")
public class AccountManagementController {

    private final AccountManagementService accountManagementService;
    private final CustomerService customerService;
    private final CustomerRepository customerRepository;
    private final UserAccountRepository userAccountRepository;
    private final StaffRepository staffRepository;

    @Autowired(required = false)
    private LoginAttemptService loginAttemptService;

    public AccountManagementController(AccountManagementService accountManagementService) {
        this(accountManagementService, null, null, null, null);
    }

    @Autowired
    public AccountManagementController(
            AccountManagementService accountManagementService,
            CustomerService customerService,
            CustomerRepository customerRepository,
            UserAccountRepository userAccountRepository,
            StaffRepository staffRepository
    ) {
        this.accountManagementService = accountManagementService;
        this.customerService = customerService;
        this.customerRepository = customerRepository;
        this.userAccountRepository = userAccountRepository;
        this.staffRepository = staffRepository;
    }

    // GET http://localhost:8080/api/accounts?role=CS_STAFF&status=APPROVED&includeDeleted=false&keyword=an
    @GetMapping
    public ResponseEntity<List<AccountManagementResponseDto>> listAccounts(
            @RequestParam(required = false) Role role,
            @RequestParam(required = false) AccountStatus status,
            @RequestParam(defaultValue = "false") boolean includeDeleted,
            @RequestParam(required = false) String keyword
    ) {
        return ResponseEntity.ok(accountManagementService.listAccounts(
                SecurityUtils.currentStaffId(), role, status, includeDeleted, keyword));
    }

    // GET http://localhost:8080/api/accounts/1
    @GetMapping("/{accountId:\\d+}")
    public ResponseEntity<AccountManagementResponseDto> getAccount(@PathVariable Long accountId) {
        return ResponseEntity.ok(accountManagementService.getAccountById(
                SecurityUtils.currentStaffId(), accountId));
    }

    // ==================== STAFF ACCOUNTS (cho FE /accounts) ====================

    @GetMapping("/staff")
    @PreAuthorize("hasAnyRole('CS_STAFF', 'CS_MANAGER')")
    public ResponseEntity<List<Map<String, Object>>> listStaffAccounts() {
        if (userAccountRepository == null || staffRepository == null) {
            List<AccountManagementResponseDto> all = accountManagementService.listAccounts(
                    SecurityUtils.currentStaffId(), null, null, false, null);
            return ResponseEntity.ok(all.stream()
                    .filter(a -> a.role() != null && !"CUSTOMER".equalsIgnoreCase(a.role()))
                    .map(this::toStaffItem)
                    .toList());
        }
        Map<Long, Staff> staffById = staffRepository.findAll().stream()
                .collect(java.util.stream.Collectors.toMap(Staff::getId, s -> s));
        List<Map<String, Object>> staffList = userAccountRepository.findAll().stream()
                .filter(acc -> !acc.isDeleted() && acc.getRole() != null && acc.getRole() != Role.CUSTOMER)
                .map(acc -> {
                    Staff s = acc.getStaffId() != null ? staffById.get(acc.getStaffId()) : null;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", acc.getId());
                    m.put("accountId", acc.getId());
                    m.put("staffId", acc.getStaffId());
                    m.put("username", acc.getUsername());
                    m.put("email", acc.getUsername());
                    m.put("fullName", s != null ? s.getFullName() : acc.getUsername());
                    m.put("role", toFeRole(acc.getRole().name()));
                    m.put("department", s != null && s.getDepartment() != null ? toFeDepartment(s.getDepartment().name()) : null);
                    m.put("active", acc.isActive());
                    m.put("onDuty", s != null && s.isOnDuty());
                    return m;
                })
                .toList();
        return ResponseEntity.ok(staffList);
    }

    // POST http://localhost:8080/api/accounts/staff (hỗ trợ cả CreateStaffAccountRequestDto lẫn payload từ FE)
    @PostMapping("/staff")
    public ResponseEntity<Map<String, Object>> createStaffAccount(@RequestBody Map<String, Object> body) {
        String username = firstNonBlank(body, "username", "email");
        String password = body.get("password") != null ? String.valueOf(body.get("password")) : null;
        String fullName = body.get("fullName") != null ? String.valueOf(body.get("fullName")) : null;
        Role role = parseRole(body.get("role"));
        Department dept = parseDepartment(body.get("department"), role);
        Boolean onDuty = body.get("onDuty") instanceof Boolean b ? b : Boolean.FALSE;

        AccountManagementResponseDto created = accountManagementService.createStaffAccount(
                SecurityUtils.currentStaffId(),
                new CreateStaffAccountRequestDto(username, password, fullName, role, dept, onDuty)
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(toStaffItem(created));
    }

    @PutMapping("/staff/{accountId:\\d+}")
    public ResponseEntity<Map<String, Object>> updateStaffAccount(
            @PathVariable Long accountId,
            @RequestBody Map<String, Object> body
    ) {
        String fullName = body.get("fullName") != null ? String.valueOf(body.get("fullName")) : null;
        Role role = body.get("role") != null ? parseRole(body.get("role")) : null;
        Department dept = body.get("department") != null ? parseDepartment(body.get("department"), role) : null;
        Boolean onDuty = body.get("onDuty") instanceof Boolean b ? b : null;

        AccountManagementResponseDto updated = accountManagementService.updateAccount(
                SecurityUtils.currentStaffId(),
                accountId,
                new UpdateAccountRequestDto(fullName, role, dept, onDuty, null, null, null, null)
        );
        return ResponseEntity.ok(toStaffItem(updated));
    }

    @PatchMapping("/staff/{accountId:\\d+}/status")
    public ResponseEntity<Map<String, Object>> toggleStaffStatus(
            @PathVariable Long accountId,
            @RequestBody Map<String, Object> body
    ) {
        boolean active = Boolean.TRUE.equals(body.get("active"));
        AccountManagementResponseDto updated = active
                ? accountManagementService.unblockAccount(SecurityUtils.currentStaffId(), accountId)
                : accountManagementService.blockAccount(SecurityUtils.currentStaffId(), accountId);
        return ResponseEntity.ok(toStaffItem(updated));
    }

    @PostMapping("/staff/{accountId:\\d+}/reset-password")
    public ResponseEntity<Map<String, Object>> resetStaffPassword(@PathVariable Long accountId) {
        AccountManagementResponseDto res = accountManagementService.resetPassword(
                SecurityUtils.currentStaffId(), accountId, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("temporaryPassword", res.temporaryPassword());
        out.put("message", "Đã đặt lại mật khẩu tạm thời.");
        return ResponseEntity.ok(out);
    }

    // ==================== CUSTOMER ACCOUNTS (cho FE /accounts) ====================

    @GetMapping("/customers")
    @PreAuthorize("hasAnyRole('CS_STAFF', 'CS_MANAGER')")
    public ResponseEntity<List<CustomerResponseDto>> listCustomerAccounts() {
        return ResponseEntity.ok(customerService.getAllCustomers());
    }

    @PutMapping("/customers/{customerId:\\d+}")
    @PreAuthorize("hasAnyRole('CS_STAFF', 'CS_MANAGER')")
    public ResponseEntity<CustomerResponseDto> updateCustomerAccount(
            @PathVariable Long customerId,
            @RequestBody UpdateCustomerProfileRequestDto request
    ) {
        return ResponseEntity.ok(customerService.updateProfile(customerId, request, false));
    }

    @PatchMapping("/customers/{customerId:\\d+}/status")
    @PreAuthorize("hasAnyRole('CS_STAFF', 'CS_MANAGER')")
    @Transactional
    public ResponseEntity<CustomerResponseDto> patchCustomerStatus(
            @PathVariable Long customerId,
            @RequestBody Map<String, Object> body
    ) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy khách hàng với ID: " + customerId));
        if (body.get("blocked") instanceof Boolean b) {
            customer.setBlocked(b);
            // Đồng bộ trạng thái đăng nhập của UserAccount khi khóa/mở khóa khách hàng
            if (userAccountRepository != null) {
                userAccountRepository.findByCustomerId(customerId).ifPresent(acc -> {
                    if (b) {
                        acc.setActive(false);
                        if (acc.getAccountStatus() == AccountStatus.APPROVED) {
                            acc.setAccountStatus(AccountStatus.DISABLED);
                        }
                        userAccountRepository.save(acc);
                    } else if (acc.getAccountStatus() == AccountStatus.DISABLED || acc.getAccountStatus() == AccountStatus.APPROVED) {
                        acc.setActive(true);
                        acc.setAccountStatus(AccountStatus.APPROVED);
                        acc.setLockedByFailedLogin(false);
                        userAccountRepository.save(acc);
                        if (loginAttemptService != null) {
                            loginAttemptService.recordSuccess(acc.getUsername());
                        }
                    }
                });
            }
        }
        if (body.get("verifiedResident") instanceof Boolean v) {
            customer.setVerifiedResident(v);
            if (v && userAccountRepository != null) {
                userAccountRepository.findByCustomerId(customerId).ifPresent(acc -> {
                    if (acc.getAccountStatus() == AccountStatus.PENDING) {
                        acc.setAccountStatus(AccountStatus.APPROVED);
                        acc.setActive(true);
                        userAccountRepository.save(acc);
                    }
                });
            }
        }
        if (body.get("active") instanceof Boolean a) {
            customer.setActive(a);
        }
        if (body.get("spamStrikes") instanceof Number n) {
            customer.setSpamStrikes(n.intValue());
        }
        Customer saved = customerRepository.save(customer);
        return ResponseEntity.ok(customerService.getCustomerById(saved.getId()));
    }

    @PostMapping("/customers/{customerId:\\d+}/reset-password")
    @PreAuthorize("hasAnyRole('CS_STAFF', 'CS_MANAGER')")
    public ResponseEntity<Map<String, Object>> resetCustomerPassword(@PathVariable Long customerId) {
        UserAccount account = userAccountRepository.findByCustomerId(customerId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy tài khoản của khách hàng ID: " + customerId));
        AccountManagementResponseDto res = accountManagementService.resetPassword(
                SecurityUtils.currentStaffId(), account.getId(), null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("temporaryPassword", res.temporaryPassword());
        out.put("message", "Đã đặt lại mật khẩu tạm thời.");
        return ResponseEntity.ok(out);
    }

    // ==================== ENDPOINTS GỐC THEO ACCOUNT ID ====================

    // PUT http://localhost:8080/api/accounts/1 (Sửa thông tin nhân viên hoặc cư dân)
    @PutMapping("/{accountId:\\d+}")
    public ResponseEntity<AccountManagementResponseDto> updateAccount(
            @PathVariable Long accountId,
            @RequestBody UpdateAccountRequestDto request
    ) {
        return ResponseEntity.ok(accountManagementService.updateAccount(
                SecurityUtils.currentStaffId(), accountId, request));
    }

    // POST http://localhost:8080/api/accounts/1/block (Khóa đăng nhập quản trị)
    @PostMapping("/{accountId:\\d+}/block")
    public ResponseEntity<AccountManagementResponseDto> blockAccount(@PathVariable Long accountId) {
        return ResponseEntity.ok(accountManagementService.blockAccount(
                SecurityUtils.currentStaffId(), accountId));
    }

    // POST http://localhost:8080/api/accounts/1/unblock (Mở khóa đăng nhập quản trị)
    @PostMapping("/{accountId:\\d+}/unblock")
    public ResponseEntity<AccountManagementResponseDto> unblockAccount(@PathVariable Long accountId) {
        return ResponseEntity.ok(accountManagementService.unblockAccount(
                SecurityUtils.currentStaffId(), accountId));
    }

    // POST http://localhost:8080/api/accounts/1/reset-password (Đặt lại mật khẩu tạm + bật mustChangePassword)
    @PostMapping("/{accountId:\\d+}/reset-password")
    public ResponseEntity<AccountManagementResponseDto> resetPassword(
            @PathVariable Long accountId,
            @RequestBody(required = false) ResetPasswordRequestDto request
    ) {
        return ResponseEntity.ok(accountManagementService.resetPassword(
                SecurityUtils.currentStaffId(), accountId, request));
    }

    // DELETE http://localhost:8080/api/accounts/1 (Xóa mềm tài khoản)
    @DeleteMapping("/{accountId:\\d+}")
    public ResponseEntity<AccountManagementResponseDto> softDeleteAccount(@PathVariable Long accountId) {
        return ResponseEntity.ok(accountManagementService.softDeleteAccount(
                SecurityUtils.currentStaffId(), accountId));
    }

    // POST http://localhost:8080/api/accounts/1/restore (Khôi phục tài khoản đã xóa mềm)
    @PostMapping("/{accountId:\\d+}/restore")
    public ResponseEntity<AccountManagementResponseDto> restoreAccount(@PathVariable Long accountId) {
        return ResponseEntity.ok(accountManagementService.restoreAccount(
                SecurityUtils.currentStaffId(), accountId));
    }

    private Map<String, Object> toStaffItem(AccountManagementResponseDto dto) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", dto.accountId());
        m.put("accountId", dto.accountId());
        m.put("staffId", dto.staffId());
        m.put("username", dto.username());
        m.put("email", dto.username());
        m.put("fullName", dto.fullName());
        m.put("role", toFeRole(dto.role()));
        m.put("department", toFeDepartment(dto.department()));
        m.put("active", dto.active());
        m.put("onDuty", dto.onDuty());
        m.put("temporaryPassword", dto.temporaryPassword());
        return m;
    }

    private String toFeRole(String role) {
        if (role == null) return null;
        return switch (role.toUpperCase(Locale.ROOT)) {
            case "CS_MANAGER" -> "manager";
            case "CS_STAFF" -> "cs_staff";
            case "DEPT_STAFF" -> "dept_staff";
            default -> role.toLowerCase(Locale.ROOT);
        };
    }

    private String toFeDepartment(String dept) {
        if (dept == null) return null;
        return switch (dept.toUpperCase(Locale.ROOT)) {
            case "CUSTOMER_SERVICE" -> "CSKH";
            case "TECHNICAL" -> "KY_THUAT";
            case "CLEANING" -> "VE_SINH";
            case "SECURITY" -> "AN_NINH";
            case "ACCOUNTING" -> "KE_TOAN";
            default -> dept;
        };
    }

    private Role parseRole(Object raw) {
        if (raw == null) throw new BusinessException("role là bắt buộc");
        String norm = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        if ("MANAGER".equals(norm)) return Role.CS_MANAGER;
        try {
            return Role.valueOf(norm);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Vai trò không hợp lệ: " + raw);
        }
    }

    private Department parseDepartment(Object raw, Role role) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return role == Role.CS_STAFF || role == Role.CS_MANAGER ? Department.CUSTOMER_SERVICE : Department.TECHNICAL;
        }
        String norm = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "CSKH", "BAN_QUAN_LY", "CUSTOMER_SERVICE" -> Department.CUSTOMER_SERVICE;
            case "KY_THUAT", "TECHNICAL" -> Department.TECHNICAL;
            case "VE_SINH", "CLEANING" -> Department.CLEANING;
            case "AN_NINH", "SECURITY" -> Department.SECURITY;
            case "KE_TOAN", "ACCOUNTING" -> Department.ACCOUNTING;
            default -> {
                try {
                    yield Department.valueOf(norm);
                } catch (IllegalArgumentException e) {
                    throw new BusinessException("Bộ phận không hợp lệ: " + raw);
                }
            }
        };
    }

    private String firstNonBlank(Map<String, Object> body, String... keys) {
        for (String k : keys) {
            Object v = body.get(k);
            if (v != null && !String.valueOf(v).isBlank()) {
                return String.valueOf(v).trim();
            }
        }
        return null;
    }
}
