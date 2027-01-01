package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.IdCardQueryRequest;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.entity.PatientArchiveSource;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.SearchMapper;

import java.util.List;

/** Only for exact card queries. A partial list could make an ambiguous stay appear unique. */
public final class ExactPatientLookup {
    private ExactPatientLookup() {}

    public static List<Patient> find(SearchMapper mapper, String idCard) {
        return checked(idCard, mapper::findBAHByIDCard);
    }

    public static List<PatientArchiveSource> findArchiveSources(SearchMapper mapper, String idCard) {
        return checked(idCard, mapper::findArchiveSourcesByIdCard);
    }

    private static <T extends Patient> List<T> checked(String idCard, java.util.function.Function<String,List<T>> query) {
        if (!IdCardQueryRequest.validFormat(idCard)) {
            throw new BusinessException(400, "身份证号格式不正确");
        }
        var rows = query.apply(idCard);
        if (rows == null || rows.stream().anyMatch(row -> row == null || !idCard.equals(row.getIdCard()))) {
            throw new BusinessException(409, "患者查询结果不一致，请重新核实");
        }
        return rows;
    }
}
