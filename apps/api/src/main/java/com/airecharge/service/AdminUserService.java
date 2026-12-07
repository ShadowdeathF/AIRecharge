package com.airecharge.service;

import com.airecharge.common.PageResult;

import java.util.UUID;

public interface AdminUserService {

    PageResult<?> listUsers(String keyword, int page, int pageSize);

    void toggleUser(UUID id, int isDeleted);
}
