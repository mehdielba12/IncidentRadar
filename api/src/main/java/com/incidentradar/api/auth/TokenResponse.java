package com.incidentradar.api.auth;

public record TokenResponse(String accessToken, String tokenType, long expiresIn) {}
