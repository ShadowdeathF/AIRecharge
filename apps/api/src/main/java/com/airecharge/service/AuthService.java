package com.airecharge.service;

import com.airecharge.model.request.LoginRequest;
import com.airecharge.model.request.RegisterRequest;
import com.airecharge.model.response.AuthResponse;
import com.airecharge.model.response.CaptchaResponse;

public interface AuthService {

    CaptchaResponse generateCaptcha();

    AuthResponse register(RegisterRequest request);

    AuthResponse login(LoginRequest request, String sessionToken);

    void logout();
}
