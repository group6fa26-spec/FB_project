package com.bql.feedback.service;

import com.bql.feedback.dto.CreateFeedbackRequestDto;
import com.bql.feedback.dto.FeedbackResponseDto;
import com.bql.feedback.dto.MergeFeedbackRequestDto;
import com.bql.feedback.exception.BusinessException;
import com.bql.feedback.exception.ForbiddenException;
import com.bql.feedback.exception.NotFoundException;
import com.bql.feedback.model.ClassifiedBy;
import com.bql.feedback.model.Customer;
import com.bql.feedback.model.Department;
import com.bql.feedback.model.EscalationHistory;
import com.bql.feedback.model.EscalationReason;
import com.bql.feedback.model.Feedback;
import com.bql.feedback.model.FeedbackAssignment;
import com.bql.feedback.model.FeedbackCategory;
import com.bql.feedback.model.FeedbackResponse;
import com.bql.feedback.model.FeedbackStatus;
import com.bql.feedback.model.FeedbackType;
import com.bql.feedback.model.Priority;
import com.bql.feedback.model.Role;
import com.bql.feedback.model.SatisfactionRating;
import com.bql.feedback.model.Staff;
import com.bql.feedback.model.StatusHistory;
import com.bql.feedback.repository.CustomerRepository;
import com.bql.feedback.repository.EscalationHistoryRepository;
import com.bql.feedback.repository.FeedbackAssignmentRepository;
import com.bql.feedback.repository.FeedbackCategoryRepository;
import com.bql.feedback.repository.FeedbackRepository;
import com.bql.feedback.repository.FeedbackResponseRepository;
import com.bql.feedback.repository.SatisfactionRatingRepository;
import com.bql.feedback.repository.StaffRepository;
import com.bql.feedback.repository.StatusHistoryRepository;
import com.bql.feedback.security.AuthenticatedUser;
import com.bql.feedback.security.SecurityUtils;
import com.bql.feedback.util.InputSanitizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class FeedbackService {

    private static final DateTimeFormatter CODE_DATE_FORMAT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final List<FeedbackStatus> FINAL_STATUSES = List.of(
            FeedbackStatus.CLOSED,
            FeedbackStatus.REJECTED,
            FeedbackStatus.MERGED
    );

    private final FeedbackRepository feedbackRepository;
    private final CustomerRepository customerRepository;
    private final FeedbackCategoryRepository feedbackCategoryRepository;
    private final StatusHistoryRepository statusHistoryRepository;
    private final FeedbackAssignmentRepository feedbackAssignmentRepository;
    private final FeedbackResponseRepository feedbackResponseRepository;
    private final EscalationHistoryRepository escalationHistoryRepository;
    private final SatisfactionRatingRepository satisfactionRatingRepository;
    private final StaffRepository staffRepository;
    private final long idempotencyWindowMinutes;
    private final long duplicateWindowHours;

    @Autowired(required = false)
    private AuditService auditService;

    public FeedbackService(
            FeedbackRepository feedbackRepository,
            CustomerRepository customerRepository,
            FeedbackCategoryRepository feedbackCategoryRepository,
            StatusHistoryRepository statusHistoryRepository,
            long idempotencyWindowMinutes,
            long duplicateWindowHours
    ) {
        this(
                feedbackRepository,
                customerRepository,
                feedbackCategoryRepository,
                statusHistoryRepository,
                null,
                null,
                null,
                null,
                null,
                idempotencyWindowMinutes,
                duplicateWindowHours
        );
    }

    @Autowired
    public FeedbackService(
            FeedbackRepository feedbackRepository,
            CustomerRepository customerRepository,
            FeedbackCategoryRepository feedbackCategoryRepository,
            StatusHistoryRepository statusHistoryRepository,
            FeedbackAssignmentRepository feedbackAssignmentRepository,
            FeedbackResponseRepository feedbackResponseRepository,
            EscalationHistoryRepository escalationHistoryRepository,
            SatisfactionRatingRepository satisfactionRatingRepository,
            StaffRepository staffRepository,
            @Value("${app.feedback.idempotency-window-minutes:2}") long idempotencyWindowMinutes,
            @Value("${app.feedback.duplicate-window-hours:24}") long duplicateWindowHours
    ) {
        this.feedbackRepository = feedbackRepository;
        this.customerRepository = customerRepository;
        this.feedbackCategoryRepository = feedbackCategoryRepository;
        this.statusHistoryRepository = statusHistoryRepository;
        this.feedbackAssignmentRepository = feedbackAssignmentRepository;
        this.feedbackResponseRepository = feedbackResponseRepository;
        this.escalationHistoryRepository = escalationHistoryRepository;
        this.satisfactionRatingRepository = satisfactionRatingRepository;
        this.staffRepository = staffRepository;
        this.idempotencyWindowMinutes = idempotencyWindowMinutes;
        this.duplicateWindowHours = duplicateWindowHours;
    }

    public record CreateFeedbackResult(FeedbackResponseDto feedback, boolean idempotentHit) {
    }

    private record AutoClassifyResult(FeedbackCategory category, double confidence) {
    }

    // 1. Lấy toàn bộ danh sách phiếu (chưa xóa mềm)
    public List<FeedbackResponseDto> getAllFeedbacks() {
        List<Feedback> all = feedbackRepository.findByDeletedAtIsNull();
        Duration window = Duration.ofHours(duplicateWindowHours);
        List<Feedback> openFeedbacks = all.stream()
                .filter(f -> f.getStatus() != null && !f.getStatus().isFinal())
                .sorted(Comparator.comparing(Feedback::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        return all.stream()
                .map(f -> {
                    List<Long> suspected = (f.getStatus() != null && f.getStatus().isFinal())
                            ? List.of()
                            : openFeedbacks.stream()
                                    .filter(candidate -> f.isPossibleDuplicateOf(candidate, window))
                                    .map(Feedback::getId)
                                    .toList();
                    return toDto(f, suspected);
                })
                .toList();
    }

    // 2. Lấy chi tiết 1 phiếu theo ID (chưa xóa mềm)
    public FeedbackResponseDto getFeedbackById(Long id) {
        Feedback feedback = feedbackRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy phiếu với ID: " + id));
        return toDto(feedback, findSuspectedDuplicateIds(feedback, LocalDateTime.now()));
    }

    // 3. Tra cứu phiếu theo mã (CUSTOMER chỉ được xem phiếu của chính mình)
    public FeedbackResponseDto getFeedbackByCode(String code, AuthenticatedUser currentUser) {
        if (code == null || code.isBlank()) {
            throw new BusinessException("Mã phiếu không được để trống");
        }
        Feedback feedback = feedbackRepository.findByCodeAndDeletedAtIsNull(code.trim())
                .orElseThrow(() -> new NotFoundException("Không tìm thấy phiếu với mã: " + code));

        boolean isStaff = currentUser != null && SecurityUtils.isStaff(currentUser);
        if (currentUser != null && !isStaff) {
            if (currentUser.customerId() == null
                    || !Objects.equals(feedback.getCustomerId(), currentUser.customerId())) {
                throw new ForbiddenException("Bạn không có quyền xem phiếu phản hồi này");
            }
        }
        List<Long> suspected = isStaff ? findSuspectedDuplicateIds(feedback, LocalDateTime.now()) : List.of();
        return toDto(feedback, suspected);
    }

    // 4. Cư dân xem danh sách phiếu của chính mình (CF13)
    public Page<FeedbackResponseDto> getMyFeedbacks(Long customerId, Pageable pageable) {
        if (customerId == null) {
            throw new ForbiddenException("Tài khoản không phải cư dân");
        }
        return feedbackRepository.findByCustomerIdAndDeletedAtIsNull(customerId, pageable)
                .map(f -> toDto(f, List.of()));
    }

    // 5. Cư dân xem chi tiết 1 phiếu của chính mình (CF13)
    public FeedbackResponseDto getMyFeedbackById(Long id, Long customerId) {
        if (customerId == null) {
            throw new ForbiddenException("Tài khoản không phải cư dân");
        }
        Feedback feedback = feedbackRepository.findByIdAndCustomerIdAndDeletedAtIsNull(id, customerId)
                .orElseThrow(() -> new NotFoundException(
                        "Không tìm thấy phiếu #" + id + " của cư dân #" + customerId));
        return toDto(feedback, List.of());
    }

    // 6. Tạo mới phiếu phản hồi/khiếu nại (ép customerId từ JWT, không tin body)
    @Transactional
    public CreateFeedbackResult createFeedback(Long authenticatedCustomerId, CreateFeedbackRequestDto request) {
        if (authenticatedCustomerId == null) {
            throw new ForbiddenException("Tài khoản không phải cư dân");
        }
        validateCreateRequest(request);

        Customer customer = customerRepository.findById(authenticatedCustomerId)
                .orElseThrow(() -> new NotFoundException(
                        "Không tìm thấy cư dân với ID: " + authenticatedCustomerId));

        if (!customer.canSubmit()) {
            throw new BusinessException(
                    "Tài khoản cư dân đang bị khóa hoặc không hoạt động, không thể gửi phản hồi");
        }

        LocalDateTime now = LocalDateTime.now();
        String title = InputSanitizer.sanitizePlainText(request.title());
        String content = InputSanitizer.sanitizePlainText(request.content());
        if (title == null || title.isEmpty()) {
            throw new BusinessException("Tiêu đề không được để trống");
        }
        if (content == null || content.isEmpty()) {
            throw new BusinessException("Nội dung không được để trống");
        }

        // Mức 1 - Chống spam/bấm đúp (Idempotency): cùng customerId + title + content trong 1-2 phút
        LocalDateTime idempotencySince = now.minusMinutes(idempotencyWindowMinutes);
        List<Feedback> recentByCustomer = feedbackRepository
                .findByCustomerIdAndDeletedAtIsNullAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                        customer.getId(), idempotencySince);
        for (Feedback recent : recentByCustomer) {
            if ((recent.getStatus() == null || !recent.getStatus().isFinal())
                    && Objects.equals(normalizeText(recent.getTitle()), title)
                    && Objects.equals(normalizeText(recent.getContent()), content)) {
                return new CreateFeedbackResult(toDto(recent, List.of()), true);
            }
        }

        // Sinh mã FB-yyyyMMdd-0001
        String code = generateDailyCode(now);

        Feedback feedback = new Feedback(code, customer.getId(), request.type(), title, content, now);
        feedback.setServiceName(trimToNull(request.serviceName()));
        feedback.setLocation(trimToNull(request.location()));
        String apartmentCode = trimToNull(request.apartmentCode());
        feedback.setApartmentCode(apartmentCode != null ? apartmentCode : customer.getApartmentCode());
        feedback.setAboutStaffId(request.aboutStaffId());

        // Phân loại tự động theo keyword của FeedbackCategory
        AutoClassifyResult autoResult = autoClassify(title, content);
        if (autoResult != null) {
            feedback.setAutoCategoryId(autoResult.category().getId());
            feedback.setAutoConfidence(autoResult.confidence());
        }

        FeedbackCategory chosenCategory = null;
        if (request.categoryId() != null) {
            chosenCategory = feedbackCategoryRepository.findById(request.categoryId())
                    .orElseThrow(() -> new NotFoundException(
                            "Không tìm thấy danh mục với ID: " + request.categoryId()));
            feedback.setCategoryId(chosenCategory.getId());
            feedback.setClassifiedBy(ClassifiedBy.MANUAL);
        } else if (autoResult != null) {
            chosenCategory = autoResult.category();
            feedback.setCategoryId(chosenCategory.getId());
            feedback.setClassifiedBy(ClassifiedBy.AUTO);
        } else {
            feedback.setMissingInfo(true);
        }

        // Tính mức ưu tiên & hạn SLA qua applyPriority()
        Priority priority = resolvePriority(request.type().isSimpleFlow(), chosenCategory);
        feedback.applyPriority(priority);

        // Mức 2 - Phát hiện nghi trùng nghiệp vụ (giữ nguyên trạng thái NEW để CS duyệt gộp)
        List<Long> suspectedDuplicateIds = findSuspectedDuplicateIds(feedback, now);

        Feedback saved = feedbackRepository.save(feedback);

        String historyNote = suspectedDuplicateIds.isEmpty()
                ? "Tạo mới phiếu phản hồi"
                : "Tạo mới phiếu phản hồi (nghi trùng với các phiếu ID: " + suspectedDuplicateIds + ")";
        statusHistoryRepository.save(new StatusHistory(
                null,
                saved.getId(),
                null,
                saved.getStatus(),
                customer.getId(),
                Role.CUSTOMER,
                historyNote,
                now
        ));

        return new CreateFeedbackResult(toDto(saved, suspectedDuplicateIds), false);
    }

    // 7. CS duyệt gộp phiếu trùng vào phiếu gốc (Mức 2, staffId lấy từ JWT)
    @Transactional
    public FeedbackResponseDto mergeDuplicateFeedback(Long duplicateId,
                                                      Long authenticatedStaffId,
                                                      MergeFeedbackRequestDto request) {
        if (authenticatedStaffId == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        if (request == null || request.originalFeedbackId() == null) {
            throw new BusinessException("originalFeedbackId là bắt buộc");
        }
        if (duplicateId.equals(request.originalFeedbackId())) {
            throw new BusinessException("Không thể gộp phiếu vào chính nó");
        }

        Feedback duplicate = feedbackRepository.findByIdAndDeletedAtIsNull(duplicateId)
                .orElseThrow(() -> new NotFoundException(
                        "Không tìm thấy phiếu cần gộp với ID: " + duplicateId));
        Feedback original = feedbackRepository.findByIdAndDeletedAtIsNull(request.originalFeedbackId())
                .orElseThrow(() -> new NotFoundException(
                        "Không tìm thấy phiếu gốc với ID: " + request.originalFeedbackId()));

        if (duplicate.getStatus().isFinal()) {
            throw new BusinessException(
                    "Phiếu cần gộp đã ở trạng thái kết thúc (" + duplicate.getStatus() + "), không thể gộp");
        }
        if (duplicate.getDuplicateCount() > 0) {
            throw new BusinessException(
                    "Phiếu này đang là phiếu gốc của " + duplicate.getDuplicateCount() + " phiếu đã gộp khác, không thể gộp vào phiếu khác");
        }
        if (original.getStatus().isFinal() || original.getDuplicateOfId() != null) {
            throw new BusinessException(
                    "Phiếu gốc đã ở trạng thái kết thúc (" + original.getStatus() + "), không thể gộp");
        }

        Role actorRole = Role.CS_STAFF;
        if (staffRepository != null) {
            actorRole = staffRepository.findById(authenticatedStaffId)
                    .map(Staff::getRole)
                    .orElse(Role.CS_STAFF);
        }

        FeedbackStatus previousStatus = duplicate.getStatus();
        LocalDateTime now = LocalDateTime.now();
        duplicate.markDuplicateOf(original, now);

        feedbackRepository.save(original);
        Feedback savedDuplicate = feedbackRepository.save(duplicate);

        String note = trimToNull(request.note());
        if (note == null) {
            note = "Gộp phiếu trùng vào phiếu gốc #" + original.getId() + " (" + original.getCode() + ")";
        }
        statusHistoryRepository.save(new StatusHistory(
                null,
                savedDuplicate.getId(),
                previousStatus,
                savedDuplicate.getStatus(),
                authenticatedStaffId,
                actorRole,
                note,
                now
        ));
        statusHistoryRepository.save(new StatusHistory(
                null,
                original.getId(),
                original.getStatus(),
                original.getStatus(),
                authenticatedStaffId,
                actorRole,
                "Đã gộp phiếu trùng #" + savedDuplicate.getId() + " (" + savedDuplicate.getCode() + ") vào phiếu này",
                now
        ));

        return toDto(savedDuplicate, List.of());
    }

    // 8. UC-07: Phân loại & đặt mức ưu tiên
    @Transactional
    public FeedbackResponseDto classifyFeedback(Long id, Long staffId, Map<String, Object> body) {
        if (staffId == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        Feedback feedback = findActiveFeedback(id);
        if (feedback.getStatus().isFinal()) {
            throw new BusinessException("Phiếu đã đóng, không thể phân loại");
        }
        if (body != null) {
            if (body.get("type") != null) {
                feedback.setType(parseFeedbackType(String.valueOf(body.get("type"))));
            }
            if (body.get("service") != null) {
                String service = trimToNull(String.valueOf(body.get("service")));
                if (service != null) {
                    feedback.setServiceName(service);
                }
            }
            if (body.get("priority") != null && !String.valueOf(body.get("priority")).isBlank()) {
                feedback.applyPriority(parsePriority(String.valueOf(body.get("priority"))));
            }
        }
        feedback.setClassifiedBy(ClassifiedBy.MANUAL);
        feedback.setUpdatedAt(LocalDateTime.now());
        Feedback saved = feedbackRepository.save(feedback);
        if (auditService != null) {
            auditService.recordCurrentActor("CLASSIFY_FEEDBACK", "feedback:" + id, "SUCCESS",
                    "type=" + saved.getType() + ", priority=" + saved.getPriority());
        }
        return toDto(saved, List.of());
    }

    // 9. UC-08: Phân công bộ phận xử lý + hạn SLA
    @Transactional
    public FeedbackResponseDto assignFeedback(Long id, Long staffId, Map<String, Object> body) {
        if (staffId == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        Feedback feedback = findActiveFeedback(id);
        if (feedback.getType() != null && feedback.getType().isSimpleFlow()) {
            throw new BusinessException("Khen ngợi không cần phân công bộ phận");
        }
        if (feedback.getStatus() == FeedbackStatus.RESOLVED || feedback.getStatus().isFinal()) {
            throw new BusinessException("Không thể phân công phiếu ở trạng thái " + feedback.getStatus());
        }
        if (body == null || body.get("department_id") == null) {
            throw new BusinessException("department_id là bắt buộc");
        }

        Department department = parseDepartment(body.get("department_id"));
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime dueAt = parseDateTime(body.get("due_at"), now.plusHours(24));

        if (feedbackAssignmentRepository != null) {
            feedbackAssignmentRepository.findByFeedbackIdAndActiveTrue(id).ifPresent(prev -> {
                prev.setActive(false);
                feedbackAssignmentRepository.save(prev);
            });
        }

        Long assigneeStaffId = null;
        if (body.get("staff_id") != null && !String.valueOf(body.get("staff_id")).isBlank()) {
            assigneeStaffId = Long.valueOf(String.valueOf(body.get("staff_id")));
        } else if (staffRepository != null) {
            List<Staff> deptStaff = staffRepository.findByDepartmentAndActiveTrue(department);
            assigneeStaffId = deptStaff.stream()
                    .map(Staff::getId)
                    .filter(sid -> !Objects.equals(sid, feedback.getAboutStaffId()))
                    .findFirst()
                    .orElse(null);
        }

        String note = body.get("note") != null ? trimToNull(String.valueOf(body.get("note"))) : null;
        if (feedbackAssignmentRepository != null) {
            feedbackAssignmentRepository.save(new FeedbackAssignment(
                    null, id, assigneeStaffId, department, staffId, now, dueAt, true, note
            ));
        }

        if (assigneeStaffId != null) {
            feedback.setAssignedStaffId(assigneeStaffId);
        }
        Role actorRole = resolveStaffRole(staffId);
        if (feedback.getStatus() == FeedbackStatus.NEW || feedback.getStatus() == FeedbackStatus.REOPENED) {
            FeedbackStatus oldStatus = feedback.getStatus();
            feedback.changeStatus(FeedbackStatus.ASSIGNED, now);
            statusHistoryRepository.save(new StatusHistory(
                    null, id, oldStatus, FeedbackStatus.ASSIGNED, staffId, actorRole,
                    "Phân công bộ phận " + departmentLabel(department), now
            ));
        } else {
            feedback.setUpdatedAt(now);
        }

        Feedback saved = feedbackRepository.save(feedback);
        List<Feedback> mergePeers = findLinkedMergeGroupPeers(saved);
        if (!mergePeers.isEmpty()) {
            String deptName = departmentLabel(department);
            savePublicNotificationResponse(saved.getId(), staffId, actorRole,
                    "Phiếu đã được phân công cho bộ phận " + deptName + " xử lý.", false, now);
            for (Feedback peer : mergePeers) {
                peer.setUpdatedAt(now);
                feedbackRepository.save(peer);
                statusHistoryRepository.save(new StatusHistory(
                        null, peer.getId(), peer.getStatus(), FeedbackStatus.ASSIGNED, staffId, actorRole,
                        "Phiếu gốc " + saved.getCode() + " đã được phân công bộ phận " + deptName, now
                ));
                savePublicNotificationResponse(peer.getId(), staffId, actorRole,
                        "Phiếu gốc " + saved.getCode() + " đã được phân công cho bộ phận " + deptName + " xử lý.",
                        false, now);
            }
        }
        if (auditService != null) {
            auditService.recordCurrentActor("ASSIGN_FEEDBACK", "feedback:" + id, "SUCCESS",
                    "department=" + department + ", assigneeStaffId=" + assigneeStaffId);
        }
        return toDto(saved, List.of());
    }

    // 10. UC-09: Trao đổi & phản hồi
    @Transactional
    public FeedbackResponseDto addResponse(Long id, AuthenticatedUser currentUser, Map<String, Object> body) {
        if (currentUser == null) {
            throw new ForbiddenException("Chưa đăng nhập");
        }
        Role authorRole = parseRole(currentUser.role());
        Feedback feedback = findActiveFeedback(id);
        if (authorRole == Role.CUSTOMER && !Objects.equals(feedback.getCustomerId(), currentUser.customerId())) {
            throw new ForbiddenException("Bạn không có quyền phản hồi phiếu này");
        }
        if (feedback.getStatus() == FeedbackStatus.CLOSED) {
            throw new BusinessException("Phiếu đã đóng, không thể gửi phản hồi");
        }
        String content = body != null && body.get("content") != null ? trimToNull(String.valueOf(body.get("content"))) : null;
        if (content == null) {
            throw new BusinessException("Nội dung trả lời không được để trống");
        }
        String solution = body != null && body.get("solution") != null ? trimToNull(String.valueOf(body.get("solution"))) : null;
        boolean internalNote = body != null && Boolean.TRUE.equals(body.get("is_internal"));
        if (authorRole == Role.CUSTOMER) {
            internalNote = false;
        }
        boolean isSolution = solution != null;

        if (!internalNote && isSolution && feedback.isRequiresManagerApproval() && feedback.getApprovedAt() == null) {
            throw new BusinessException("Phiếu khẩn cấp cần Quản lý duyệt phương án trước khi gửi kết quả cho khách");
        }

        LocalDateTime now = LocalDateTime.now();
        if (!internalNote && authorRole != Role.CUSTOMER) {
            feedback.markFirstResponse(now);
        }
        if (isSolution) {
            feedback.setResolutionSummary(solution);
        }
        feedback.setUpdatedAt(now);
        feedbackRepository.save(feedback);

        if (feedbackResponseRepository != null) {
            Long authorId = authorRole == Role.CUSTOMER ? currentUser.customerId() : currentUser.staffId();
            String storedContent = isSolution ? content + "\n[Giải pháp]: " + solution : content;
            feedbackResponseRepository.save(new FeedbackResponse(
                    null, id, authorId, authorRole, storedContent, internalNote, isSolution, now
            ));

            // Nếu nhân viên hoặc quản lý gửi phản hồi công khai, đồng bộ cho cả phiếu gốc và các phiếu đã gộp
            if (authorRole != Role.CUSTOMER && !internalNote) {
                for (Feedback peer : findLinkedMergeGroupPeers(feedback)) {
                    peer.markFirstResponse(now);
                    if (isSolution) {
                        peer.setResolutionSummary(solution);
                    }
                    peer.setUpdatedAt(now);
                    feedbackRepository.save(peer);
                    feedbackResponseRepository.save(new FeedbackResponse(
                            null, peer.getId(), authorId, authorRole, storedContent, false, isSolution, now
                    ));
                }
            }
        }

        return toDto(feedback, List.of());
    }

    // 11. UC-11: Đổi trạng thái phiếu
    @Transactional
    public FeedbackResponseDto changeStatus(Long id, AuthenticatedUser currentUser, Map<String, Object> body) {
        if (currentUser == null || currentUser.staffId() == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        Role changedByRole = parseRole(currentUser.role());
        Feedback feedback = findActiveFeedback(id);
        if (body == null || body.get("to_status") == null) {
            throw new BusinessException("to_status là bắt buộc");
        }
        FeedbackStatus target = parseFeedbackStatus(String.valueOf(body.get("to_status")));
        String note = body.get("note") != null ? trimToNull(String.valueOf(body.get("note"))) : null;

        FeedbackStatus oldStatus = feedback.getStatus();
        LocalDateTime now = LocalDateTime.now();
        feedback.changeStatus(target, now);
        Feedback saved = feedbackRepository.save(feedback);

        statusHistoryRepository.save(new StatusHistory(
                null, id, oldStatus, target, currentUser.staffId(), changedByRole, note, now
        ));
        List<Feedback> mergePeers = findLinkedMergeGroupPeers(saved);
        if (!mergePeers.isEmpty()) {
            String statusVi = statusLabelVi(target);
            String extraNote = note != null ? " Ghi chú: " + note : "";
            boolean showSolution = (target == FeedbackStatus.RESOLVED || target == FeedbackStatus.CLOSED)
                    && saved.getResolutionSummary() != null && !saved.getResolutionSummary().isBlank();
            String solText = showSolution ? "\n[Giải pháp]: " + saved.getResolutionSummary() : "";

            savePublicNotificationResponse(saved.getId(), currentUser.staffId(), changedByRole,
                    "Trạng thái xử lý đã được cập nhật sang: " + statusVi + "." + extraNote + solText,
                    showSolution, now);
            for (Feedback peer : mergePeers) {
                if (target == FeedbackStatus.RESOLVED) {
                    peer.setResolvedAt(now);
                } else if (target == FeedbackStatus.CLOSED) {
                    peer.setClosedAt(now);
                }
                if (saved.getResolutionSummary() != null && !saved.getResolutionSummary().isBlank()) {
                    peer.setResolutionSummary(saved.getResolutionSummary());
                }
                peer.setUpdatedAt(now);
                feedbackRepository.save(peer);
                statusHistoryRepository.save(new StatusHistory(
                        null, peer.getId(), oldStatus, target, currentUser.staffId(), changedByRole,
                        "Phiếu gốc " + saved.getCode() + " chuyển sang " + statusVi + (note != null ? " · " + note : ""),
                        now
                ));
                savePublicNotificationResponse(peer.getId(), currentUser.staffId(), changedByRole,
                        "Phiếu gốc " + saved.getCode() + " đã được cập nhật trạng thái: " + statusVi + "." + extraNote + solText,
                        showSolution, now);
            }
        }
        if (auditService != null) {
            auditService.recordCurrentActor("CHANGE_STATUS", "feedback:" + id, "SUCCESS",
                    oldStatus + " -> " + target);
        }
        return toDto(saved, List.of());
    }

    // 12. UC-12: Chuyển cấp lên Quản lý
    @Transactional
    public FeedbackResponseDto escalateFeedback(Long id, Long staffId, Map<String, Object> body) {
        if (staffId == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        Feedback feedback = findActiveFeedback(id);
        if (feedback.getStatus() == FeedbackStatus.CLOSED) {
            throw new BusinessException("Phiếu đã đóng, không thể chuyển cấp");
        }
        String reason = body != null && body.get("reason") != null ? trimToNull(String.valueOf(body.get("reason"))) : null;
        if (reason == null || reason.length() < 5) {
            throw new BusinessException("Lý do chuyển cấp tối thiểu 5 ký tự");
        }

        LocalDateTime now = LocalDateTime.now();
        feedback.setEscalated(true);
        feedback.setEscalationLevel(feedback.getEscalationLevel() + 1);
        feedback.setUpdatedAt(now);
        Feedback saved = feedbackRepository.save(feedback);

        Long managerId = null;
        if (staffRepository != null) {
            managerId = staffRepository.findByRoleAndActiveTrue(Role.CS_MANAGER)
                    .stream()
                    .map(Staff::getId)
                    .findFirst()
                    .orElse(null);
        }
        if (escalationHistoryRepository != null) {
            escalationHistoryRepository.save(new EscalationHistory(
                    null, id, staffId, managerId, EscalationReason.MANUAL,
                    saved.getEscalationLevel(), reason, now, false
            ));
        }
        return toDto(saved, List.of());
    }

    // 13. BR-11: Quản lý phê duyệt / từ chối phương án (Critical)
    @Transactional
    public FeedbackResponseDto approveFeedback(Long id, Long managerId, Map<String, Object> body) {
        if (managerId == null) {
            throw new ForbiddenException("Chỉ Quản lý mới có quyền phê duyệt");
        }
        Feedback feedback = findActiveFeedback(id);
        if (feedback.getStatus() != FeedbackStatus.PENDING_APPROVAL) {
            throw new BusinessException("Phiếu không ở trạng thái Chờ duyệt");
        }
        String decision = body != null && body.get("decision") != null
                ? String.valueOf(body.get("decision")).trim().toLowerCase(Locale.ROOT)
                : "";
        String reason = body != null && body.get("reason") != null ? trimToNull(String.valueOf(body.get("reason"))) : null;
        LocalDateTime now = LocalDateTime.now();

        if ("approve".equals(decision)) {
            feedback.approveByManager(managerId, now);
            feedback.changeStatus(FeedbackStatus.RESOLVED, now);
            statusHistoryRepository.save(new StatusHistory(
                    null, id, FeedbackStatus.PENDING_APPROVAL, FeedbackStatus.RESOLVED,
                    managerId, Role.CS_MANAGER, reason != null ? reason : "Quản lý đã phê duyệt phương án", now
            ));
        } else if ("reject".equals(decision)) {
            if (reason == null) {
                throw new BusinessException("Bắt buộc nhập lý do khi từ chối phương án");
            }
            feedback.changeStatus(FeedbackStatus.IN_PROGRESS, now);
            statusHistoryRepository.save(new StatusHistory(
                    null, id, FeedbackStatus.PENDING_APPROVAL, FeedbackStatus.IN_PROGRESS,
                    managerId, Role.CS_MANAGER, "Từ chối phương án: " + reason, now
            ));
        } else {
            throw new BusinessException("decision phải là 'approve' hoặc 'reject'");
        }

        Feedback saved = feedbackRepository.save(feedback);
        List<Feedback> mergePeers = findLinkedMergeGroupPeers(saved);
        if (!mergePeers.isEmpty()) {
            if ("approve".equals(decision)) {
                boolean hasSol = saved.getResolutionSummary() != null && !saved.getResolutionSummary().isBlank();
                String solText = hasSol ? "\n[Giải pháp]: " + saved.getResolutionSummary() : "";
                String extraReason = reason != null ? " Ghi chú: " + reason : "";
                savePublicNotificationResponse(saved.getId(), managerId, Role.CS_MANAGER,
                        "Quản lý đã phê duyệt phương án và giải quyết phiếu." + extraReason + solText, hasSol, now);
                for (Feedback peer : mergePeers) {
                    if (hasSol) {
                        peer.setResolutionSummary(saved.getResolutionSummary());
                    }
                    peer.setResolvedAt(now);
                    peer.setUpdatedAt(now);
                    feedbackRepository.save(peer);
                    statusHistoryRepository.save(new StatusHistory(
                            null, peer.getId(), peer.getStatus(), FeedbackStatus.RESOLVED, managerId, Role.CS_MANAGER,
                            "Phiếu gốc " + saved.getCode() + " đã được Quản lý phê duyệt phương án và giải quyết", now
                    ));
                    savePublicNotificationResponse(peer.getId(), managerId, Role.CS_MANAGER,
                            "Phiếu gốc " + saved.getCode() + " đã được Quản lý phê duyệt phương án và giải quyết." + extraReason + solText,
                            hasSol, now);
                }
            } else {
                for (Feedback peer : mergePeers) {
                    peer.setUpdatedAt(now);
                    feedbackRepository.save(peer);
                    statusHistoryRepository.save(new StatusHistory(
                            null, peer.getId(), peer.getStatus(), FeedbackStatus.IN_PROGRESS, managerId, Role.CS_MANAGER,
                            "Phiếu gốc " + saved.getCode() + ": Quản lý yêu cầu bộ phận điều chỉnh lại phương án xử lý", now
                    ));
                }
            }
        }
        if (auditService != null) {
            String action = "approve".equals(decision) ? "APPROVE_FEEDBACK" : "REJECT_FEEDBACK";
            auditService.recordCurrentActor(action, "feedback:" + id, "SUCCESS", reason);
        }
        return toDto(saved, List.of());
    }

    // 14. SC-11: Cư dân đánh giá mức hài lòng
    @Transactional
    public FeedbackResponseDto rateFeedback(Long id, Long customerId, Map<String, Object> body) {
        if (customerId == null) {
            throw new ForbiddenException("Tài khoản không phải cư dân");
        }
        Feedback feedback = findActiveFeedback(id);
        if (!Objects.equals(feedback.getCustomerId(), customerId)) {
            throw new ForbiddenException("Bạn không có quyền đánh giá phiếu này");
        }
        if (!feedback.canBeRated()) {
            throw new BusinessException("Chỉ được đánh giá sau khi phiếu đã có kết quả xử lý");
        }
        if (satisfactionRatingRepository != null && satisfactionRatingRepository.existsByFeedbackId(id)) {
            throw new BusinessException("Phiếu này đã được đánh giá rồi");
        }
        int stars = body != null && body.get("stars") instanceof Number n ? n.intValue() : 0;
        if (stars < 1 || stars > 5) {
            throw new BusinessException("Số sao đánh giá phải từ 1 đến 5");
        }
        String comment = body != null && body.get("comment") != null ? trimToNull(String.valueOf(body.get("comment"))) : null;
        if (satisfactionRatingRepository != null) {
            satisfactionRatingRepository.save(new SatisfactionRating(
                    null, id, customerId, stars, comment, LocalDateTime.now(), false, 1.0
            ));
        }
        return toDto(feedback, List.of());
    }

    // 15. SC-11: Cư dân mở lại phiếu (xử lý lại như phiếu mới, tối đa 3 lần; lần 3 tự động chuyển cấp lên Quản lý)
    @Transactional
    public FeedbackResponseDto reopenFeedback(Long id, Long customerId, Map<String, Object> body) {
        if (customerId == null) {
            throw new ForbiddenException("Tài khoản không phải cư dân");
        }
        Feedback feedback = findActiveFeedback(id);
        if (!Objects.equals(feedback.getCustomerId(), customerId)) {
            throw new ForbiddenException("Bạn không có quyền mở lại phiếu này");
        }
        if (feedback.getStatus() != FeedbackStatus.RESOLVED && feedback.getStatus() != FeedbackStatus.CLOSED) {
            throw new BusinessException("Chỉ có thể mở lại phiếu đã giải quyết hoặc đã đóng");
        }
        String reason = body != null && body.get("reason") != null ? trimToNull(String.valueOf(body.get("reason"))) : null;
        if (reason == null || reason.length() < 5) {
            throw new BusinessException("Vui lòng nêu lý do mở lại (tối thiểu 5 ký tự)");
        }

        FeedbackStatus oldStatus = feedback.getStatus();
        LocalDateTime now = LocalDateTime.now();

        // Đóng phân công cũ (nếu còn) để xử lý lại từ đầu như phiếu mới
        if (feedbackAssignmentRepository != null) {
            feedbackAssignmentRepository.findByFeedbackIdAndActiveTrue(id).ifPresent(prev -> {
                prev.setActive(false);
                feedbackAssignmentRepository.save(prev);
            });
        }

        feedback.changeStatus(FeedbackStatus.REOPENED, now);

        // Lần mở lại thứ 3 (MAX_REOPEN) -> tự động chuyển cấp lên Quản lý (CS_MANAGER)
        boolean autoEscalated = false;
        if (feedback.getReopenCount() >= Feedback.MAX_REOPEN) {
            feedback.setEscalated(true);
            feedback.setEscalationLevel(feedback.getEscalationLevel() + 1);
            autoEscalated = true;
        }

        Feedback saved = feedbackRepository.save(feedback);

        if (autoEscalated && escalationHistoryRepository != null) {
            Long managerId = null;
            if (staffRepository != null) {
                managerId = staffRepository.findByRoleAndActiveTrue(Role.CS_MANAGER)
                        .stream()
                        .map(Staff::getId)
                        .findFirst()
                        .orElse(null);
            }
            escalationHistoryRepository.save(new EscalationHistory(
                    null,
                    saved.getId(),
                    null,
                    managerId,
                    EscalationReason.REPEATED_REOPEN,
                    saved.getEscalationLevel(),
                    "Mở lại lần thứ " + saved.getReopenCount() + "/" + Feedback.MAX_REOPEN
                            + " — tự động chuyển lên Quản lý xử lý. Lý do: " + reason,
                    now,
                    true
            ));
        }

        String historyNote = autoEscalated
                ? "Mở lại lần " + saved.getReopenCount() + "/" + Feedback.MAX_REOPEN
                        + " (tự động chuyển lên Quản lý xử lý): " + reason
                : "Mở lại lần " + saved.getReopenCount() + "/" + Feedback.MAX_REOPEN + ": " + reason;
        statusHistoryRepository.save(new StatusHistory(
                null, id, oldStatus, FeedbackStatus.REOPENED, customerId, Role.CUSTOMER, historyNote, now
        ));
        return toDto(saved, List.of());
    }

    // 16. UC-10: Danh sách việc được giao cho nhân viên bộ phận
    public List<Map<String, Object>> listMyAssignments(AuthenticatedUser currentUser) {
        if (currentUser == null || currentUser.staffId() == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        if (feedbackAssignmentRepository == null) {
            return List.of();
        }
        Department myDept = staffRepository != null
                ? staffRepository.findById(currentUser.staffId()).map(Staff::getDepartment).orElse(null)
                : null;
        List<FeedbackAssignment> items = myDept != null
                ? feedbackAssignmentRepository.findByDepartmentOrderByAssignedAtDesc(myDept)
                : feedbackAssignmentRepository.findByStaffIdAndActiveTrue(currentUser.staffId());
        return items.stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.getId());
            m.put("feedback_id", a.getFeedbackId());
            m.put("staff_id", a.getStaffId());
            m.put("department", a.getDepartment() != null ? a.getDepartment().name() : null);
            m.put("department_name", departmentLabel(a.getDepartment()));
            m.put("due_at", a.getDueAt());
            m.put("assigned_at", a.getAssignedAt());
            m.put("status", a.isActive() ? "Open" : "Done");
            m.put("result_note", a.getNote());
            feedbackRepository.findByIdAndDeletedAtIsNull(a.getFeedbackId()).ifPresent(f -> {
                m.put("solution", f.getResolutionSummary());
                Map<String, Object> complaint = new LinkedHashMap<>();
                complaint.put("id", f.getId());
                complaint.put("tracking_code", f.getCode());
                complaint.put("title", f.getTitle());
                complaint.put("description", f.getContent());
                complaint.put("location", f.getLocation() != null ? f.getLocation() : f.getApartmentCode());
                complaint.put("service", f.getServiceName() != null ? f.getServiceName() : "Khác");
                complaint.put("priority", toFePriority(f.getPriority()));
                complaint.put("status", toFeStatus(f.getStatus()));
                complaint.put("attachments", List.of());
                m.put("complaint", complaint);
            });
            return m;
        }).toList();
    }

    private String toFePriority(Priority p) {
        if (p == null || p == Priority.NORMAL) return "Medium";
        return switch (p) {
            case LOW -> "Low";
            case HIGH -> "High";
            case CRITICAL -> "Critical";
            default -> "Medium";
        };
    }

    private String toFeStatus(FeedbackStatus s) {
        if (s == null) return "New";
        return switch (s) {
            case NEW -> "New";
            case ASSIGNED -> "Assigned";
            case IN_PROGRESS -> "InProgress";
            case WAITING_INFO -> "WaitingInfo";
            case PENDING_APPROVAL -> "PendingApproval";
            case RESOLVED -> "Resolved";
            case REOPENED -> "Reopened";
            case CLOSED -> "Closed";
            case REJECTED -> "Rejected";
            case MERGED -> "Merged";
        };
    }

    // 17. UC-10: Nhân viên bộ phận gửi kết quả điều tra & đề xuất giải pháp
    @Transactional
    public FeedbackResponseDto submitAssignmentResult(Long assignmentId, AuthenticatedUser currentUser, Map<String, Object> body) {
        if (currentUser == null || currentUser.staffId() == null) {
            throw new ForbiddenException("Tài khoản không phải nhân viên");
        }
        if (feedbackAssignmentRepository == null) {
            throw new BusinessException("Hệ thống chưa cấu hình repository phân công");
        }
        FeedbackAssignment assignment = feedbackAssignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy phân công với ID: " + assignmentId));

        String resultNote = body != null && body.get("result_note") != null ? trimToNull(String.valueOf(body.get("result_note"))) : null;
        String solution = body != null && body.get("solution") != null ? trimToNull(String.valueOf(body.get("solution"))) : null;
        if (resultNote == null || resultNote.length() < 10) {
            throw new BusinessException("Kết quả điều tra tối thiểu 10 ký tự");
        }
        if (solution == null || solution.length() < 5) {
            throw new BusinessException("Đề xuất giải pháp tối thiểu 5 ký tự");
        }

        LocalDateTime now = LocalDateTime.now();
        assignment.setNote(resultNote);
        assignment.setActive(false);
        feedbackAssignmentRepository.save(assignment);

        Feedback feedback = findActiveFeedback(assignment.getFeedbackId());
        feedback.setResolutionSummary(solution);
        feedback.setUpdatedAt(now);

        Role staffRole = parseRole(currentUser.role());
        if (feedback.isRequiresManagerApproval()) {
            if (feedback.getStatus() == FeedbackStatus.ASSIGNED) {
                feedback.changeStatus(FeedbackStatus.IN_PROGRESS, now);
            }
            if (feedback.getStatus() == FeedbackStatus.IN_PROGRESS) {
                feedback.changeStatus(FeedbackStatus.PENDING_APPROVAL, now);
                statusHistoryRepository.save(new StatusHistory(
                        null, feedback.getId(), FeedbackStatus.IN_PROGRESS, FeedbackStatus.PENDING_APPROVAL,
                        currentUser.staffId(), staffRole, "Bộ phận gửi phương án chờ Quản lý duyệt", now
                ));
            }
        } else if (feedback.getStatus() == FeedbackStatus.ASSIGNED || feedback.getStatus() == FeedbackStatus.REOPENED) {
            FeedbackStatus old = feedback.getStatus();
            feedback.changeStatus(FeedbackStatus.IN_PROGRESS, now);
            statusHistoryRepository.save(new StatusHistory(
                    null, feedback.getId(), old, FeedbackStatus.IN_PROGRESS,
                    currentUser.staffId(), staffRole, "Bộ phận đã gửi kết quả điều tra", now
            ));
        }
        feedbackRepository.save(feedback);

        if (feedbackResponseRepository != null) {
            feedbackResponseRepository.save(new FeedbackResponse(
                    null, feedback.getId(), currentUser.staffId(), staffRole,
                    resultNote + "\n[Giải pháp]: " + solution, true, true, now
            ));
        }

        List<Feedback> mergePeers = findLinkedMergeGroupPeers(feedback);
        if (!mergePeers.isEmpty()) {
            FeedbackStatus targetStatus = feedback.isRequiresManagerApproval()
                    ? FeedbackStatus.PENDING_APPROVAL
                    : FeedbackStatus.IN_PROGRESS;
            String origMsg = feedback.isRequiresManagerApproval()
                    ? "Bộ phận xử lý đã gửi phương án, đang chờ Quản lý phê duyệt."
                    : "Bộ phận xử lý đã cập nhật kết quả kiểm tra và đề xuất giải pháp xử lý.";
            String peerMsg = "Phiếu gốc " + feedback.getCode() + ": " + origMsg;

            savePublicNotificationResponse(feedback.getId(), currentUser.staffId(), staffRole, origMsg, false, now);
            for (Feedback peer : mergePeers) {
                if (!feedback.isRequiresManagerApproval()) {
                    peer.setResolutionSummary(solution);
                }
                peer.setUpdatedAt(now);
                feedbackRepository.save(peer);
                statusHistoryRepository.save(new StatusHistory(
                        null, peer.getId(), peer.getStatus(), targetStatus,
                        currentUser.staffId(), staffRole, peerMsg, now
                ));
                savePublicNotificationResponse(peer.getId(), currentUser.staffId(), staffRole, peerMsg, false, now);
            }
        }

        return toDto(feedback, List.of());
    }

    private Role parseRole(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ForbiddenException("Không xác định được vai trò");
        }
        try {
            return Role.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ForbiddenException("Vai trò không hợp lệ: " + raw);
        }
    }

    private Feedback findActiveFeedback(Long id) {
        return feedbackRepository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy phiếu với ID: " + id));
    }

    private FeedbackType parseFeedbackType(String raw) {
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return FeedbackType.valueOf(norm);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Loại phản hồi không hợp lệ: " + raw);
        }
    }

    private Priority parsePriority(String raw) {
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        if ("MEDIUM".equals(norm)) {
            return Priority.NORMAL;
        }
        try {
            return Priority.valueOf(norm);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Mức ưu tiên không hợp lệ: " + raw);
        }
    }

    private FeedbackStatus parseFeedbackStatus(String raw) {
        String norm = raw.trim();
        return switch (norm.toUpperCase(Locale.ROOT)) {
            case "NEW" -> FeedbackStatus.NEW;
            case "ASSIGNED" -> FeedbackStatus.ASSIGNED;
            case "INPROGRESS", "IN_PROGRESS" -> FeedbackStatus.IN_PROGRESS;
            case "WAITINGINFO", "WAITING_INFO" -> FeedbackStatus.WAITING_INFO;
            case "PENDINGAPPROVAL", "PENDING_APPROVAL" -> FeedbackStatus.PENDING_APPROVAL;
            case "RESOLVED" -> FeedbackStatus.RESOLVED;
            case "REOPENED" -> FeedbackStatus.REOPENED;
            case "CLOSED" -> FeedbackStatus.CLOSED;
            case "REJECTED" -> FeedbackStatus.REJECTED;
            case "MERGED" -> FeedbackStatus.MERGED;
            default -> throw new BusinessException("Trạng thái không hợp lệ: " + raw);
        };
    }

    private Department parseDepartment(Object raw) {
        String val = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        return switch (val) {
            case "1", "CSKH", "CUSTOMER_SERVICE" -> Department.CUSTOMER_SERVICE;
            case "2", "KY_THUAT", "TECHNICAL" -> Department.TECHNICAL;
            case "3", "VE_SINH", "CLEANING" -> Department.CLEANING;
            case "4", "AN_NINH", "SECURITY" -> Department.SECURITY;
            case "5", "KE_TOAN", "ACCOUNTING" -> Department.ACCOUNTING;
            default -> {
                try {
                    yield Department.valueOf(val);
                } catch (IllegalArgumentException e) {
                    throw new BusinessException("Bộ phận không hợp lệ: " + raw);
                }
            }
        };
    }

    private String departmentLabel(Department d) {
        if (d == null) return "–";
        return switch (d) {
            case CUSTOMER_SERVICE -> "Chăm sóc khách hàng";
            case TECHNICAL -> "Kỹ thuật";
            case CLEANING -> "Vệ sinh";
            case SECURITY -> "An ninh";
            case ACCOUNTING -> "Kế toán";
        };
    }

    private LocalDateTime parseDateTime(Object raw, LocalDateTime fallback) {
        if (raw == null) return fallback;
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) return fallback;
        try {
            return OffsetDateTime.parse(s).toLocalDateTime();
        } catch (Exception ignored) {
            try {
                return LocalDateTime.parse(s);
            } catch (Exception e) {
                return fallback;
            }
        }
    }

    private void validateCreateRequest(CreateFeedbackRequestDto request) {
        if (request == null) {
            throw new BusinessException("Dữ liệu yêu cầu không được rỗng");
        }
        if (request.type() == null) {
            throw new BusinessException("type là bắt buộc");
        }
        if (request.title() == null || request.title().isBlank()) {
            throw new BusinessException("title không được để trống");
        }
        if (request.content() == null || request.content().isBlank()) {
            throw new BusinessException("content không được để trống");
        }
    }

    private String generateDailyCode(LocalDateTime now) {
        LocalDateTime startOfDay = now.toLocalDate().atStartOfDay();
        LocalDateTime endOfDay = startOfDay.plusDays(1);
        long seq = feedbackRepository.countByCreatedAtBetween(startOfDay, endOfDay) + 1;
        String datePart = now.format(CODE_DATE_FORMAT);

        String code = String.format("FB-%s-%04d", datePart, seq);
        while (feedbackRepository.existsByCode(code)) {
            seq++;
            code = String.format("FB-%s-%04d", datePart, seq);
        }
        return code;
    }

    private AutoClassifyResult autoClassify(String title, String content) {
        List<FeedbackCategory> activeCategories = feedbackCategoryRepository.findByActiveTrue();
        if (activeCategories.isEmpty()) {
            return null;
        }

        String searchableText = (title + " " + content).toLowerCase(Locale.ROOT);
        FeedbackCategory bestCategory = null;
        int bestMatched = 0;
        double bestConfidence = 0.0;

        for (FeedbackCategory category : activeCategories) {
            List<String> keywords = category.getKeywords();
            if (keywords == null || keywords.isEmpty()) {
                continue;
            }

            int validKeywords = 0;
            int matched = 0;
            for (String kw : keywords) {
                if (kw == null || kw.isBlank()) {
                    continue;
                }
                validKeywords++;
                if (searchableText.contains(kw.trim().toLowerCase(Locale.ROOT))) {
                    matched++;
                }
            }

            if (matched > 0 && validKeywords > 0) {
                double confidence = (double) matched / validKeywords;
                if (matched > bestMatched || (matched == bestMatched && confidence > bestConfidence)) {
                    bestCategory = category;
                    bestMatched = matched;
                    bestConfidence = confidence;
                }
            }
        }

        if (bestCategory == null) {
            return null;
        }
        double roundedConfidence = Math.round(bestConfidence * 100.0) / 100.0;
        return new AutoClassifyResult(bestCategory, roundedConfidence);
    }

    private Priority resolvePriority(boolean simpleFlow, FeedbackCategory chosenCategory) {
        if (chosenCategory != null && chosenCategory.getDefaultPriority() != null) {
            return chosenCategory.getDefaultPriority();
        }
        return simpleFlow ? Priority.LOW : Priority.NORMAL;
    }

    private List<Long> findSuspectedDuplicateIds(Feedback feedback, LocalDateTime now) {
        if (feedback == null || (feedback.getStatus() != null && feedback.getStatus().isFinal())) {
            return List.of();
        }
        Duration window = Duration.ofHours(duplicateWindowHours);
        LocalDateTime ref = feedback.getCreatedAt() != null ? feedback.getCreatedAt() : now;
        List<Feedback> candidates = feedbackRepository.findOpenCandidatesInWindow(
                ref.minus(window),
                ref.plus(window),
                FINAL_STATUSES
        );
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        return candidates.stream()
                .filter(candidate -> feedback.isPossibleDuplicateOf(candidate, window))
                .map(Feedback::getId)
                .toList();
    }

    private List<Feedback> findLinkedMergeGroupPeers(Feedback feedback) {
        // Phiếu đã mở lại (reopenCount > 0) được xử lý độc lập như phiếu mới, không đồng bộ theo nhóm gộp
        if (feedback == null || feedback.getId() == null || feedback.getReopenCount() > 0) {
            return List.of();
        }
        Long rootId = feedback.getDuplicateOfId() != null ? feedback.getDuplicateOfId() : feedback.getId();
        List<Feedback> peers = new ArrayList<>();
        if (!Objects.equals(rootId, feedback.getId())) {
            feedbackRepository.findByIdAndDeletedAtIsNull(rootId).ifPresent(peers::add);
        }
        List<Feedback> children = feedbackRepository.findByDuplicateOfIdAndDeletedAtIsNull(rootId);
        if (children != null) {
            for (Feedback child : children) {
                if (!Objects.equals(child.getId(), feedback.getId())) {
                    peers.add(child);
                }
            }
        }
        return peers;
    }

    private void savePublicNotificationResponse(Long feedbackId,
                                                Long staffId,
                                                Role role,
                                                String content,
                                                boolean isSolution,
                                                LocalDateTime at) {
        if (feedbackResponseRepository == null || feedbackId == null || content == null || content.isBlank()) {
            return;
        }
        feedbackResponseRepository.save(new FeedbackResponse(
                null, feedbackId, staffId, role, content, false, isSolution, at
        ));
    }

    private Role resolveStaffRole(Long staffId) {
        if (staffId == null || staffRepository == null) {
            return Role.CS_STAFF;
        }
        return staffRepository.findById(staffId)
                .map(Staff::getRole)
                .orElse(Role.CS_STAFF);
    }

    private String statusLabelVi(FeedbackStatus status) {
        if (status == null) return "";
        return switch (status) {
            case NEW -> "Mới";
            case ASSIGNED -> "Đã phân công";
            case IN_PROGRESS -> "Đang xử lý";
            case WAITING_INFO -> "Chờ bổ sung";
            case PENDING_APPROVAL -> "Chờ duyệt";
            case RESOLVED -> "Đã giải quyết";
            case REOPENED -> "Mở lại";
            case CLOSED -> "Đã đóng";
            case REJECTED -> "Từ chối";
            case MERGED -> "Đã gộp";
        };
    }

    private String trimToNull(String value) {
        return InputSanitizer.sanitizeNullable(value);
    }

    private String normalizeText(String value) {
        return value == null ? null : value.trim();
    }

    // Hàm chuyển đổi Entity -> DTO
    private FeedbackResponseDto toDto(Feedback f, List<Long> suspectedDuplicateIds) {
        boolean isCustomer = false;
        try {
            AuthenticatedUser u = SecurityUtils.currentUser();
            isCustomer = u != null && "CUSTOMER".equalsIgnoreCase(u.role());
        } catch (Exception ignored) {
        }

        List<Map<String, Object>> responses = List.of();
        if (feedbackResponseRepository != null && f.getId() != null) {
            List<FeedbackResponse> rawResponses = isCustomer
                    ? feedbackResponseRepository.findByFeedbackIdAndInternalNoteFalseOrderByCreatedAtAsc(f.getId())
                    : feedbackResponseRepository.findByFeedbackIdOrderByCreatedAtAsc(f.getId());
            responses = rawResponses.stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.getId());
                m.put("author_id", r.getAuthorId());
                m.put("author_role", r.getAuthorRole() != null ? r.getAuthorRole().name() : null);
                m.put("content", r.getContent());
                m.put("is_internal", r.isInternalNote());
                m.put("is_solution", r.isSolution());
                m.put("created_at", r.getCreatedAt());
                return m;
            }).toList();
        }

        List<Map<String, Object>> assignments = List.of();
        if (feedbackAssignmentRepository != null && f.getId() != null) {
            assignments = feedbackAssignmentRepository.findByFeedbackIdOrderByAssignedAtDesc(f.getId())
                    .stream().map(a -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", a.getId());
                        m.put("feedback_id", a.getFeedbackId());
                        m.put("staff_id", a.getStaffId());
                        m.put("department", a.getDepartment() != null ? a.getDepartment().name() : null);
                        m.put("department_name", departmentLabel(a.getDepartment()));
                        m.put("due_at", a.getDueAt());
                        m.put("assigned_at", a.getAssignedAt());
                        m.put("status", a.isActive() ? "Open" : "Done");
                        m.put("result_note", a.getNote());
                        m.put("solution", f.getResolutionSummary());
                        return m;
                    }).toList();
        }

        List<Map<String, Object>> history = List.of();
        if (f.getId() != null) {
            history = statusHistoryRepository.findByFeedbackIdOrderByChangedAtAsc(f.getId())
                    .stream().map(h -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("action", h.getTo() != null ? h.getTo().name() : "Cập nhật");
                        m.put("from", h.getFrom() != null ? h.getFrom().name() : null);
                        m.put("to", h.getTo() != null ? h.getTo().name() : null);
                        m.put("at", h.getChangedAt());
                        m.put("by", h.getChangedByRole() != null ? h.getChangedByRole().name() : "Hệ thống");
                        m.put("note", h.getNote());
                        return m;
                    }).toList();
        }

        Map<String, Object> rating = null;
        if (satisfactionRatingRepository != null && f.getId() != null) {
            rating = satisfactionRatingRepository.findByFeedbackId(f.getId())
                    .map(r -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("stars", r.getStars());
                        m.put("comment", r.getComment());
                        m.put("created_at", r.getCreatedAt());
                        return m;
                    }).orElse(null);
        }

        Map<String, Object> approval = null;
        if (f.getApprovedAt() != null) {
            approval = new LinkedHashMap<>();
            approval.put("decision", "approved");
            approval.put("approved_by", f.getApprovedByManagerId());
            approval.put("approved_at", f.getApprovedAt());
        }

        return new FeedbackResponseDto(
                f.getId(),
                f.getCode(),
                f.getTitle(),
                f.getContent(),
                f.getType() != null ? f.getType().name() : null,
                f.getPriority() != null ? f.getPriority().name() : null,
                f.getStatus() != null ? f.getStatus().name() : null,
                f.getApartmentCode(),
                f.getLocation(),
                f.getServiceName(),
                f.getCustomerId(),
                f.getCategoryId(),
                f.getAutoCategoryId(),
                f.getClassifiedBy() != null ? f.getClassifiedBy().name() : null,
                f.getAutoConfidence(),
                f.getAssignedStaffId(),
                f.isAfterHours(),
                f.isMissingInfo(),
                f.isRequiresManagerApproval(),
                f.getDuplicateOfId(),
                f.getDuplicateCount(),
                suspectedDuplicateIds != null ? List.copyOf(suspectedDuplicateIds) : List.of(),
                f.getResponseDueAt(),
                f.getResolveDueAt(),
                f.getCreatedAt(),
                f.getUpdatedAt(),
                f.isEscalated(),
                f.getReopenCount(),
                f.getResolutionSummary(),
                responses,
                assignments,
                history,
                rating,
                approval
        );
    }
}
