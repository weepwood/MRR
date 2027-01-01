package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.IdCardArchiveSearchResponse;
import com.weepwood.imgapi.entity.Patient;

import java.util.List;

public interface SearchService {
    // 根据身份证号获取该身份证号对应的病案号列表
    List<Patient> getBAHByID(String ID);

    // 根据身份证号获取可唯一定位影像档案袋的病案列表
    List<IdCardArchiveSearchResponse.ArchiveCase> getArchiveCasesByID(String idCard);

    com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse getPatientByArchive(long archiveId, String bah, String sjh);

    /** Internal source trace; do not expose this observation as an HTTP response. */
    com.weepwood.imgapi.entity.PatientReadObservation observePatientByArchive(long archiveId, String bah, String sjh);

    // 根据病案号获取患者信息
    List<Patient> getPatientByBah(String bah);
}
