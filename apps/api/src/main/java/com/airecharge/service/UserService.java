package com.airecharge.service;

import com.airecharge.common.PageResult;
import com.airecharge.model.request.ChangePasswordRequest;
import com.airecharge.model.response.UserProfileResponse;

import java.util.UUID;

public interface UserService {

    UserProfileResponse getProfile(UUID userId);

    void changePassword(UUID userId, ChangePasswordRequest request);

    PageResult<?> getOrders(UUID userId, String status, int page, int pageSize);

}
