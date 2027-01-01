package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.ArchiveSearchHistoryRequest;
import com.weepwood.imgapi.entity.ArchiveSearchHistory;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveSearchHistoryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class ArchiveSearchHistoryService {
    private final ArchiveSearchHistoryMapper mapper;

    public ArchiveSearchHistoryService(ArchiveSearchHistoryMapper mapper) {
        this.mapper = mapper;
    }

    public List<ArchiveSearchHistory> list(Long userId) {
        return mapper.findByUserId(requireOwner(userId));
    }

    public List<ArchiveSearchHistory> listPage(Long userId, Integer limit, LocalDateTime beforeSearchedAt, Long beforeId) {
        Long owner = requireOwner(userId);
        if (limit == null || limit < 1 || limit > 100
                || (beforeSearchedAt == null) != (beforeId == null)
                || (beforeId != null && beforeId <= 0)) {
            throw new IllegalArgumentException("查询历史分页参数无效");
        }
        return mapper.findPageByUserId(owner, limit, beforeSearchedAt, beforeId);
    }

    @Transactional
    public ArchiveSearchHistory create(Long userId, ArchiveSearchHistoryRequest request) {
        if (request == null || (isBlank(request.getBah()) && isBlank(request.getSjh()))) {
            throw new IllegalArgumentException("病案号和上架号不能同时为空");
        }
        ArchiveSearchHistory history = new ArchiveSearchHistory();
        history.setUserId(requireOwner(userId));
        history.setBah(request.getBah());
        history.setSjh(request.getSjh());
        history.setSuccess(request.isSuccess());
        history.setImageCount(Math.max(0, request.getImageCount() == null ? 0 : request.getImageCount()));
        history.setQueryCount(request.isSuccess() ? Math.max(1, request.getQueryCount() == null ? 1 : request.getQueryCount()) : 0);
        history.setFailureReason(ArchiveSearchHistory.safeFailureReason(request.isSuccess()));
        history.setFavorite(request.isFavorite());
        history.setSearchedAt(request.getSearchedAt() == null ? LocalDateTime.now() : request.getSearchedAt());
        if (mapper.insert(history) != 1 || history.getId() == null || history.getId() <= 0) {
            throw new BusinessException(409, "查询历史保存未确认，请刷新后核对");
        }
        return history;
    }

    public boolean updateFavorite(Long userId, Long id, boolean favorite) {
        return mapper.updateFavorite(id, requireOwner(userId), favorite) > 0;
    }

    private Long requireOwner(Long userId) {
        if (userId == null) { throw new IllegalStateException("未登录或会话已失效"); }
        return userId;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
