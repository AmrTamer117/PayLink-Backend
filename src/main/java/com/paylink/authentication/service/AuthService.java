package com.paylink.authentication.service;



import com.paylink.authentication.dto.AuthResponse;
import com.paylink.authentication.dto.LoginRequest;
import com.paylink.authentication.dto.RegisterRequest;

public interface AuthService {

    AuthResponse register(RegisterRequest request);

    AuthResponse login(LoginRequest request);

}
