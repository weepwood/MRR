package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.req.PatientUpdateRequest;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.PatientService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PatientService 患者编辑服务测试")
class PatientServiceTest {

    @Mock
    private SearchMapper searchMapper;

    @Mock
    private com.weepwood.imgapi.security.MedicalAccess medicalAccess;

    @InjectMocks
    private PatientService patientService;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"2025-02-29 09:30", "2026-04-31 08:30:00", "2026-01-01 24:00"})
    void invalidTimesCannotBeSilentlyAdjusted(String value) {
        var request = new PatientUpdateRequest();
        request.setBah("00007210");
        request.setAdmissiontime(value);
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(new Patient());
        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("入院时间");
        verify(searchMapper, never()).updatePatient(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"missing", "wrongId", "multiple"})
    void invalidWriteReceiptDoesNotReturnSuccess(String mode) {
        var request = new PatientUpdateRequest();
        request.setBah("00007210");
        var other = new Patient();
        other.setId(8);
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(new Patient());
        when(searchMapper.updatePatient(any())).thenReturn("multiple".equals(mode) ? 2 : 1);
        if (!"multiple".equals(mode)) {
            when(searchMapper.findPatientById(7)).thenReturn("missing".equals(mode) ? null : other);
        }
        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"9:08", "22:11:12", "09:11:12.123"})
    void preserveLegacyClockOnlyWithAdmissionDate(String clock) {
        var request = new PatientUpdateRequest();
        request.setBah("00007210");
        request.setAdmissiontime(clock);
        var existing = new Patient();
        existing.setId(7);
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);
        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("入院日期");
        verify(searchMapper, never()).updatePatient(any());

        request.setRuyuan(LocalDate.of(2026, 1, 1));
        when(searchMapper.updatePatient(any(Patient.class))).thenReturn(1);
        when(searchMapper.findPatientById(7)).thenReturn(existing);
        patientService.update(7, request);
        ArgumentCaptor<Patient> write = ArgumentCaptor.forClass(Patient.class);
        verify(searchMapper).updatePatient(write.capture());
        assertThat(write.getValue().getAdmissiontime()).isEqualTo(clock);
        assertThat(write.getValue().getRuyuan()).isEqualTo(request.getRuyuan());
    }

    @Test
    @DisplayName("按记录 ID 更新患者并清理空白字段")
    void updatesPatientById() {
        Patient existing = new Patient();
        existing.setId(7);
        Patient updated = new Patient();
        updated.setId(7);
        updated.setBah("00789508");
        updated.setName("张三");

        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah(" 789508 ");
        request.setName(" 张三 ");
        request.setIdCard(" ");
        request.setRuyuan(LocalDate.of(2026, 7, 22));
        request.setAdmissiontime("2026-07-22 08:30");
        request.setDepartment(" 内科 ");
        request.setBingqu("一病区");
        request.setChuangwei("12A");

        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);
        when(searchMapper.findPatientById(7)).thenReturn(updated);
        when(searchMapper.updatePatient(any(Patient.class))).thenReturn(1);

        Patient result = patientService.update(7, request);

        ArgumentCaptor<Patient> captor = ArgumentCaptor.forClass(Patient.class);
        verify(searchMapper).updatePatient(captor.capture());
        Patient saved = captor.getValue();
        assertThat(saved.getBah()).isEqualTo("789508");
        assertThat(saved.getName()).isEqualTo("张三");
        assertThat(saved.getIdCard()).isNull();
        assertThat(saved.getAdmissiontime()).isEqualTo("2026-07-22 08:30:00");
        assertThat(saved.getDepartment()).isEqualTo("内科");
        assertThat(result).isSameAs(updated);
    }

    @Test
    @DisplayName("患者不存在时不执行更新")
    void returnsNullWhenPatientDoesNotExist() {
        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah("00789508");
        when(searchMapper.findPatientByIdForUpdate(99)).thenReturn(null);

        assertThat(patientService.update(99, request)).isNull();
        verify(searchMapper, never()).updatePatient(any(Patient.class));
    }

    @Test
    @DisplayName("拒绝无法解析的入院时间")
    void rejectsInvalidAdmissionTime() {
        Patient existing = new Patient();
        existing.setId(7);
        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah("00789508");
        request.setAdmissiontime("2026-99-99");
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);

        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("入院时间");
    }

    @Test
    @DisplayName("拒绝保存为完全重复的患者记录")
    void rejectsDuplicatePatient() {
        Patient existing = new Patient();
        existing.setId(7);
        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah("00789508");
        request.setName("张三");
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);
        when(searchMapper.patientRegistrationConflict(any(Patient.class)))
                .thenReturn(SearchMapper.RegistrationConflict.DUPLICATE);

        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("完全重复");
        verify(searchMapper, never()).updatePatient(any(Patient.class));
    }

    @Test
    void omittedShelfPreservesSourceAndExplicitBlankClearsIt() {
        Patient existing = new Patient();
        existing.setId(7);
        existing.setSjh("000456");
        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah("10000001");
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);
        when(searchMapper.updatePatient(any(Patient.class))).thenReturn(1);
        when(searchMapper.findPatientById(7)).thenReturn(existing);
        patientService.update(7, request);
        request.setSjh("");
        patientService.update(7, request);
        ArgumentCaptor<Patient> captor = ArgumentCaptor.forClass(Patient.class);
        verify(searchMapper, org.mockito.Mockito.times(2)).updatePatient(captor.capture());
        assertThat(captor.getAllValues()).extracting(Patient::getSjh).containsExactly("000456", null);
    }

    @Test
    void refusesOrdinaryEditingOfConfirmedLink() {
        Patient existing = new Patient();
        existing.setId(7);
        existing.setArchiveId(42L);
        PatientUpdateRequest request = new PatientUpdateRequest();
        request.setBah("10000001");
        when(searchMapper.findPatientByIdForUpdate(7)).thenReturn(existing);
        assertThatThrownBy(() -> patientService.update(7, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("关联");
        verify(searchMapper, never()).updatePatient(any(Patient.class));
    }

    @Test
    void patientDiagnosticStringOmitsSensitiveFields() {
        var patient = new com.weepwood.imgapi.entity.Patient();
        patient.setId(7);
        patient.setIdCard("synthetic-private-card");
        patient.setName("synthetic-private-name");
        patient.setBah("synthetic-private-record");
        patient.setDepartment("synthetic-private-department");
        patient.setBingqu("synthetic-private-ward");
        patient.setChuangwei("synthetic-private-bed");
        patient.setAdmissiontime("synthetic-private-time");
        assertThat(patient.toString()).contains("7").doesNotContain("synthetic-private");
        assertThat(patient.getIdCard()).isEqualTo("synthetic-private-card");
    }
}
