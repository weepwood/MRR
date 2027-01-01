package com.weepwood.imgapi.service;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.dto.req.PatientUpdateRequest;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.dto.resp.PatientResponse;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.utils.PaginationUtils;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.mapper.SearchMapper;
import org.springframework.stereotype.Service;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 患者信息维护服务。
 */
@Service
public class PatientService {

    private final SearchMapper searchMapper;

    private final MedicalAccess medicalAccess;

    public PatientService(SearchMapper searchMapper, MedicalAccess medicalAccess) {
        this.searchMapper = searchMapper;
        this.medicalAccess = medicalAccess;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<PatientResponse> listPatients(int page, int size, String keyword) {
        PaginationUtils.validatePageParams(page, size);
        String filter = normalizeText(keyword);
        int offset = PaginationUtils.calculateOffset(page, size);
        var rows = searchMapper.findPatientEditPage(offset, size, filter);
        long total = PaginationUtils.resolveTotal(page, size, rows.size(), () -> searchMapper.countAll(filter));
        return PageResult.of(rows.stream().map(PatientResponse::from).toList(), total, page, size);
    }

    public List<PatientResponse> findByBah(String bah) {
        return searchMapper.findPatientByBah(bah).stream().map(PatientResponse::from).toList();
    }

    public List<PatientResponse> findByIdCard(String idCard) {
        return ExactPatientLookup.find(searchMapper, idCard).stream().map(PatientResponse::from).toList();
    }

    public List<Patient> forExport(String keyword) {
        String normalizedKeyword = normalizeText(keyword);
        int exportLimit = 100000;
        int expectedCount = searchMapper.countAll(normalizedKeyword);
        if (expectedCount > exportLimit) {
            throw new BusinessException(413, "患者导出超过单次 100000 条上限，请缩小筛选范围");
        }
        List<Patient> patients = searchMapper.findAllPaginated(0, exportLimit + 1, normalizedKeyword);
        if (patients.size() > exportLimit) {
            throw new BusinessException(413, "患者导出超过单次 100000 条上限，请缩小筛选范围");
        }
        if (patients.size() != expectedCount) {
            throw new BusinessException(409, "导出时记录数量发生变化，请重新查询后重试");
        }
        return patients;
    }

    @Transactional
    public Patient update(Integer id, PatientUpdateRequest request) {
        // 与导入按相同顺序取锁。等待其他写事务提交后再检查权限、版本和登记冲突。
        if (searchMapper.hasIncompatiblePatientIsolation()) {
            throw new BusinessException(409, "无法在当前事务中复核患者登记，请使用 READ COMMITTED 事务重新修改");
        }
        searchMapper.lockPatientRegistrations();
        medicalAccess.requireCurrentWrite("record:edit");
        if (id == null || id <= 0) {
            throw new IllegalArgumentException("患者 ID 无效");
        }
        Patient existing = searchMapper.findPatientByIdForUpdate(id);
        if (existing == null) {
            return null;
        }
        if (existing.getArchiveId() != null) {
            throw new IllegalArgumentException("患者记录已关联病案，请通过数据治理流程修改");
        }

        if (request.getExpectedVersion() != null && !request.getExpectedVersion().equals(existing.getEditVersion())) {
            throw new BusinessException(409, "患者记录已变化，请重新查询并核对后再修改");
        }

        String bah = normalizeText(request.getBah());
        if (bah == null) {
            throw new IllegalArgumentException("病案号不能为空");
        }
        if (looksLikeScientificNotation(bah)) {
            throw new IllegalArgumentException("病案号疑似被表格软件转换为科学计数法");
        }

        String idCard = normalizeText(request.getIdCard());
        if (idCard != null && looksLikeScientificNotation(idCard)) {
            throw new IllegalArgumentException("身份证号疑似被表格软件转换为科学计数法");
        }

        Patient patient = new Patient();
        patient.setId(id);
        patient.setBah(bah);
        patient.setSjh(request.getSjh() == null ? existing.getSjh()
                : com.weepwood.imgapi.utils.MedicalRecordCodeUtils.normalizeSourceShelf(request.getSjh()));
        patient.setName(normalizeText(request.getName()));
        patient.setIdCard(idCard);
        patient.setRuyuan(request.getRuyuan());
        patient.setAdmissiontime(PatientAdmissionTime.normalize(request.getRuyuan(), normalizeText(request.getAdmissiontime())));
        patient.setDepartment(normalizeText(request.getDepartment()));
        patient.setBingqu(normalizeText(request.getBingqu()));
        patient.setChuangwei(normalizeText(request.getChuangwei()));

        var conflict = searchMapper.patientRegistrationConflict(patient);
        if (conflict == SearchMapper.RegistrationConflict.MISSING_SHELF) {
            throw new IllegalArgumentException("相同登记信息一方缺少上架号，可能重复，请核实来源");
        }
        if (conflict == SearchMapper.RegistrationConflict.DUPLICATE) {
            throw new IllegalArgumentException("保存后将与现有患者记录完全重复，请核对后再修改");
        }

        int updated = searchMapper.updatePatient(patient);
        if (updated != 1) {
            throw new BusinessException(409, "患者记录已变化，请重新查询后修改");
        }
        Patient saved = searchMapper.findPatientById(id);
        if (saved == null || !id.equals(saved.getId())) {
            throw new BusinessException("患者信息保存核验失败，请刷新后核对");
        }
        OperationChanges.patient(existing, saved);
        return saved;
    }

    private String normalizeText(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private boolean looksLikeScientificNotation(String value) {
        return value.matches("[+-]?\\d+(?:\\.\\d+)?[eE][+-]?\\d+");
    }
}
